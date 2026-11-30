package net.j.elasticsearch.openfga.filter;

import net.j.elasticsearch.openfga.client.BatchCheckRequest;
import net.j.elasticsearch.openfga.client.OpenFgaClientService;
import net.j.elasticsearch.openfga.client.OpenFgaException;
import net.j.elasticsearch.openfga.config.OpenFgaPluginSettings;
import net.j.elasticsearch.openfga.extractor.ResourceIdExtractor;
import net.j.elasticsearch.openfga.extractor.UserContextExtractor;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.elasticsearch.ElasticsearchSecurityException;
import org.elasticsearch.action.ActionListener;
import org.elasticsearch.action.ActionRequest;
import org.elasticsearch.action.ActionResponse;
import org.elasticsearch.action.get.GetResponse;
import org.elasticsearch.action.get.MultiGetItemResponse;
import org.elasticsearch.action.get.MultiGetResponse;
import org.elasticsearch.action.search.MultiSearchRequest;
import org.elasticsearch.action.search.MultiSearchResponse;
import org.elasticsearch.action.search.SearchRequest;
import org.elasticsearch.action.search.SearchResponse;
import org.elasticsearch.action.support.ActionFilter;
import org.elasticsearch.action.support.ActionFilterChain;
import org.elasticsearch.search.SearchHit;
import org.elasticsearch.search.SearchHits;
import org.elasticsearch.tasks.Task;

import org.elasticsearch.common.bytes.BytesReference;
import org.elasticsearch.index.seqno.SequenceNumbers;
import org.elasticsearch.rest.RestStatus;
import org.elasticsearch.xcontent.XContentParser;
import org.elasticsearch.xcontent.XContentParserConfiguration;
import org.elasticsearch.xcontent.XContentType;

import java.io.IOException;
import java.util.*;
import java.util.function.Supplier;

/**
 * Action filter that intercepts Elasticsearch requests and filters results based on OpenFGA authorization.
 *
 * Dependencies are injected via Suppliers to handle Elasticsearch's plugin lifecycle where
 * getActionFilters() is called before createComponents(). The suppliers are resolved at
 * request time when all components are guaranteed to be initialized.
 */
public class OpenFgaAuthorizationFilter implements ActionFilter {

    private static final Logger logger = LogManager.getLogger(OpenFgaAuthorizationFilter.class);

    private final Supplier<OpenFgaClientService> openFgaClientSupplier;
    private final Supplier<OpenFgaPluginSettings> settingsSupplier;
    private final Supplier<IndexAuthorizationFilter> indexFilterSupplier;
    private final Supplier<ResourceIdExtractor> resourceIdExtractorSupplier;
    private final Supplier<UserContextExtractor> userContextExtractorSupplier;
    private final Supplier<org.elasticsearch.threadpool.ThreadPool> threadPoolSupplier;

    public OpenFgaAuthorizationFilter(
        Supplier<OpenFgaClientService> openFgaClientSupplier,
        Supplier<OpenFgaPluginSettings> settingsSupplier,
        Supplier<IndexAuthorizationFilter> indexFilterSupplier,
        Supplier<ResourceIdExtractor> resourceIdExtractorSupplier,
        Supplier<UserContextExtractor> userContextExtractorSupplier,
        Supplier<org.elasticsearch.threadpool.ThreadPool> threadPoolSupplier
    ) {
        this.openFgaClientSupplier = openFgaClientSupplier;
        this.settingsSupplier = settingsSupplier;
        this.indexFilterSupplier = indexFilterSupplier;
        this.resourceIdExtractorSupplier = resourceIdExtractorSupplier;
        this.userContextExtractorSupplier = userContextExtractorSupplier;
        this.threadPoolSupplier = threadPoolSupplier;
    }

    /**
     * Convenience constructor for direct injection (used in tests).
     */
    public OpenFgaAuthorizationFilter(
        OpenFgaClientService openFgaClient,
        OpenFgaPluginSettings settings,
        IndexAuthorizationFilter indexFilter,
        ResourceIdExtractor resourceIdExtractor,
        UserContextExtractor userContextExtractor,
        org.elasticsearch.threadpool.ThreadPool threadPool
    ) {
        this(() -> openFgaClient, () -> settings, () -> indexFilter,
             () -> resourceIdExtractor, () -> userContextExtractor, () -> threadPool);
    }

    @Override
    public int order() {
        // Execute early in the filter chain
        return 0;
    }

    @Override
    public <Request extends ActionRequest, Response extends ActionResponse> void apply(
        Task task,
        String action,
        Request request,
        ActionListener<Response> listener,
        ActionFilterChain<Request, Response> chain
    ) {
        OpenFgaPluginSettings settings = settingsSupplier.get();

        // Check if plugin is initialized and enabled
        if (settings == null || openFgaClientSupplier.get() == null) {
            logger.debug("Plugin not yet initialized, passing through");
            chain.proceed(task, action, request, listener);
            return;
        }

        if (!settings.isEnabled()) {
            chain.proceed(task, action, request, listener);
            return;
        }

        // Only process specific actions
        if (!shouldProcessAction(action)) {
            chain.proceed(task, action, request, listener);
            return;
        }

        // Check if we should authorize this request based on indices.
        // This is checked BEFORE user header so that internal ES actions targeting
        // system indices (.kibana*, .ml-*, etc.) pass through without needing a user header.
        if (!shouldAuthorizeRequest(action, request, settings)) {
            logger.debug("Skipping authorization for action {} (indices not subject to authorization)", action);
            chain.proceed(task, action, request, listener);
            return;
        }

        UserContextExtractor userContextExtractor = userContextExtractorSupplier.get();
        org.elasticsearch.threadpool.ThreadPool threadPool = threadPoolSupplier.get();

        // Extract user ID - required for indices that need authorization
        String userId = userContextExtractor.extractUserId(threadPool.getThreadContext());
        if (userId == null || userId.isEmpty()) {
            logger.warn("No user ID found in request headers (header: {}), denying access",
                settings.getUserHeader());
            listener.onFailure(new ElasticsearchSecurityException(
                "Authorization required: Missing user identity in " + settings.getUserHeader() + " header",
                RestStatus.UNAUTHORIZED
            ));
            return;
        }

        logger.debug("Processing authorization for action {} user {}", action, userId);

        // Wrap listener to filter response
        ActionListener<Response> filteringListener = createFilteringListener(listener, userId, action, settings);
        chain.proceed(task, action, request, filteringListener);
    }

    /**
     * Checks if the action should be processed by this filter
     */
    private boolean shouldProcessAction(String action) {
        return "indices:data/read/search".equals(action)
            || "indices:data/read/get".equals(action)
            || "indices:data/read/msearch".equals(action)
            || "indices:data/read/mget".equals(action);
    }

    /**
     * Checks if authorization should be performed for this request based on indices
     */
    private boolean shouldAuthorizeRequest(String action, ActionRequest request, OpenFgaPluginSettings settings) {
        String[] indices = extractIndices(action, request);
        if (indices == null || indices.length == 0) {
            return false;
        }

        return indexFilterSupplier.get().shouldAuthorizeAny(indices);
    }

    /**
     * Extracts index names from the request
     */
    private String[] extractIndices(String action, ActionRequest request) {
        if (request instanceof SearchRequest) {
            return ((SearchRequest) request).indices();
        } else if (request instanceof MultiSearchRequest) {
            MultiSearchRequest multiSearch = (MultiSearchRequest) request;
            return multiSearch.requests().stream()
                .flatMap(req -> Arrays.stream(req.indices()))
                .distinct()
                .toArray(String[]::new);
        } else if (request instanceof org.elasticsearch.action.get.GetRequest) {
            return new String[]{((org.elasticsearch.action.get.GetRequest) request).index()};
        } else if (request instanceof org.elasticsearch.action.get.MultiGetRequest) {
            org.elasticsearch.action.get.MultiGetRequest multiGet =
                (org.elasticsearch.action.get.MultiGetRequest) request;
            return multiGet.getItems().stream()
                .map(org.elasticsearch.action.get.MultiGetRequest.Item::index)
                .distinct()
                .toArray(String[]::new);
        }
        return new String[0];
    }

    /**
     * Creates a listener that filters the response based on authorization
     */
    @SuppressWarnings("unchecked")
    private <Response extends ActionResponse> ActionListener<Response> createFilteringListener(
        ActionListener<Response> originalListener,
        String userId,
        String action,
        OpenFgaPluginSettings settings
    ) {
        return new ActionListener<Response>() {
            @Override
            public void onResponse(Response response) {
                try {
                    Response filteredResponse = filterResponse(response, userId, action, settings);
                    originalListener.onResponse(filteredResponse);
                } catch (Exception e) {
                    logger.error("Error filtering response", e);
                    originalListener.onFailure(e);
                }
            }

            @Override
            public void onFailure(Exception e) {
                originalListener.onFailure(e);
            }
        };
    }

    /**
     * Filters the response based on authorization
     */
    @SuppressWarnings("unchecked")
    private <Response extends ActionResponse> Response filterResponse(
        Response response,
        String userId,
        String action,
        OpenFgaPluginSettings settings
    ) throws OpenFgaException {
        if (response instanceof SearchResponse) {
            return (Response) filterSearchResponse((SearchResponse) response, userId, settings);
        } else if (response instanceof GetResponse) {
            return (Response) filterGetResponse((GetResponse) response, userId, settings);
        } else if (response instanceof MultiSearchResponse) {
            return (Response) filterMultiSearchResponse((MultiSearchResponse) response, userId, settings);
        } else if (response instanceof MultiGetResponse) {
            return (Response) filterMultiGetResponse((MultiGetResponse) response, userId, settings);
        }

        return response;
    }

    /**
     * Filters a search response
     */
    private SearchResponse filterSearchResponse(SearchResponse response, String userId, OpenFgaPluginSettings settings) throws OpenFgaException {
        SearchHits hits = response.getHits();
        if (hits == null || hits.getHits().length == 0) {
            return response;
        }

        ResourceIdExtractor resourceIdExtractor = resourceIdExtractorSupplier.get();
        OpenFgaClientService openFgaClient = openFgaClientSupplier.get();

        // Build batch check request — extract resource IDs in a single pass
        // (ES 9.x enforces single-call semantics on getSourceAsMap())
        BatchCheckRequest batchRequest = BatchCheckRequest.builder(
            userId,
            settings.getObjectType(),
            settings.getRelation()
        );

        Map<String, ResourceIdExtractor.ResourceIdResult> resultsByHitId = new LinkedHashMap<>();
        for (SearchHit hit : hits.getHits()) {
            ResourceIdExtractor.ResourceIdResult result = resourceIdExtractor.extract(
                parseSourceWithoutConsuming(hit),
                hit.getId()
            );
            resultsByHitId.put(hit.getId(), result);

            if (result.shouldCheck()) {
                batchRequest.addCheck(result.getResourceId(), hit.getId());
            }
        }

        // Perform batch authorization check
        Set<String> authorizedIds;
        if (!batchRequest.isEmpty()) {
            BatchCheckRequest.BatchCheckResult checkResult = openFgaClient.batchCheck(batchRequest);
            authorizedIds = checkResult.getAuthorizedDocumentIds();
        } else {
            authorizedIds = Collections.emptySet();
        }

        // Filter hits using cached extraction results
        // Create unpooled copies so they don't lose their source when the original
        // response's ref count is released (ES 9.x reference counting)
        List<SearchHit> authorizedHits = new ArrayList<>();
        for (SearchHit hit : hits.getHits()) {
            ResourceIdExtractor.ResourceIdResult result = resultsByHitId.get(hit.getId());

            if (result.shouldCheck() && authorizedIds.contains(hit.getId())) {
                authorizedHits.add(hit.asUnpooled());
            } else if (!result.shouldCheck() && result.isDefaultAllow()) {
                authorizedHits.add(hit.asUnpooled());
            }
        }

        logger.debug("Filtered search results: {}/{} documents authorized",
            authorizedHits.size(), hits.getHits().length);

        SearchHit[] filteredHitsArray = authorizedHits.toArray(new SearchHit[0]);
        org.apache.lucene.search.TotalHits filteredTotalHits = new org.apache.lucene.search.TotalHits(
            filteredHitsArray.length,
            org.apache.lucene.search.TotalHits.Relation.EQUAL_TO
        );
        SearchHits filteredHits = new SearchHits(
            filteredHitsArray,
            filteredTotalHits,
            hits.getMaxScore()
        );

        // Return new response with filtered hits using the flat constructor
        // to preserve _source serialization in ES 9.x
        return new SearchResponse(
            filteredHits,
            response.getAggregations(),
            response.getSuggest(),
            response.isTimedOut(),
            response.isTerminatedEarly(),
            null, // profile results
            response.getNumReducePhases(),
            response.getScrollId(),
            response.getTotalShards(),
            response.getSuccessfulShards(),
            response.getSkippedShards(),
            response.getTook().millis(),
            response.getShardFailures(),
            response.getClusters(),
            null
        );
    }

    /**
     * Filters a get response
     */
    private GetResponse filterGetResponse(GetResponse response, String userId, OpenFgaPluginSettings settings) throws OpenFgaException {
        if (!response.isExists()) {
            return response;
        }

        ResourceIdExtractor resourceIdExtractor = resourceIdExtractorSupplier.get();
        OpenFgaClientService openFgaClient = openFgaClientSupplier.get();

        ResourceIdExtractor.ResourceIdResult result = resourceIdExtractor.extract(
            response.getSourceAsMap(),
            response.getId()
        );

        // If should not check and default deny, return not found
        if (!result.shouldCheck() && !result.isDefaultAllow()) {
            return new GetResponse(
                new org.elasticsearch.index.get.GetResult(
                    response.getIndex(),
                    response.getId(),
                    SequenceNumbers.UNASSIGNED_SEQ_NO,
                    SequenceNumbers.UNASSIGNED_PRIMARY_TERM,
                    -1,
                    false,
                    null,
                    null,
                    null
                )
            );
        }

        // If should check, perform authorization
        if (result.shouldCheck()) {
            BatchCheckRequest batchRequest = BatchCheckRequest.builder(
                userId,
                settings.getObjectType(),
                settings.getRelation()
            ).addCheck(result.getResourceId(), response.getId());

            BatchCheckRequest.BatchCheckResult checkResult = openFgaClient.batchCheck(batchRequest);

            if (!checkResult.isAuthorized(response.getId())) {
                // Return not found response
                return new GetResponse(
                    new org.elasticsearch.index.get.GetResult(
                        response.getIndex(),
                        response.getId(),
                        SequenceNumbers.UNASSIGNED_SEQ_NO,
                        SequenceNumbers.UNASSIGNED_PRIMARY_TERM,
                        -1,
                        false,
                        null,
                        null,
                        null
                    )
                );
            }
        }

        return response;
    }

    /**
     * Filters a multi-search response
     */
    private MultiSearchResponse filterMultiSearchResponse(MultiSearchResponse response, String userId, OpenFgaPluginSettings settings)
        throws OpenFgaException {
        MultiSearchResponse.Item[] items = response.getResponses();
        MultiSearchResponse.Item[] filteredItems = new MultiSearchResponse.Item[items.length];

        for (int i = 0; i < items.length; i++) {
            MultiSearchResponse.Item item = items[i];
            if (item.isFailure()) {
                filteredItems[i] = item;
            } else {
                SearchResponse filteredResponse = filterSearchResponse(item.getResponse(), userId, settings);
                filteredItems[i] = new MultiSearchResponse.Item(filteredResponse, null);
            }
        }

        return new MultiSearchResponse(filteredItems, response.getTook().millis());
    }

    /**
     * Filters a multi-get response
     */
    private MultiGetResponse filterMultiGetResponse(MultiGetResponse response, String userId, OpenFgaPluginSettings settings)
        throws OpenFgaException {
        MultiGetItemResponse[] items = response.getResponses();
        MultiGetItemResponse[] filteredItems = new MultiGetItemResponse[items.length];

        for (int i = 0; i < items.length; i++) {
            MultiGetItemResponse item = items[i];
            if (item.isFailed()) {
                filteredItems[i] = item;
            } else {
                GetResponse filteredResponse = filterGetResponse(item.getResponse(), userId, settings);
                filteredItems[i] = new MultiGetItemResponse(filteredResponse, null);
            }
        }

        return new MultiGetResponse(filteredItems);
    }

    /**
     * Parses the source of a SearchHit without consuming it.
     * ES 9.x enforces single-call semantics on getSourceAsMap(), so we parse
     * directly from the raw sourceRef bytes to preserve the source for serialization.
     */
    private static Map<String, Object> parseSourceWithoutConsuming(SearchHit hit) {
        BytesReference sourceRef = hit.getSourceRef();
        if (sourceRef == null) {
            return null;
        }
        try (XContentParser parser = XContentType.JSON.xContent()
                .createParser(XContentParserConfiguration.EMPTY, sourceRef.streamInput())) {
            return parser.map();
        } catch (IOException e) {
            logger.warn("Failed to parse source for hit {}", hit.getId(), e);
            return null;
        }
    }
}
