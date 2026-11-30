package net.j.elasticsearch.openfga.filter;

import net.j.elasticsearch.openfga.client.BatchCheckRequest;
import net.j.elasticsearch.openfga.client.OpenFgaClientService;
import net.j.elasticsearch.openfga.config.OpenFgaPluginSettings;
import net.j.elasticsearch.openfga.extractor.ResourceIdExtractor;
import net.j.elasticsearch.openfga.extractor.UserContextExtractor;
import org.apache.lucene.search.TotalHits;
import org.elasticsearch.action.ActionListener;
import org.elasticsearch.action.ActionRequest;
import org.elasticsearch.action.ActionResponse;
import org.elasticsearch.action.get.GetRequest;
import org.elasticsearch.action.get.GetResponse;
import org.elasticsearch.action.get.MultiGetItemResponse;
import org.elasticsearch.action.get.MultiGetRequest;
import org.elasticsearch.action.get.MultiGetResponse;
import org.elasticsearch.action.search.SearchRequest;
import org.elasticsearch.action.search.SearchResponse;
import org.elasticsearch.action.search.SearchResponseSections;
import org.elasticsearch.action.support.ActionFilterChain;
import org.elasticsearch.common.bytes.BytesArray;
import org.elasticsearch.common.bytes.BytesReference;
import org.elasticsearch.common.util.concurrent.ThreadContext;
import org.elasticsearch.index.get.GetResult;
import org.elasticsearch.index.seqno.SequenceNumbers;
import org.elasticsearch.search.SearchHit;
import org.elasticsearch.search.SearchHits;
import org.elasticsearch.tasks.Task;
import org.elasticsearch.threadpool.ThreadPool;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import org.elasticsearch.ElasticsearchSecurityException;
import org.elasticsearch.rest.RestStatus;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class OpenFgaAuthorizationFilterTest {

    private OpenFgaClientService openFgaClient;
    private OpenFgaPluginSettings settings;
    private IndexAuthorizationFilter indexFilter;
    private ResourceIdExtractor resourceIdExtractor;
    private UserContextExtractor userContextExtractor;
    private ThreadPool threadPool;
    private ThreadContext threadContext;
    private OpenFgaAuthorizationFilter filter;

    @BeforeEach
    void setUp() {
        openFgaClient = mock(OpenFgaClientService.class);
        settings = mock(OpenFgaPluginSettings.class);
        indexFilter = mock(IndexAuthorizationFilter.class);
        threadPool = mock(ThreadPool.class);
        threadContext = new ThreadContext(org.elasticsearch.common.settings.Settings.EMPTY);
        when(threadPool.getThreadContext()).thenReturn(threadContext);

        when(settings.isEnabled()).thenReturn(true);
        when(settings.getObjectType()).thenReturn("document");
        when(settings.getRelation()).thenReturn("viewer");
        when(settings.getUserHeader()).thenReturn("X-User-ID");
        when(settings.getResourceField()).thenReturn("resource_id");
        when(indexFilter.shouldAuthorizeAny(any(String[].class))).thenReturn(true);

        resourceIdExtractor = new ResourceIdExtractor(
            "resource_id",
            OpenFgaPluginSettings.MissingResourcePolicy.DENY
        );

        userContextExtractor = new UserContextExtractor("X-User-ID");

        filter = new OpenFgaAuthorizationFilter(
            openFgaClient,
            settings,
            indexFilter,
            resourceIdExtractor,
            userContextExtractor,
            threadPool
        );
    }

    /**
     * Core test: Alice should only see documents she's authorized for,
     * not Bob's private document.
     */
    @Test
    @SuppressWarnings("unchecked")
    void testAliceDoesNotSeeBobsDocuments() throws Exception {
        // Set up user header
        threadContext.putHeader("X-User-ID", "alice");

        // Create search hits: 3 documents
        SearchHit hit1 = createSearchHit("1", "{\"resource_id\": \"doc-public\", \"title\": \"Public\"}");
        SearchHit hit2 = createSearchHit("2", "{\"resource_id\": \"doc-alice-private\", \"title\": \"Alice Private\"}");
        SearchHit hit3 = createSearchHit("3", "{\"resource_id\": \"doc-bob-private\", \"title\": \"Bob Private\"}");

        SearchHits searchHits = new SearchHits(
            new SearchHit[]{hit1, hit2, hit3},
            new TotalHits(3, TotalHits.Relation.EQUAL_TO),
            1.0f
        );

        SearchResponseSections sections = new SearchResponseSections(searchHits, null, null, false, false, null, 1);
        SearchResponse searchResponse = new SearchResponse(sections, null, 1, 1, 0, 10, null, null, null);

        // Mock OpenFGA: Alice can view doc-public and doc-alice-private, but NOT doc-bob-private
        when(openFgaClient.batchCheck(any(BatchCheckRequest.class))).thenAnswer(invocation -> {
            BatchCheckRequest request = invocation.getArgument(0);
            Map<String, Boolean> results = new HashMap<>();
            Map<String, String> correlationMap = request.getCorrelationMap();

            for (BatchCheckRequest.CheckItem item : request.getItems()) {
                String documentId = correlationMap.get(item.getCorrelationId());
                String resourceId = item.getResourceId();
                // Alice can view doc-public and doc-alice-private
                boolean allowed = "doc-public".equals(resourceId) || "doc-alice-private".equals(resourceId);
                results.put(documentId, allowed);
            }

            return new BatchCheckRequest.BatchCheckResult(results, request.size());
        });

        // Set up action filter chain to invoke the listener with the search response
        SearchRequest searchRequest = new SearchRequest("documents");

        ArgumentCaptor<ActionListener<ActionResponse>> listenerCaptor = ArgumentCaptor.forClass(ActionListener.class);

        ActionListener<ActionResponse> originalListener = mock(ActionListener.class);

        // Run the filter
        filter.apply(
            mock(Task.class),
            "indices:data/read/search",
            searchRequest,
            originalListener,
            (ActionFilterChain<ActionRequest, ActionResponse>) (task, action, request, listener) -> {
                // Simulate Elasticsearch returning all 3 documents
                listener.onResponse((ActionResponse) searchResponse);
            }
        );

        // Capture the response sent to the original listener
        ArgumentCaptor<ActionResponse> responseCaptor = ArgumentCaptor.forClass(ActionResponse.class);
        verify(originalListener).onResponse(responseCaptor.capture());
        verify(originalListener, never()).onFailure(any());

        SearchResponse filteredResponse = (SearchResponse) responseCaptor.getValue();
        SearchHit[] filteredHits = filteredResponse.getHits().getHits();

        // Alice should only see 2 documents, NOT Bob's private document
        assertEquals(2, filteredHits.length, "Alice should see exactly 2 documents");

        Set<String> returnedIds = new HashSet<>();
        for (SearchHit hit : filteredHits) {
            returnedIds.add(hit.getId());
        }

        assertTrue(returnedIds.contains("1"), "Alice should see doc-public (id=1)");
        assertTrue(returnedIds.contains("2"), "Alice should see doc-alice-private (id=2)");
        assertFalse(returnedIds.contains("3"), "Alice should NOT see doc-bob-private (id=3)");
    }

    /**
     * Test that a user with no permissions sees no documents.
     */
    @Test
    @SuppressWarnings("unchecked")
    void testUserWithNoPermissionsSeesNothing() throws Exception {
        threadContext.putHeader("X-User-ID", "charlie");

        SearchHit hit1 = createSearchHit("1", "{\"resource_id\": \"doc-public\", \"title\": \"Public\"}");
        SearchHit hit2 = createSearchHit("2", "{\"resource_id\": \"doc-alice-private\", \"title\": \"Alice Private\"}");

        SearchHits searchHits = new SearchHits(
            new SearchHit[]{hit1, hit2},
            new TotalHits(2, TotalHits.Relation.EQUAL_TO),
            1.0f
        );

        SearchResponseSections sections = new SearchResponseSections(searchHits, null, null, false, false, null, 1);
        SearchResponse searchResponse = new SearchResponse(sections, null, 1, 1, 0, 10, null, null, null);

        // Mock OpenFGA: Charlie has no permissions
        when(openFgaClient.batchCheck(any(BatchCheckRequest.class))).thenAnswer(invocation -> {
            BatchCheckRequest request = invocation.getArgument(0);
            Map<String, Boolean> results = new HashMap<>();
            Map<String, String> correlationMap = request.getCorrelationMap();
            for (BatchCheckRequest.CheckItem item : request.getItems()) {
                String documentId = correlationMap.get(item.getCorrelationId());
                results.put(documentId, false);
            }
            return new BatchCheckRequest.BatchCheckResult(results, request.size());
        });

        SearchRequest searchRequest = new SearchRequest("documents");
        ActionListener<ActionResponse> originalListener = mock(ActionListener.class);

        filter.apply(
            mock(Task.class),
            "indices:data/read/search",
            searchRequest,
            originalListener,
            (ActionFilterChain<ActionRequest, ActionResponse>) (task, action, request, listener) -> {
                listener.onResponse((ActionResponse) searchResponse);
            }
        );

        ArgumentCaptor<ActionResponse> responseCaptor = ArgumentCaptor.forClass(ActionResponse.class);
        verify(originalListener).onResponse(responseCaptor.capture());

        SearchResponse filteredResponse = (SearchResponse) responseCaptor.getValue();
        assertEquals(0, filteredResponse.getHits().getHits().length, "Charlie should see 0 documents");
    }

    /**
     * Test that missing user header results in a failure.
     */
    @Test
    @SuppressWarnings("unchecked")
    void testMissingUserHeaderDeniesAccess() throws Exception {
        // No X-User-ID header set in threadContext

        SearchRequest searchRequest = new SearchRequest("documents");
        ActionListener<ActionResponse> originalListener = mock(ActionListener.class);

        filter.apply(
            mock(Task.class),
            "indices:data/read/search",
            searchRequest,
            originalListener,
            (ActionFilterChain<ActionRequest, ActionResponse>) (task, action, request, listener) -> {
                fail("Filter chain should not be invoked when user header is missing");
            }
        );

        // Should fail with SecurityException
        ArgumentCaptor<Exception> exceptionCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(originalListener).onFailure(exceptionCaptor.capture());
        verify(originalListener, never()).onResponse(any());

        assertTrue(exceptionCaptor.getValue() instanceof ElasticsearchSecurityException);
        assertEquals(RestStatus.UNAUTHORIZED, ((ElasticsearchSecurityException) exceptionCaptor.getValue()).status());
    }

    // ========== GetResponse Tests ==========

    /**
     * Test that an authorized user can get a document.
     */
    @Test
    @SuppressWarnings("unchecked")
    void testGetResponse_Authorized() throws Exception {
        threadContext.putHeader("X-User-ID", "alice");

        GetResponse getResponse = createGetResponse("documents", "1",
            "{\"resource_id\": \"doc-alice\", \"title\": \"Alice Doc\"}");

        // Mock OpenFGA: alice can view doc-alice
        when(openFgaClient.batchCheck(any(BatchCheckRequest.class))).thenAnswer(invocation -> {
            BatchCheckRequest request = invocation.getArgument(0);
            Map<String, Boolean> results = new HashMap<>();
            Map<String, String> correlationMap = request.getCorrelationMap();
            for (BatchCheckRequest.CheckItem item : request.getItems()) {
                String documentId = correlationMap.get(item.getCorrelationId());
                results.put(documentId, true);
            }
            return new BatchCheckRequest.BatchCheckResult(results, request.size());
        });

        GetRequest getRequest = new GetRequest("documents", "1");
        ActionListener<ActionResponse> originalListener = mock(ActionListener.class);

        filter.apply(
            mock(Task.class),
            "indices:data/read/get",
            getRequest,
            originalListener,
            (ActionFilterChain<ActionRequest, ActionResponse>) (task, action, request, listener) -> {
                listener.onResponse((ActionResponse) getResponse);
            }
        );

        ArgumentCaptor<ActionResponse> responseCaptor = ArgumentCaptor.forClass(ActionResponse.class);
        verify(originalListener).onResponse(responseCaptor.capture());
        verify(originalListener, never()).onFailure(any());

        GetResponse filteredResponse = (GetResponse) responseCaptor.getValue();
        assertTrue(filteredResponse.isExists(), "Authorized document should be found");
        assertEquals("1", filteredResponse.getId());
    }

    /**
     * Test that an unauthorized user gets a not-found response.
     */
    @Test
    @SuppressWarnings("unchecked")
    void testGetResponse_Unauthorized() throws Exception {
        threadContext.putHeader("X-User-ID", "alice");

        GetResponse getResponse = createGetResponse("documents", "1",
            "{\"resource_id\": \"doc-bob\", \"title\": \"Bob Doc\"}");

        // Mock OpenFGA: alice cannot view doc-bob
        when(openFgaClient.batchCheck(any(BatchCheckRequest.class))).thenAnswer(invocation -> {
            BatchCheckRequest request = invocation.getArgument(0);
            Map<String, Boolean> results = new HashMap<>();
            Map<String, String> correlationMap = request.getCorrelationMap();
            for (BatchCheckRequest.CheckItem item : request.getItems()) {
                String documentId = correlationMap.get(item.getCorrelationId());
                results.put(documentId, false);
            }
            return new BatchCheckRequest.BatchCheckResult(results, request.size());
        });

        GetRequest getRequest = new GetRequest("documents", "1");
        ActionListener<ActionResponse> originalListener = mock(ActionListener.class);

        filter.apply(
            mock(Task.class),
            "indices:data/read/get",
            getRequest,
            originalListener,
            (ActionFilterChain<ActionRequest, ActionResponse>) (task, action, request, listener) -> {
                listener.onResponse((ActionResponse) getResponse);
            }
        );

        ArgumentCaptor<ActionResponse> responseCaptor = ArgumentCaptor.forClass(ActionResponse.class);
        verify(originalListener).onResponse(responseCaptor.capture());
        verify(originalListener, never()).onFailure(any());

        GetResponse filteredResponse = (GetResponse) responseCaptor.getValue();
        assertFalse(filteredResponse.isExists(), "Unauthorized document should appear as not found");
    }

    /**
     * Test that a non-existent document passes through unchanged.
     */
    @Test
    @SuppressWarnings("unchecked")
    void testGetResponse_NonExistent() throws Exception {
        threadContext.putHeader("X-User-ID", "alice");

        // Create a not-found GetResponse
        GetResponse getResponse = new GetResponse(
            new GetResult("documents", "99",
                SequenceNumbers.UNASSIGNED_SEQ_NO, SequenceNumbers.UNASSIGNED_PRIMARY_TERM,
                -1, false, null, null, null)
        );

        GetRequest getRequest = new GetRequest("documents", "99");
        ActionListener<ActionResponse> originalListener = mock(ActionListener.class);

        filter.apply(
            mock(Task.class),
            "indices:data/read/get",
            getRequest,
            originalListener,
            (ActionFilterChain<ActionRequest, ActionResponse>) (task, action, request, listener) -> {
                listener.onResponse((ActionResponse) getResponse);
            }
        );

        ArgumentCaptor<ActionResponse> responseCaptor = ArgumentCaptor.forClass(ActionResponse.class);
        verify(originalListener).onResponse(responseCaptor.capture());
        verify(originalListener, never()).onFailure(any());

        GetResponse filteredResponse = (GetResponse) responseCaptor.getValue();
        assertFalse(filteredResponse.isExists(), "Non-existent document should remain not found");
        // OpenFGA should not be called for non-existent documents
        verify(openFgaClient, never()).batchCheck(any());
    }

    // ========== MultiGetResponse Tests ==========

    /**
     * Test multi-get with a mix of authorized, unauthorized, and failed items.
     */
    @Test
    @SuppressWarnings("unchecked")
    void testMultiGetResponse_MixedResults() throws Exception {
        threadContext.putHeader("X-User-ID", "alice");

        // Item 1: alice is authorized
        GetResponse get1 = createGetResponse("documents", "1",
            "{\"resource_id\": \"doc-alice\", \"title\": \"Alice Doc\"}");
        // Item 2: alice is NOT authorized
        GetResponse get2 = createGetResponse("documents", "2",
            "{\"resource_id\": \"doc-bob\", \"title\": \"Bob Doc\"}");
        // Item 3: failed item (e.g., index not found)
        MultiGetResponse.Failure failure = new MultiGetResponse.Failure(
            "missing-index", "3", new RuntimeException("index not found"));

        MultiGetItemResponse[] items = new MultiGetItemResponse[] {
            new MultiGetItemResponse(get1, null),
            new MultiGetItemResponse(get2, null),
            new MultiGetItemResponse(null, failure)
        };
        MultiGetResponse multiGetResponse = new MultiGetResponse(items);

        // Mock OpenFGA: alice can view doc-alice but not doc-bob
        when(openFgaClient.batchCheck(any(BatchCheckRequest.class))).thenAnswer(invocation -> {
            BatchCheckRequest request = invocation.getArgument(0);
            Map<String, Boolean> results = new HashMap<>();
            Map<String, String> correlationMap = request.getCorrelationMap();
            for (BatchCheckRequest.CheckItem item : request.getItems()) {
                String documentId = correlationMap.get(item.getCorrelationId());
                String resourceId = item.getResourceId();
                results.put(documentId, "doc-alice".equals(resourceId));
            }
            return new BatchCheckRequest.BatchCheckResult(results, request.size());
        });

        MultiGetRequest multiGetRequest = new MultiGetRequest();
        multiGetRequest.add("documents", "1");
        multiGetRequest.add("documents", "2");
        multiGetRequest.add("missing-index", "3");

        ActionListener<ActionResponse> originalListener = mock(ActionListener.class);

        filter.apply(
            mock(Task.class),
            "indices:data/read/mget",
            multiGetRequest,
            originalListener,
            (ActionFilterChain<ActionRequest, ActionResponse>) (task, action, request, listener) -> {
                listener.onResponse((ActionResponse) multiGetResponse);
            }
        );

        ArgumentCaptor<ActionResponse> responseCaptor = ArgumentCaptor.forClass(ActionResponse.class);
        verify(originalListener).onResponse(responseCaptor.capture());
        verify(originalListener, never()).onFailure(any());

        MultiGetResponse filteredResponse = (MultiGetResponse) responseCaptor.getValue();
        MultiGetItemResponse[] filteredItems = filteredResponse.getResponses();

        assertEquals(3, filteredItems.length, "Should have 3 items in response");

        // Item 1: authorized — should be found
        assertFalse(filteredItems[0].isFailed());
        assertTrue(filteredItems[0].getResponse().isExists(), "Authorized doc should be found");
        assertEquals("1", filteredItems[0].getId());

        // Item 2: unauthorized — should appear as not found
        assertFalse(filteredItems[1].isFailed());
        assertFalse(filteredItems[1].getResponse().isExists(), "Unauthorized doc should appear as not found");

        // Item 3: failed — should be preserved as-is
        assertTrue(filteredItems[2].isFailed(), "Failed item should remain failed");
    }

    /**
     * Test multi-get where all items are authorized.
     */
    @Test
    @SuppressWarnings("unchecked")
    void testMultiGetResponse_AllAuthorized() throws Exception {
        threadContext.putHeader("X-User-ID", "alice");

        GetResponse get1 = createGetResponse("documents", "1",
            "{\"resource_id\": \"doc-1\", \"title\": \"Doc 1\"}");
        GetResponse get2 = createGetResponse("documents", "2",
            "{\"resource_id\": \"doc-2\", \"title\": \"Doc 2\"}");

        MultiGetItemResponse[] items = new MultiGetItemResponse[] {
            new MultiGetItemResponse(get1, null),
            new MultiGetItemResponse(get2, null)
        };
        MultiGetResponse multiGetResponse = new MultiGetResponse(items);

        // Mock OpenFGA: alice can view both
        when(openFgaClient.batchCheck(any(BatchCheckRequest.class))).thenAnswer(invocation -> {
            BatchCheckRequest request = invocation.getArgument(0);
            Map<String, Boolean> results = new HashMap<>();
            Map<String, String> correlationMap = request.getCorrelationMap();
            for (BatchCheckRequest.CheckItem item : request.getItems()) {
                String documentId = correlationMap.get(item.getCorrelationId());
                results.put(documentId, true);
            }
            return new BatchCheckRequest.BatchCheckResult(results, request.size());
        });

        MultiGetRequest multiGetRequest = new MultiGetRequest();
        multiGetRequest.add("documents", "1");
        multiGetRequest.add("documents", "2");

        ActionListener<ActionResponse> originalListener = mock(ActionListener.class);

        filter.apply(
            mock(Task.class),
            "indices:data/read/mget",
            multiGetRequest,
            originalListener,
            (ActionFilterChain<ActionRequest, ActionResponse>) (task, action, request, listener) -> {
                listener.onResponse((ActionResponse) multiGetResponse);
            }
        );

        ArgumentCaptor<ActionResponse> responseCaptor = ArgumentCaptor.forClass(ActionResponse.class);
        verify(originalListener).onResponse(responseCaptor.capture());

        MultiGetResponse filteredResponse = (MultiGetResponse) responseCaptor.getValue();
        MultiGetItemResponse[] filteredItems = filteredResponse.getResponses();

        assertEquals(2, filteredItems.length);
        assertTrue(filteredItems[0].getResponse().isExists(), "Doc 1 should be found");
        assertTrue(filteredItems[1].getResponse().isExists(), "Doc 2 should be found");
    }

    // ========== Helpers ==========

    private SearchHit createSearchHit(String id, String sourceJson) {
        SearchHit hit = new SearchHit(Integer.parseInt(id), id);
        hit.sourceRef(new BytesArray(sourceJson));
        return hit;
    }

    private GetResponse createGetResponse(String index, String id, String sourceJson) {
        BytesReference source = new BytesArray(sourceJson);
        GetResult getResult = new GetResult(index, id, 0, 1, 1, true, source, null, null);
        return new GetResponse(getResult);
    }
}
