package net.j.elasticsearch.openfga.extractor;

import net.j.elasticsearch.openfga.config.OpenFgaPluginSettings.MissingResourcePolicy;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.Map;

/**
 * Extracts resource IDs from Elasticsearch documents
 */
public class ResourceIdExtractor {

    private static final Logger logger = LogManager.getLogger(ResourceIdExtractor.class);

    private final String resourceFieldPath;
    private final MissingResourcePolicy missingResourcePolicy;

    public ResourceIdExtractor(String resourceFieldPath, MissingResourcePolicy missingResourcePolicy) {
        if (resourceFieldPath == null || resourceFieldPath.isEmpty()) {
            throw new IllegalArgumentException("Resource field path cannot be null or empty");
        }
        if (missingResourcePolicy == null) {
            throw new IllegalArgumentException("Missing resource policy cannot be null");
        }

        this.resourceFieldPath = resourceFieldPath;
        this.missingResourcePolicy = missingResourcePolicy;
    }

    /**
     * Extracts the resource ID from a document
     *
     * @param documentSource The document source map
     * @param documentId     The Elasticsearch document ID (used as fallback)
     * @return ResourceIdResult containing the resource ID and whether to allow/deny
     */
    public ResourceIdResult extract(Map<String, Object> documentSource, String documentId) {
        if (documentSource == null) {
            return handleMissingResourceId(documentId);
        }

        Object resourceId = extractNestedField(documentSource, resourceFieldPath);

        if (resourceId == null) {
            return handleMissingResourceId(documentId);
        }

        // Convert to string
        String resourceIdStr = convertToString(resourceId);
        if (resourceIdStr == null || resourceIdStr.isEmpty()) {
            return handleMissingResourceId(documentId);
        }

        return new ResourceIdResult(resourceIdStr, true, false);
    }

    /**
     * Extracts a nested field from a document using dot notation
     *
     * @param source    The document source
     * @param fieldPath The field path (e.g., "metadata.resource_id")
     * @return The field value, or null if not found
     */
    @SuppressWarnings("unchecked")
    private Object extractNestedField(Map<String, Object> source, String fieldPath) {
        String[] parts = fieldPath.split("\\.");
        Object current = source;

        for (String part : parts) {
            if (current == null) {
                return null;
            }

            if (!(current instanceof Map)) {
                logger.debug("Expected map at field path '{}', got {}", part, current.getClass().getSimpleName());
                return null;
            }

            Map<String, Object> currentMap = (Map<String, Object>) current;
            current = currentMap.get(part);
        }

        return current;
    }

    /**
     * Converts a field value to a string
     */
    private String convertToString(Object value) {
        if (value == null) {
            return null;
        }

        if (value instanceof String) {
            return (String) value;
        }

        // Handle numeric types
        if (value instanceof Number) {
            return value.toString();
        }

        // Handle boolean
        if (value instanceof Boolean) {
            return value.toString();
        }

        // For other types, use toString
        logger.debug("Converting non-string type {} to string", value.getClass().getSimpleName());
        return value.toString();
    }

    /**
     * Handles the case when resource ID is missing based on policy
     */
    private ResourceIdResult handleMissingResourceId(String documentId) {
        switch (missingResourcePolicy) {
            case ALLOW:
                // Skip authorization check, allow the document
                return new ResourceIdResult(null, false, true);

            case USE_DOCUMENT_ID:
                // Use the Elasticsearch document ID as the resource ID
                return new ResourceIdResult(documentId, true, false);

            case DENY:
            default:
                // Skip authorization check, deny the document
                return new ResourceIdResult(null, false, false);
        }
    }

    /**
     * Gets the configured resource field path
     */
    public String getResourceFieldPath() {
        return resourceFieldPath;
    }

    /**
     * Gets the configured missing resource policy
     */
    public MissingResourcePolicy getMissingResourcePolicy() {
        return missingResourcePolicy;
    }

    /**
     * Result of resource ID extraction
     */
    public static class ResourceIdResult {
        private final String resourceId;
        private final boolean shouldCheck;
        private final boolean defaultAllow;

        public ResourceIdResult(String resourceId, boolean shouldCheck, boolean defaultAllow) {
            this.resourceId = resourceId;
            this.shouldCheck = shouldCheck;
            this.defaultAllow = defaultAllow;
        }

        /**
         * The extracted resource ID (may be null)
         */
        public String getResourceId() {
            return resourceId;
        }

        /**
         * Whether to perform an authorization check for this document
         */
        public boolean shouldCheck() {
            return shouldCheck;
        }

        /**
         * If not checking, whether to allow (true) or deny (false) by default
         */
        public boolean isDefaultAllow() {
            return defaultAllow;
        }

        /**
         * Whether this document has a valid resource ID
         */
        public boolean hasResourceId() {
            return resourceId != null && !resourceId.isEmpty();
        }
    }
}
