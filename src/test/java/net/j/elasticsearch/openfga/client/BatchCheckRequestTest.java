package net.j.elasticsearch.openfga.client;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class BatchCheckRequestTest {

    @Test
    void testBuilderCreation() {
        BatchCheckRequest request = BatchCheckRequest.builder("alice", "document", "viewer");

        assertEquals("alice", request.getUserId());
        assertEquals("document", request.getObjectType());
        assertEquals("viewer", request.getRelation());
        assertTrue(request.isEmpty());
        assertEquals(0, request.size());
    }

    @Test
    void testAddCheck() {
        BatchCheckRequest request = BatchCheckRequest.builder("alice", "document", "viewer")
            .addCheck("resource-1", "doc-1")
            .addCheck("resource-2", "doc-2");

        assertEquals(2, request.size());
        assertFalse(request.isEmpty());

        List<BatchCheckRequest.CheckItem> items = request.getItems();
        assertEquals(2, items.size());
        assertEquals("resource-1", items.get(0).getResourceId());
        assertEquals("resource-2", items.get(1).getResourceId());
    }

    @Test
    void testCorrelationMap() {
        BatchCheckRequest request = BatchCheckRequest.builder("alice", "document", "viewer")
            .addCheck("resource-1", "doc-1")
            .addCheck("resource-2", "doc-2");

        Map<String, String> correlationMap = request.getCorrelationMap();
        assertEquals(2, correlationMap.size());
        assertTrue(correlationMap.containsValue("doc-1"));
        assertTrue(correlationMap.containsValue("doc-2"));
    }

    @Test
    void testGetObjectId() {
        BatchCheckRequest request = BatchCheckRequest.builder("alice", "document", "viewer")
            .addCheck("resource-1", "doc-1");

        BatchCheckRequest.CheckItem item = request.getItems().get(0);
        assertEquals("document:resource-1", item.getObjectId("document"));
    }

    @Test
    void testSplitNoBatching() {
        BatchCheckRequest request = BatchCheckRequest.builder("alice", "document", "viewer")
            .addCheck("resource-1", "doc-1")
            .addCheck("resource-2", "doc-2");

        List<BatchCheckRequest> batches = request.split(10);

        assertEquals(1, batches.size());
        assertEquals(2, batches.get(0).size());
    }

    @Test
    void testSplitIntoBatches() {
        BatchCheckRequest request = BatchCheckRequest.builder("alice", "document", "viewer");

        for (int i = 0; i < 100; i++) {
            request.addCheck("resource-" + i, "doc-" + i);
        }

        List<BatchCheckRequest> batches = request.split(50);

        assertEquals(2, batches.size());
        assertEquals(50, batches.get(0).size());
        assertEquals(50, batches.get(1).size());
    }

    @Test
    void testSplitUnevenBatches() {
        BatchCheckRequest request = BatchCheckRequest.builder("alice", "document", "viewer");

        for (int i = 0; i < 75; i++) {
            request.addCheck("resource-" + i, "doc-" + i);
        }

        List<BatchCheckRequest> batches = request.split(50);

        assertEquals(2, batches.size());
        assertEquals(50, batches.get(0).size());
        assertEquals(25, batches.get(1).size());
    }

    @Test
    void testSplitInvalidBatchSize() {
        BatchCheckRequest request = BatchCheckRequest.builder("alice", "document", "viewer")
            .addCheck("resource-1", "doc-1");

        assertThrows(IllegalArgumentException.class, () -> {
            request.split(0);
        });

        assertThrows(IllegalArgumentException.class, () -> {
            request.split(-1);
        });
    }

    @Test
    void testBatchCheckResult() {
        Map<String, Boolean> results = Map.of(
            "doc-1", true,
            "doc-2", false,
            "doc-3", true
        );

        BatchCheckRequest.BatchCheckResult result = new BatchCheckRequest.BatchCheckResult(results, 3);

        assertTrue(result.isAuthorized("doc-1"));
        assertFalse(result.isAuthorized("doc-2"));
        assertTrue(result.isAuthorized("doc-3"));
        assertFalse(result.isAuthorized("doc-4")); // Not in results

        assertEquals(3, result.getTotalChecked());
        assertEquals(2, result.getAuthorizedCount());
        assertEquals(2, result.getAuthorizedDocumentIds().size());
        assertTrue(result.getAuthorizedDocumentIds().contains("doc-1"));
        assertTrue(result.getAuthorizedDocumentIds().contains("doc-3"));
    }

    @Test
    void testCheckItemCorrelationId() {
        BatchCheckRequest request = BatchCheckRequest.builder("alice", "document", "viewer")
            .addCheck("resource-1", "doc-1");

        BatchCheckRequest.CheckItem item = request.getItems().get(0);

        assertNotNull(item.getCorrelationId());
        assertFalse(item.getCorrelationId().isEmpty());
    }

    @Test
    void testUniqueCorrelationIds() {
        BatchCheckRequest request = BatchCheckRequest.builder("alice", "document", "viewer")
            .addCheck("resource-1", "doc-1")
            .addCheck("resource-2", "doc-2")
            .addCheck("resource-3", "doc-3");

        List<BatchCheckRequest.CheckItem> items = request.getItems();

        // All correlation IDs should be unique
        String id1 = items.get(0).getCorrelationId();
        String id2 = items.get(1).getCorrelationId();
        String id3 = items.get(2).getCorrelationId();

        assertNotEquals(id1, id2);
        assertNotEquals(id2, id3);
        assertNotEquals(id1, id3);
    }
}
