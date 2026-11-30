package net.j.elasticsearch.openfga.config;

import org.elasticsearch.common.settings.Settings;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class OpenFgaPluginSettingsTest {

    @Test
    void testDefaultSettings() {
        Settings settings = Settings.builder()
            .put("openfga.server.store_id", "test-store-123")
            .build();

        OpenFgaPluginSettings pluginSettings = new OpenFgaPluginSettings(settings);

        assertEquals("http://localhost:8080", pluginSettings.getServerUrl());
        assertEquals("test-store-123", pluginSettings.getStoreId());
        assertEquals("", pluginSettings.getApiToken());
        assertEquals(5000, pluginSettings.getTimeoutMs());
        assertEquals("document", pluginSettings.getObjectType());
        assertEquals("viewer", pluginSettings.getRelation());
        assertEquals("user", pluginSettings.getUserType());
        assertEquals("X-User-ID", pluginSettings.getUserHeader());
        assertEquals("resource_id", pluginSettings.getResourceField());
        assertEquals(50, pluginSettings.getBatchMaxSize());
        assertEquals(10, pluginSettings.getBatchMaxParallel());
        assertTrue(pluginSettings.isEnabled());
    }

    @Test
    void testCustomSettings() {
        Settings settings = Settings.builder()
            .put("openfga.server.url", "https://openfga.example.com")
            .put("openfga.server.store_id", "custom-store-456")
            .put("openfga.server.api_token", "secret-token")
            .put("openfga.server.timeout_ms", 10000)
            .put("openfga.authorization.object_type", "file")
            .put("openfga.authorization.relation", "reader")
            .put("openfga.authorization.user_type", "employee")
            .put("openfga.authorization.user_header", "X-Custom-User")
            .put("openfga.authorization.resource_field", "file_id")
            .put("openfga.batch.max_size", 100)
            .put("openfga.batch.max_parallel", 20)

            .put("openfga.enabled", false)
            .build();

        OpenFgaPluginSettings pluginSettings = new OpenFgaPluginSettings(settings);

        assertEquals("https://openfga.example.com", pluginSettings.getServerUrl());
        assertEquals("custom-store-456", pluginSettings.getStoreId());
        assertEquals("secret-token", pluginSettings.getApiToken());
        assertEquals(10000, pluginSettings.getTimeoutMs());
        assertEquals("file", pluginSettings.getObjectType());
        assertEquals("reader", pluginSettings.getRelation());
        assertEquals("employee", pluginSettings.getUserType());
        assertEquals("X-Custom-User", pluginSettings.getUserHeader());
        assertEquals("file_id", pluginSettings.getResourceField());
        assertEquals(100, pluginSettings.getBatchMaxSize());
        assertEquals(20, pluginSettings.getBatchMaxParallel());
        assertFalse(pluginSettings.isEnabled());
    }

    @Test
    void testMissingResourcePolicy() {
        Settings allowSettings = Settings.builder()
            .put("openfga.server.store_id", "test-store")
            .put("openfga.authorization.missing_resource_policy", "ALLOW")
            .build();

        OpenFgaPluginSettings allowPluginSettings = new OpenFgaPluginSettings(allowSettings);
        assertEquals(
            OpenFgaPluginSettings.MissingResourcePolicy.ALLOW,
            allowPluginSettings.getMissingResourcePolicy()
        );

        Settings denySettings = Settings.builder()
            .put("openfga.server.store_id", "test-store")
            .put("openfga.authorization.missing_resource_policy", "DENY")
            .build();

        OpenFgaPluginSettings denyPluginSettings = new OpenFgaPluginSettings(denySettings);
        assertEquals(
            OpenFgaPluginSettings.MissingResourcePolicy.DENY,
            denyPluginSettings.getMissingResourcePolicy()
        );

        Settings useDocIdSettings = Settings.builder()
            .put("openfga.server.store_id", "test-store")
            .put("openfga.authorization.missing_resource_policy", "USE_DOCUMENT_ID")
            .build();

        OpenFgaPluginSettings useDocIdPluginSettings = new OpenFgaPluginSettings(useDocIdSettings);
        assertEquals(
            OpenFgaPluginSettings.MissingResourcePolicy.USE_DOCUMENT_ID,
            useDocIdPluginSettings.getMissingResourcePolicy()
        );
    }

    @Test
    void testIndexBlacklist() {
        Settings settings = Settings.builder()
            .put("openfga.server.store_id", "test-store")
            .putList("openfga.indices.blacklist", ".kibana*", ".elastic*", "public-*")
            .build();

        OpenFgaPluginSettings pluginSettings = new OpenFgaPluginSettings(settings);

        assertEquals(3, pluginSettings.getIndexBlacklist().size());
        assertTrue(pluginSettings.getIndexBlacklist().contains(".kibana*"));
        assertTrue(pluginSettings.getIndexBlacklist().contains(".elastic*"));
        assertTrue(pluginSettings.getIndexBlacklist().contains("public-*"));
    }

    @Test
    void testIndexWhitelist() {
        Settings settings = Settings.builder()
            .put("openfga.server.store_id", "test-store")
            .putList("openfga.indices.whitelist", "documents-*", "files-*")
            .build();

        OpenFgaPluginSettings pluginSettings = new OpenFgaPluginSettings(settings);

        assertEquals(2, pluginSettings.getIndexWhitelist().size());
        assertTrue(pluginSettings.getIndexWhitelist().contains("documents-*"));
        assertTrue(pluginSettings.getIndexWhitelist().contains("files-*"));
    }

    @Test
    void testCircuitBreakerSettings() {
        Settings settings = Settings.builder()
            .put("openfga.server.store_id", "test-store")
            .put("openfga.circuit_breaker.failure_threshold", 10)
            .put("openfga.circuit_breaker.reset_timeout_ms", 120000)
            .build();

        OpenFgaPluginSettings pluginSettings = new OpenFgaPluginSettings(settings);

        assertEquals(10, pluginSettings.getCircuitBreakerFailureThreshold());
        assertEquals(120000, pluginSettings.getCircuitBreakerResetTimeoutMs());
    }

    @Test
    void testValidation_MissingStoreId() {
        Settings settings = Settings.builder().build();

        OpenFgaPluginSettings pluginSettings = new OpenFgaPluginSettings(settings);

        assertThrows(IllegalArgumentException.class, pluginSettings::validate);
    }

    @Test
    void testValidation_EmptyStoreId() {
        Settings settings = Settings.builder()
            .put("openfga.server.store_id", "")
            .build();

        OpenFgaPluginSettings pluginSettings = new OpenFgaPluginSettings(settings);

        assertThrows(IllegalArgumentException.class, pluginSettings::validate);
    }

    @Test
    void testValidation_ValidSettings() {
        Settings settings = Settings.builder()
            .put("openfga.server.url", "https://openfga.example.com")
            .put("openfga.server.store_id", "valid-store-123")
            .build();

        OpenFgaPluginSettings pluginSettings = new OpenFgaPluginSettings(settings);

        assertDoesNotThrow(pluginSettings::validate);
    }

    @Test
    void testGetAllSettings() {
        var allSettings = OpenFgaPluginSettings.getAllSettings();

        assertNotNull(allSettings);
        assertFalse(allSettings.isEmpty());
        assertTrue(allSettings.size() > 10);
    }
}
