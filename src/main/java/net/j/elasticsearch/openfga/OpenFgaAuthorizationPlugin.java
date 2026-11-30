package net.j.elasticsearch.openfga;

import net.j.elasticsearch.openfga.client.OpenFgaClientService;
import net.j.elasticsearch.openfga.client.OpenFgaException;
import net.j.elasticsearch.openfga.config.OpenFgaPluginSettings;
import net.j.elasticsearch.openfga.extractor.ResourceIdExtractor;
import net.j.elasticsearch.openfga.filter.IndexAuthorizationFilter;
import net.j.elasticsearch.openfga.filter.OpenFgaAuthorizationFilter;
import net.j.elasticsearch.openfga.extractor.UserContextExtractor;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.elasticsearch.action.support.ActionFilter;
import org.elasticsearch.common.settings.Setting;
import org.elasticsearch.common.settings.Settings;
import org.elasticsearch.plugins.ActionPlugin;
import org.elasticsearch.plugins.Plugin;
import org.elasticsearch.rest.RestHeaderDefinition;
import org.elasticsearch.threadpool.ThreadPool;

import java.io.IOException;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

/**
 * Elasticsearch plugin for document-level authorization using OpenFGA
 */
public class OpenFgaAuthorizationPlugin extends Plugin implements ActionPlugin {

    private static final Logger logger = LogManager.getLogger(OpenFgaAuthorizationPlugin.class);

    private volatile OpenFgaClientService openFgaClient;
    private volatile OpenFgaPluginSettings pluginSettings;
    private volatile IndexAuthorizationFilter indexFilter;
    private volatile ResourceIdExtractor resourceIdExtractor;
    private volatile UserContextExtractor userContextExtractor;
    private volatile ThreadPool threadPool;

    /**
     * Plugin constructor
     */
    public OpenFgaAuthorizationPlugin() {
        logger.info("OpenFGA Authorization Plugin initializing");
    }

    /**
     * Returns all settings defined by this plugin
     */
    @Override
    public List<Setting<?>> getSettings() {
        return OpenFgaPluginSettings.getAllSettings();
    }

    /**
     * Creates plugin components during node startup
     */
    @Override
    public Collection<Object> createComponents(PluginServices services) {
        Settings settings = services.environment().settings();
        pluginSettings = new OpenFgaPluginSettings(settings);
        this.threadPool = services.threadPool();

        logger.info("OpenFGA Authorization Plugin creating components");
        logger.info("  Server URL: {}", pluginSettings.getServerUrl());
        logger.info("  Store ID: {}", pluginSettings.getStoreId());
        logger.info("  Object Type: {}", pluginSettings.getObjectType());
        logger.info("  Relation: {}", pluginSettings.getRelation());
        logger.info("  User Header: {}", pluginSettings.getUserHeader());
        logger.info("  Resource Field: {}", pluginSettings.getResourceField());
        logger.info("  Batch Max Size: {}", pluginSettings.getBatchMaxSize());
        logger.info("  Batch Max Parallel: {}", pluginSettings.getBatchMaxParallel());
        logger.info("  Enabled: {}", pluginSettings.isEnabled());

        try {
            // Validate settings
            pluginSettings.validate();

            // Initialize OpenFGA client (SDK manages its own HTTP client and threading)
            openFgaClient = new OpenFgaClientService(pluginSettings);

            // Initialize filter components
            indexFilter = new IndexAuthorizationFilter(
                pluginSettings.getIndexBlacklist(),
                pluginSettings.getIndexWhitelist()
            );
            resourceIdExtractor = new ResourceIdExtractor(
                pluginSettings.getResourceField(),
                pluginSettings.getMissingResourcePolicy()
            );
            userContextExtractor = new UserContextExtractor(
                pluginSettings.getUserHeader()
            );

            logger.info("OpenFGA client service initialized successfully");

        } catch (OpenFgaException e) {
            logger.error("Failed to initialize OpenFGA client service", e);
            throw new RuntimeException("Failed to initialize OpenFGA client service", e);
        } catch (Exception e) {
            logger.error("Unexpected error during plugin initialization", e);
            throw new RuntimeException("Unexpected error during plugin initialization", e);
        }

        return Collections.emptyList();
    }

    /**
     * Registers HTTP headers that should be propagated from REST requests to the ThreadContext.
     * Without this, custom headers like X-User-ID are not available in action filters.
     */
    @Override
    public Collection<RestHeaderDefinition> getRestHeaders() {
        String headerName = pluginSettings != null ? pluginSettings.getUserHeader() : "X-User-ID";
        return List.of(new RestHeaderDefinition(headerName, false));
    }

    /**
     * Returns action filters provided by this plugin.
     *
     * NOTE: In ES 8.x, getActionFilters() is called BEFORE createComponents(),
     * so we use Supplier-based lazy initialization. The filter is always registered
     * but resolves its dependencies at request time when they are guaranteed to be ready.
     */
    @Override
    public List<ActionFilter> getActionFilters() {
        logger.info("Registering OpenFGA authorization action filter");

        OpenFgaAuthorizationFilter authorizationFilter = new OpenFgaAuthorizationFilter(
            () -> openFgaClient,
            () -> pluginSettings,
            () -> indexFilter,
            () -> resourceIdExtractor,
            () -> userContextExtractor,
            () -> threadPool
        );

        return List.of(authorizationFilter);
    }

    /**
     * Cleanup when plugin is closed
     */
    @Override
    public void close() throws IOException {
        logger.info("OpenFGA Authorization Plugin shutting down");

        if (openFgaClient != null) {
            try {
                openFgaClient.close();
                logger.info("OpenFGA client service closed successfully");
            } catch (Exception e) {
                logger.error("Error closing OpenFGA client service", e);
            }
        }

        super.close();
    }
}
