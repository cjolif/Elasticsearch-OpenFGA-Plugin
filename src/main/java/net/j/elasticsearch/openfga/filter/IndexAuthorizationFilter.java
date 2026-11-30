package net.j.elasticsearch.openfga.filter;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.elasticsearch.common.regex.Regex;

import java.util.List;

/**
 * Determines whether an index requires authorization based on whitelist/blacklist patterns
 */
public class IndexAuthorizationFilter {

    private static final Logger logger = LogManager.getLogger(IndexAuthorizationFilter.class);

    private final List<String> blacklistPatterns;
    private final List<String> whitelistPatterns;

    /**
     * Creates an index authorization filter
     *
     * @param blacklistPatterns Index patterns to skip authorization (e.g., ".kibana*")
     * @param whitelistPatterns Index patterns to require authorization (empty = all except blacklisted)
     */
    public IndexAuthorizationFilter(List<String> blacklistPatterns, List<String> whitelistPatterns) {
        this.blacklistPatterns = blacklistPatterns != null ? blacklistPatterns : List.of();
        this.whitelistPatterns = whitelistPatterns != null ? whitelistPatterns : List.of();

        logger.info("IndexAuthorizationFilter initialized - blacklist: {}, whitelist: {}",
            this.blacklistPatterns, this.whitelistPatterns);
    }

    /**
     * Checks if the given index should be authorized
     *
     * @param indexName The index name to check
     * @return true if authorization is required, false to skip authorization
     */
    public boolean shouldAuthorize(String indexName) {
        if (indexName == null || indexName.isEmpty()) {
            return false;
        }

        // First check blacklist - if matched, skip authorization
        if (matchesAnyPattern(indexName, blacklistPatterns)) {
            logger.debug("Index '{}' matched blacklist, skipping authorization", indexName);
            return false;
        }

        // If whitelist is empty, authorize all non-blacklisted indices
        if (whitelistPatterns.isEmpty()) {
            logger.debug("Index '{}' requires authorization (no whitelist configured)", indexName);
            return true;
        }

        // Check whitelist - only authorize if matched
        boolean shouldAuth = matchesAnyPattern(indexName, whitelistPatterns);
        logger.debug("Index '{}' {} whitelist, {} authorization",
            indexName,
            shouldAuth ? "matched" : "did not match",
            shouldAuth ? "requires" : "skipping");

        return shouldAuth;
    }

    /**
     * Checks if an index should be authorized for any of the given indices
     *
     * @param indices Array of index names
     * @return true if at least one index requires authorization
     */
    public boolean shouldAuthorizeAny(String[] indices) {
        if (indices == null || indices.length == 0) {
            return false;
        }

        for (String index : indices) {
            if (shouldAuthorize(index)) {
                return true;
            }
        }

        return false;
    }

    /**
     * Filters indices to only those requiring authorization
     *
     * @param indices Array of index names
     * @return Array of indices that require authorization
     */
    public String[] filterIndicesToAuthorize(String[] indices) {
        if (indices == null || indices.length == 0) {
            return new String[0];
        }

        return java.util.Arrays.stream(indices)
            .filter(this::shouldAuthorize)
            .toArray(String[]::new);
    }

    /**
     * Checks if an index name matches any of the given patterns
     *
     * @param indexName The index name to check
     * @param patterns  The patterns to match against (supports wildcards like "logs-*")
     * @return true if the index matches any pattern
     */
    private boolean matchesAnyPattern(String indexName, List<String> patterns) {
        for (String pattern : patterns) {
            if (Regex.simpleMatch(pattern, indexName)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Gets the configured blacklist patterns
     */
    public List<String> getBlacklistPatterns() {
        return blacklistPatterns;
    }

    /**
     * Gets the configured whitelist patterns
     */
    public List<String> getWhitelistPatterns() {
        return whitelistPatterns;
    }
}
