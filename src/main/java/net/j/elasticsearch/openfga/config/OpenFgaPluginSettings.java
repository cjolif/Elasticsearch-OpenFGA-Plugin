package net.j.elasticsearch.openfga.config;

import org.elasticsearch.common.settings.Setting;
import org.elasticsearch.common.settings.Settings;

import java.util.Arrays;
import java.util.List;

/**
 * Configuration settings for the OpenFGA Authorization Plugin.
 * Defines all settings that can be configured in elasticsearch.yml.
 */
public class OpenFgaPluginSettings {

    private static final String SETTING_PREFIX = "openfga.";

    // ========== OpenFGA Server Settings ==========

    /**
     * OpenFGA server URL (e.g., https://openfga.example.com or http://localhost:8080)
     */
    public static final Setting<String> SERVER_URL = Setting.simpleString(
        SETTING_PREFIX + "server.url",
        "http://localhost:8080",
        Setting.Property.NodeScope
    );

    /**
     * OpenFGA store ID
     */
    public static final Setting<String> STORE_ID = Setting.simpleString(
        SETTING_PREFIX + "server.store_id",
        "",
        Setting.Property.NodeScope
    );

    /**
     * OpenFGA API token for authentication (optional, use for secured OpenFGA instances)
     */
    public static final Setting<String> API_TOKEN = Setting.simpleString(
        SETTING_PREFIX + "server.api_token",
        "",
        Setting.Property.NodeScope,
        Setting.Property.Filtered // Secure setting - won't be exposed in APIs
    );

    /**
     * Connection timeout in milliseconds
     */
    public static final Setting<Integer> TIMEOUT_MS = Setting.intSetting(
        SETTING_PREFIX + "server.timeout_ms",
        5000,
        1000,
        60000,
        Setting.Property.NodeScope
    );

    // ========== Authorization Settings ==========

    /**
     * OpenFGA object type (e.g., "document")
     */
    public static final Setting<String> OBJECT_TYPE = Setting.simpleString(
        SETTING_PREFIX + "authorization.object_type",
        "document",
        Setting.Property.NodeScope
    );

    /**
     * OpenFGA relation to check (e.g., "viewer", "reader")
     */
    public static final Setting<String> RELATION = Setting.simpleString(
        SETTING_PREFIX + "authorization.relation",
        "viewer",
        Setting.Property.NodeScope
    );

    /**
     * OpenFGA user type prefix (e.g., "user", "employee", "account")
     * Used to construct the full user identifier: "{user_type}:{user_id}"
     */
    public static final Setting<String> USER_TYPE = Setting.simpleString(
        SETTING_PREFIX + "authorization.user_type",
        "user",
        Setting.Property.NodeScope
    );

    /**
     * HTTP header name containing the user ID
     */
    public static final Setting<String> USER_HEADER = Setting.simpleString(
        SETTING_PREFIX + "authorization.user_header",
        "X-User-ID",
        Setting.Property.NodeScope
    );

    /**
     * Document field name containing the resource ID to check authorization
     */
    public static final Setting<String> RESOURCE_FIELD = Setting.simpleString(
        SETTING_PREFIX + "authorization.resource_field",
        "resource_id",
        Setting.Property.NodeScope
    );

    /**
     * Policy for handling documents with missing resource ID
     * Options: DENY (default), ALLOW, USE_DOCUMENT_ID
     */
    public static final Setting<MissingResourcePolicy> MISSING_RESOURCE_POLICY = new Setting<>(
        SETTING_PREFIX + "authorization.missing_resource_policy",
        "DENY",
        MissingResourcePolicy::valueOf,
        Setting.Property.NodeScope
    );

    // ========== Batch Settings ==========

    /**
     * Maximum number of authorization checks per batch request
     */
    public static final Setting<Integer> BATCH_MAX_SIZE = Setting.intSetting(
        SETTING_PREFIX + "batch.max_size",
        50,
        1,
        100,
        Setting.Property.NodeScope
    );

    /**
     * Maximum number of parallel batch requests
     */
    public static final Setting<Integer> BATCH_MAX_PARALLEL = Setting.intSetting(
        SETTING_PREFIX + "batch.max_parallel",
        10,
        1,
        50,
        Setting.Property.NodeScope
    );

    // ========== Index Filtering Settings ==========

    /**
     * Comma-separated list of index patterns to skip authorization (blacklist)
     * Example: ".kibana*,.elastic*,public-*"
     */
    public static final Setting<List<String>> INDEX_BLACKLIST = Setting.listSetting(
        SETTING_PREFIX + "indices.blacklist",
        Arrays.asList(".kibana*", ".elastic*", ".security*", ".monitoring*", ".ml-*", ".transform*", ".async-search*", ".apm*"),
        s -> s,
        Setting.Property.NodeScope
    );

    /**
     * Comma-separated list of index patterns to require authorization (whitelist)
     * If empty, all indices (except blacklisted) require authorization
     * Example: "documents-*,files-*"
     */
    public static final Setting<List<String>> INDEX_WHITELIST = Setting.listSetting(
        SETTING_PREFIX + "indices.whitelist",
        Arrays.asList(),
        s -> s,
        Setting.Property.NodeScope
    );

    /**
     * Enable the plugin (allows disabling without uninstalling)
     */
    public static final Setting<Boolean> ENABLED = Setting.boolSetting(
        SETTING_PREFIX + "enabled",
        true,
        Setting.Property.NodeScope
    );

    // ========== Circuit Breaker Settings ==========

    /**
     * Number of consecutive failures before opening the circuit
     */
    public static final Setting<Integer> CIRCUIT_BREAKER_FAILURE_THRESHOLD = Setting.intSetting(
        SETTING_PREFIX + "circuit_breaker.failure_threshold",
        5,
        1,
        100,
        Setting.Property.NodeScope
    );

    /**
     * Time in milliseconds to wait before attempting to close the circuit
     */
    public static final Setting<Integer> CIRCUIT_BREAKER_RESET_TIMEOUT_MS = Setting.intSetting(
        SETTING_PREFIX + "circuit_breaker.reset_timeout_ms",
        60000,
        1000,
        300000,
        Setting.Property.NodeScope
    );

    /**
     * Policy for handling documents when resource ID is missing
     */
    public enum MissingResourcePolicy {
        /**
         * Deny access to documents without resource ID (secure default)
         */
        DENY,

        /**
         * Allow access to documents without resource ID
         */
        ALLOW,

        /**
         * Use the Elasticsearch document ID as the resource ID
         */
        USE_DOCUMENT_ID
    }

    /**
     * Returns all settings defined by this plugin
     */
    public static List<Setting<?>> getAllSettings() {
        return Arrays.asList(
            SERVER_URL,
            STORE_ID,
            API_TOKEN,
            TIMEOUT_MS,
            OBJECT_TYPE,
            RELATION,
            USER_TYPE,
            USER_HEADER,
            RESOURCE_FIELD,
            MISSING_RESOURCE_POLICY,
            BATCH_MAX_SIZE,
            BATCH_MAX_PARALLEL,
            INDEX_BLACKLIST,
            INDEX_WHITELIST,
            ENABLED,
            CIRCUIT_BREAKER_FAILURE_THRESHOLD,
            CIRCUIT_BREAKER_RESET_TIMEOUT_MS
        );
    }

    private final String serverUrl;
    private final String storeId;
    private final String apiToken;
    private final int timeoutMs;
    private final String objectType;
    private final String relation;
    private final String userType;
    private final String userHeader;
    private final String resourceField;
    private final MissingResourcePolicy missingResourcePolicy;
    private final int batchMaxSize;
    private final int batchMaxParallel;
    private final List<String> indexBlacklist;
    private final List<String> indexWhitelist;
    private final boolean enabled;
    private final int circuitBreakerFailureThreshold;
    private final int circuitBreakerResetTimeoutMs;

    /**
     * Creates plugin settings from Elasticsearch settings
     */
    public OpenFgaPluginSettings(Settings settings) {
        this.serverUrl = SERVER_URL.get(settings);
        this.storeId = STORE_ID.get(settings);
        this.apiToken = API_TOKEN.get(settings);
        this.timeoutMs = TIMEOUT_MS.get(settings);
        this.objectType = OBJECT_TYPE.get(settings);
        this.relation = RELATION.get(settings);
        this.userType = USER_TYPE.get(settings);
        this.userHeader = USER_HEADER.get(settings);
        this.resourceField = RESOURCE_FIELD.get(settings);
        this.missingResourcePolicy = MISSING_RESOURCE_POLICY.get(settings);
        this.batchMaxSize = BATCH_MAX_SIZE.get(settings);
        this.batchMaxParallel = BATCH_MAX_PARALLEL.get(settings);
        this.indexBlacklist = INDEX_BLACKLIST.get(settings);
        this.indexWhitelist = INDEX_WHITELIST.get(settings);
        this.enabled = ENABLED.get(settings);
        this.circuitBreakerFailureThreshold = CIRCUIT_BREAKER_FAILURE_THRESHOLD.get(settings);
        this.circuitBreakerResetTimeoutMs = CIRCUIT_BREAKER_RESET_TIMEOUT_MS.get(settings);
    }

    // Getters
    public String getServerUrl() { return serverUrl; }
    public String getStoreId() { return storeId; }
    public String getApiToken() { return apiToken; }
    public int getTimeoutMs() { return timeoutMs; }
    public String getObjectType() { return objectType; }
    public String getRelation() { return relation; }
    public String getUserType() { return userType; }
    public String getUserHeader() { return userHeader; }
    public String getResourceField() { return resourceField; }
    public MissingResourcePolicy getMissingResourcePolicy() { return missingResourcePolicy; }
    public int getBatchMaxSize() { return batchMaxSize; }
    public int getBatchMaxParallel() { return batchMaxParallel; }
    public List<String> getIndexBlacklist() { return indexBlacklist; }
    public List<String> getIndexWhitelist() { return indexWhitelist; }
    public boolean isEnabled() { return enabled; }
    public int getCircuitBreakerFailureThreshold() { return circuitBreakerFailureThreshold; }
    public int getCircuitBreakerResetTimeoutMs() { return circuitBreakerResetTimeoutMs; }

    /**
     * Validates that required settings are configured
     */
    public void validate() {
        if (storeId == null || storeId.isEmpty()) {
            throw new IllegalArgumentException("OpenFGA store ID must be configured: " + STORE_ID.getKey());
        }
        if (serverUrl == null || serverUrl.isEmpty()) {
            throw new IllegalArgumentException("OpenFGA server URL must be configured: " + SERVER_URL.getKey());
        }
    }
}
