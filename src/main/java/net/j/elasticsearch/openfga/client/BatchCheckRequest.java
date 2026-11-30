package net.j.elasticsearch.openfga.client;

import java.util.*;

/**
 * Builder for batch authorization check requests with correlation tracking
 */
public class BatchCheckRequest {

    private final String userId;
    private final String objectType;
    private final String relation;
    private final List<CheckItem> items;
    private final Map<String, String> correlationIdToResourceId;

    private BatchCheckRequest(String userId, String objectType, String relation) {
        this.userId = userId;
        this.objectType = objectType;
        this.relation = relation;
        this.items = new ArrayList<>();
        this.correlationIdToResourceId = new HashMap<>();
    }

    /**
     * Creates a new batch check request builder
     */
    public static BatchCheckRequest builder(String userId, String objectType, String relation) {
        return new BatchCheckRequest(userId, objectType, relation);
    }

    /**
     * Adds a resource to check
     *
     * @param resourceId The resource ID to check authorization for
     * @param documentId The Elasticsearch document ID (for correlation)
     */
    public BatchCheckRequest addCheck(String resourceId, String documentId) {
        String correlationId = UUID.randomUUID().toString();
        items.add(new CheckItem(correlationId, resourceId));
        correlationIdToResourceId.put(correlationId, documentId);
        return this;
    }

    /**
     * Returns the list of check items
     */
    public List<CheckItem> getItems() {
        return Collections.unmodifiableList(items);
    }

    /**
     * Returns the correlation ID to document ID mapping
     */
    public Map<String, String> getCorrelationMap() {
        return Collections.unmodifiableMap(correlationIdToResourceId);
    }

    /**
     * Returns the user ID for this batch
     */
    public String getUserId() {
        return userId;
    }

    /**
     * Returns the object type for this batch
     */
    public String getObjectType() {
        return objectType;
    }

    /**
     * Returns the relation for this batch
     */
    public String getRelation() {
        return relation;
    }

    /**
     * Returns the number of checks in this batch
     */
    public int size() {
        return items.size();
    }

    /**
     * Checks if this batch is empty
     */
    public boolean isEmpty() {
        return items.isEmpty();
    }

    /**
     * Splits this batch into smaller batches of the specified size
     */
    public List<BatchCheckRequest> split(int batchSize) {
        if (batchSize <= 0) {
            throw new IllegalArgumentException("Batch size must be positive");
        }

        if (items.size() <= batchSize) {
            return Collections.singletonList(this);
        }

        List<BatchCheckRequest> batches = new ArrayList<>();
        for (int i = 0; i < items.size(); i += batchSize) {
            BatchCheckRequest batch = new BatchCheckRequest(userId, objectType, relation);
            int end = Math.min(i + batchSize, items.size());

            for (int j = i; j < end; j++) {
                CheckItem item = items.get(j);
                batch.items.add(item);
                batch.correlationIdToResourceId.put(
                    item.getCorrelationId(),
                    this.correlationIdToResourceId.get(item.getCorrelationId())
                );
            }

            batches.add(batch);
        }

        return batches;
    }

    /**
     * Represents a single authorization check item
     */
    public static class CheckItem {
        private final String correlationId;
        private final String resourceId;

        public CheckItem(String correlationId, String resourceId) {
            this.correlationId = correlationId;
            this.resourceId = resourceId;
        }

        public String getCorrelationId() {
            return correlationId;
        }

        public String getResourceId() {
            return resourceId;
        }

        /**
         * Returns the OpenFGA object identifier (e.g., "document:123")
         */
        public String getObjectId(String objectType) {
            return objectType + ":" + resourceId;
        }
    }

    /**
     * Represents the result of a batch check
     */
    public static class BatchCheckResult {
        private final Map<String, Boolean> results; // documentId -> allowed
        private final int totalChecked;

        public BatchCheckResult(Map<String, Boolean> results, int totalChecked) {
            this.results = Collections.unmodifiableMap(results);
            this.totalChecked = totalChecked;
        }

        /**
         * Checks if the given document ID is authorized
         */
        public boolean isAuthorized(String documentId) {
            return results.getOrDefault(documentId, false);
        }

        /**
         * Returns all authorized document IDs
         */
        public Set<String> getAuthorizedDocumentIds() {
            Set<String> authorized = new HashSet<>();
            for (Map.Entry<String, Boolean> entry : results.entrySet()) {
                if (entry.getValue()) {
                    authorized.add(entry.getKey());
                }
            }
            return authorized;
        }

        /**
         * Returns the total number of checks performed
         */
        public int getTotalChecked() {
            return totalChecked;
        }

        /**
         * Returns the number of authorized documents
         */
        public int getAuthorizedCount() {
            return (int) results.values().stream().filter(Boolean::booleanValue).count();
        }

        /**
         * Returns all results as a map
         */
        public Map<String, Boolean> getAllResults() {
            return results;
        }
    }
}
