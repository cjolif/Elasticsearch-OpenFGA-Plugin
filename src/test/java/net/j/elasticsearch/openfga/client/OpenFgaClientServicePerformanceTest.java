package net.j.elasticsearch.openfga.client;

import net.j.elasticsearch.openfga.config.OpenFgaPluginSettings;
import dev.openfga.sdk.api.client.OpenFgaClient;
import dev.openfga.sdk.api.client.model.ClientBatchCheckItem;
import dev.openfga.sdk.api.client.model.ClientBatchCheckRequest;
import dev.openfga.sdk.api.client.model.ClientBatchCheckResponse;
import dev.openfga.sdk.api.client.model.ClientBatchCheckSingleResponse;
import dev.openfga.sdk.api.configuration.ClientBatchCheckOptions;
import org.elasticsearch.common.settings.Settings;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Performance test for OpenFgaClientService with simulated network latency.
 * Verifies the plugin stays within the 50ms latency budget under various
 * conditions.
 */
class OpenFgaClientServicePerformanceTest {

    private static final long LATENCY_BUDGET_MS = 50;

    @BeforeAll
    static void warmup() throws Exception {
        // Warmup run to avoid JIT noise in measurements
        OpenFgaClientService service = createService(5, 50, 10, 5000);
        BatchCheckRequest request = buildRequest(10);
        service.batchCheck(request);
    }

    @ParameterizedTest(name = "latency={0}ms, docs={1} → expect <50ms")
    @CsvSource({
            "5,   10",
            "5,   50",
            "5,  100",
            "10,  50",
            "10, 100",
            "20,  50",
            "20, 100"
    })
    void batchCheckWithSimulatedLatency(int latencyMs, int docCount) throws Exception {
        OpenFgaClientService service = createService(latencyMs, 50, 10, 5000);
        BatchCheckRequest request = buildRequest(docCount);

        long startNanos = System.nanoTime();
        BatchCheckRequest.BatchCheckResult result = service.batchCheck(request);
        long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000;

        // Print results for visibility
        System.out.printf("  latency=%dms  docs=%-3d  elapsed=%dms  authorized=%d/%d%n",
                latencyMs, docCount, elapsedMs, result.getAuthorizedCount(), result.getTotalChecked());

        assertTrue(elapsedMs < LATENCY_BUDGET_MS,
                String.format("Expected <%dms but took %dms (latency=%dms, docs=%d)",
                        LATENCY_BUDGET_MS, elapsedMs, latencyMs, docCount));
    }

    private static OpenFgaClientService createService(int latencyMs, int batchMaxSize,
            int batchMaxParallel, int timeoutMs) throws Exception {
        Settings esSettings = Settings.builder()
                .put("openfga.server.url", "http://localhost:8080")
                .put("openfga.server.store_id", "test-store")
                .put("openfga.server.timeout_ms", timeoutMs)
                .put("openfga.batch.max_size", batchMaxSize)
                .put("openfga.batch.max_parallel", batchMaxParallel)
                .put("openfga.circuit_breaker.failure_threshold", 5)
                .put("openfga.circuit_breaker.reset_timeout_ms", 60000)
                .build();
        OpenFgaPluginSettings settings = new OpenFgaPluginSettings(esSettings);

        OpenFgaClient mockClient = mock(OpenFgaClient.class);
        when(mockClient.batchCheck(any(ClientBatchCheckRequest.class), any(ClientBatchCheckOptions.class)))
                .thenAnswer(invocation -> {
                    ClientBatchCheckRequest sdkRequest = invocation.getArgument(0);
                    return CompletableFuture.supplyAsync(() -> {
                        try {
                            Thread.sleep(latencyMs);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                        List<ClientBatchCheckSingleResponse> responses = new ArrayList<>();
                        for (ClientBatchCheckItem item : sdkRequest.getChecks()) {
                            responses.add(new ClientBatchCheckSingleResponse(
                                    true, item, item.getCorrelationId(), null));
                        }
                        return new ClientBatchCheckResponse(responses);
                    });
                });

        return new OpenFgaClientService(settings, mockClient);
    }

    private static BatchCheckRequest buildRequest(int docCount) {
        BatchCheckRequest request = BatchCheckRequest.builder("test-user", "document", "viewer");
        for (int i = 0; i < docCount; i++) {
            request.addCheck("resource-" + i, "doc-" + i);
        }
        return request;
    }
}
