package net.j.elasticsearch.openfga.client;

import net.j.elasticsearch.openfga.config.OpenFgaPluginSettings;
import dev.openfga.sdk.api.client.OpenFgaClient;
import dev.openfga.sdk.api.configuration.ClientBatchCheckOptions;
import dev.openfga.sdk.api.client.model.ClientBatchCheckItem;
import dev.openfga.sdk.api.client.model.ClientBatchCheckRequest;
import dev.openfga.sdk.api.client.model.ClientBatchCheckResponse;
import dev.openfga.sdk.api.client.model.ClientBatchCheckSingleResponse;
import dev.openfga.sdk.api.configuration.ApiToken;
import dev.openfga.sdk.api.configuration.ClientConfiguration;
import dev.openfga.sdk.api.configuration.Credentials;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.Closeable;
import java.util.*;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Service for interacting with OpenFGA for authorization checks.
 * Uses the official OpenFGA Java SDK for batch authorization checks.
 */
public class OpenFgaClientService implements Closeable {

    private static final Logger logger = LogManager.getLogger(OpenFgaClientService.class);

    private final OpenFgaPluginSettings settings;
    private final CircuitBreaker circuitBreaker;
    private final OpenFgaClient fgaClient;

    /**
     * Creates a new OpenFGA client service
     */
    public OpenFgaClientService(OpenFgaPluginSettings settings) throws OpenFgaException {
        this.settings = settings;

        this.circuitBreaker = new CircuitBreaker(
            settings.getCircuitBreakerFailureThreshold(),
            settings.getCircuitBreakerResetTimeoutMs()
        );

        try {
            var configBuilder = new ClientConfiguration()
                .apiUrl(settings.getServerUrl())
                .storeId(settings.getStoreId());

            String apiToken = settings.getApiToken();
            if (apiToken != null && !apiToken.isEmpty()) {
                configBuilder.credentials(new Credentials(new ApiToken(apiToken)));
            }

            this.fgaClient = new OpenFgaClient(configBuilder);

            logger.info("OpenFGA SDK client initialized - server: {}, store: {}",
                settings.getServerUrl(), settings.getStoreId());
        } catch (Exception e) {
            throw new OpenFgaException("Failed to initialize OpenFGA SDK client", e);
        }
    }

    // Visible for testing
    OpenFgaClientService(OpenFgaPluginSettings settings, OpenFgaClient fgaClient) {
        this.settings = settings;
        this.fgaClient = fgaClient;
        this.circuitBreaker = new CircuitBreaker(
            settings.getCircuitBreakerFailureThreshold(),
            settings.getCircuitBreakerResetTimeoutMs()
        );
    }

    /**
     * Performs batch authorization checks using the OpenFGA SDK.
     */
    public BatchCheckRequest.BatchCheckResult batchCheck(BatchCheckRequest request) throws OpenFgaException {
        if (request == null || request.isEmpty()) {
            return new BatchCheckRequest.BatchCheckResult(Collections.emptyMap(), 0);
        }

        if (!circuitBreaker.allowRequest()) {
            throw new OpenFgaException(
                "Circuit breaker is open due to repeated failures. Please check OpenFGA server health."
            );
        }

        try {
            logger.debug("Performing batch check for {} documents", request.size());

            Map<String, Boolean> results = executeSdkBatchCheck(request);

            circuitBreaker.recordSuccess();
            logger.debug("Batch check completed successfully: {}/{} documents authorized",
                results.values().stream().filter(Boolean::booleanValue).count(),
                results.size());

            return new BatchCheckRequest.BatchCheckResult(results, request.size());

        } catch (OpenFgaException e) {
            circuitBreaker.recordFailure();
            logger.error("OpenFGA check failed, denying all documents", e);
            throw e;
        }
    }

    /**
     * Executes batch check using the OpenFGA SDK's clientBatchCheck method.
     */
    private Map<String, Boolean> executeSdkBatchCheck(BatchCheckRequest batch) throws OpenFgaException {
        Map<String, String> correlationMap = batch.getCorrelationMap();
        List<BatchCheckRequest.CheckItem> items = batch.getItems();

        // Build SDK batch check items
        List<ClientBatchCheckItem> sdkItems = new ArrayList<>();
        for (BatchCheckRequest.CheckItem item : items) {
            var sdkItem = new ClientBatchCheckItem()
                .user(settings.getUserType() + ":" + batch.getUserId())
                .relation(batch.getRelation())
                ._object(item.getObjectId(batch.getObjectType()))
                .correlationId(item.getCorrelationId());
            sdkItems.add(sdkItem);
        }

        var sdkRequest = new ClientBatchCheckRequest().checks(sdkItems);
        var options = new ClientBatchCheckOptions()
            .maxBatchSize(settings.getBatchMaxSize())
            .maxParallelRequests(settings.getBatchMaxParallel());

        try {
            ClientBatchCheckResponse response = fgaClient
                .batchCheck(sdkRequest, options)
                .get(settings.getTimeoutMs(), TimeUnit.MILLISECONDS);

            // Map SDK response back to our result format
            Map<String, Boolean> results = new HashMap<>();
            for (ClientBatchCheckSingleResponse singleResponse : response.getResult()) {
                String correlationId = singleResponse.getCorrelationId();
                String documentId = correlationMap.get(correlationId);
                if (documentId != null) {
                    boolean allowed = singleResponse.isAllowed();
                    results.put(documentId, allowed);
                    if (singleResponse.getError() != null) {
                        logger.warn("Check error for document {}: {}", documentId, singleResponse.getError());
                    }
                }
            }

            // Handle any items that didn't get a response (fail-closed: deny access)
            for (Map.Entry<String, String> entry : correlationMap.entrySet()) {
                String documentId = entry.getValue();
                if (!results.containsKey(documentId)) {
                    logger.warn("No response received for document {}, denying access", documentId);
                    results.put(documentId, false);
                }
            }

            return results;

        } catch (TimeoutException e) {
            throw new OpenFgaException("Batch check timed out after " + settings.getTimeoutMs() + "ms", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            throw new OpenFgaException("Batch check failed: " + cause.getMessage(), cause);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new OpenFgaException("Batch check interrupted", e);
        } catch (Exception e) {
            throw new OpenFgaException("Batch check failed: " + e.getMessage(), e);
        }
    }

    @Override
    public void close() {
        logger.info("Shutting down OpenFGA client service");
    }

    /**
     * Simple circuit breaker implementation
     */
    private static class CircuitBreaker {
        private final int failureThreshold;
        private final long resetTimeoutMs;
        private final AtomicInteger failureCount = new AtomicInteger(0);
        private final AtomicLong lastFailureTime = new AtomicLong(0);
        private volatile boolean open = false;

        CircuitBreaker(int failureThreshold, long resetTimeoutMs) {
            this.failureThreshold = failureThreshold;
            this.resetTimeoutMs = resetTimeoutMs;
        }

        boolean allowRequest() {
            if (!open) {
                return true;
            }

            long now = System.currentTimeMillis();
            if (now - lastFailureTime.get() >= resetTimeoutMs) {
                logger.info("Circuit breaker attempting to close (timeout elapsed)");
                open = false;
                failureCount.set(0);
                return true;
            }

            return false;
        }

        void recordSuccess() {
            failureCount.set(0);
            if (open) {
                logger.info("Circuit breaker closed (request succeeded)");
                open = false;
            }
        }

        void recordFailure() {
            lastFailureTime.set(System.currentTimeMillis());
            int failures = failureCount.incrementAndGet();

            if (failures >= failureThreshold && !open) {
                logger.error("Circuit breaker opened after {} consecutive failures", failures);
                open = true;
            }
        }
    }
}
