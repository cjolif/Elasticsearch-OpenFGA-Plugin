package net.j.elasticsearch.openfga.extractor;

import org.elasticsearch.common.util.concurrent.ThreadContext;

/**
 * Utility for extracting user context from request headers
 */
public class UserContextExtractor {

    private final String userHeaderName;

    public UserContextExtractor(String userHeaderName) {
        if (userHeaderName == null || userHeaderName.isEmpty()) {
            throw new IllegalArgumentException("User header name cannot be null or empty");
        }
        this.userHeaderName = userHeaderName;
    }

    /**
     * Extracts the user ID from the thread context headers
     *
     * @param threadContext The Elasticsearch thread context
     * @return The user ID, or null if not found
     */
    public String extractUserId(ThreadContext threadContext) {
        if (threadContext == null) {
            return null;
        }

        // Try the configured header name
        String userId = threadContext.getHeader(userHeaderName);
        if (userId != null && !userId.isEmpty()) {
            return userId.trim();
        }

        // Also check lowercase variant (HTTP headers are case-insensitive)
        userId = threadContext.getHeader(userHeaderName.toLowerCase());
        if (userId != null && !userId.isEmpty()) {
            return userId.trim();
        }

        return null;
    }

    /**
     * Validates that a user ID is present and valid
     *
     * @param userId The user ID to validate
     * @return true if valid, false otherwise
     */
    public boolean isValidUserId(String userId) {
        return userId != null && !userId.trim().isEmpty();
    }

    /**
     * Gets the configured user header name
     */
    public String getUserHeaderName() {
        return userHeaderName;
    }
}
