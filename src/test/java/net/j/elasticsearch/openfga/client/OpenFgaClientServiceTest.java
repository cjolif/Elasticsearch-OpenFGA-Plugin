package net.j.elasticsearch.openfga.client;

import net.j.elasticsearch.openfga.config.OpenFgaPluginSettings;
import dev.openfga.sdk.api.client.OpenFgaClient;
import dev.openfga.sdk.api.client.model.ClientBatchCheckItem;
import dev.openfga.sdk.api.client.model.ClientBatchCheckRequest;
import dev.openfga.sdk.api.client.model.ClientBatchCheckResponse;
import dev.openfga.sdk.api.client.model.ClientBatchCheckSingleResponse;
import dev.openfga.sdk.api.configuration.ClientBatchCheckOptions;
import org.elasticsearch.common.settings.Settings;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OpenFgaClientServiceTest {

    @Test
    void batchCheckUsesDefaultUserType() throws Exception {
        List<ClientBatchCheckItem> sentItems = runBatchCheck(Settings.builder());

        assertEquals(2, sentItems.size());
        sentItems.forEach(item -> assertEquals("user:alice", item.getUser()));
    }

    @Test
    void batchCheckUsesConfiguredUserType() throws Exception {
        List<ClientBatchCheckItem> sentItems = runBatchCheck(
            Settings.builder().put("openfga.authorization.user_type", "employee")
        );

        assertEquals(2, sentItems.size());
        sentItems.forEach(item -> assertEquals("employee:alice", item.getUser()));
    }

    private static List<ClientBatchCheckItem> runBatchCheck(Settings.Builder settingsBuilder) throws Exception {
        OpenFgaPluginSettings settings = new OpenFgaPluginSettings(
            settingsBuilder.put("openfga.server.store_id", "test-store").build()
        );

        OpenFgaClient mockClient = mock(OpenFgaClient.class);
        when(mockClient.batchCheck(any(ClientBatchCheckRequest.class), any(ClientBatchCheckOptions.class)))
            .thenAnswer(invocation -> {
                ClientBatchCheckRequest sdkRequest = invocation.getArgument(0);
                List<ClientBatchCheckSingleResponse> responses = new ArrayList<>();
                for (ClientBatchCheckItem item : sdkRequest.getChecks()) {
                    responses.add(new ClientBatchCheckSingleResponse(true, item, item.getCorrelationId(), null));
                }
                return CompletableFuture.completedFuture(new ClientBatchCheckResponse(responses));
            });

        OpenFgaClientService service = new OpenFgaClientService(settings, mockClient);
        BatchCheckRequest request = BatchCheckRequest.builder("alice", "document", "viewer");
        request.addCheck("resource-1", "doc-1");
        request.addCheck("resource-2", "doc-2");

        service.batchCheck(request);

        ArgumentCaptor<ClientBatchCheckRequest> captor = ArgumentCaptor.forClass(ClientBatchCheckRequest.class);
        verify(mockClient).batchCheck(captor.capture(), any(ClientBatchCheckOptions.class));
        return captor.getValue().getChecks();
    }
}
