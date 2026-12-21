package io.github.kaltist.llmrouter.provider;

import com.sun.net.httpserver.HttpServer;
import io.github.kaltist.llmrouter.core.ChatMessage;
import io.github.kaltist.llmrouter.core.ChatRequest;
import io.github.kaltist.llmrouter.core.ChatResponse;
import io.github.kaltist.llmrouter.core.TokenEstimator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OpenAiCompatibleProviderTest {

    private HttpServer server;

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
    }

    private String startServer(int status, String responseBody,
                               AtomicReference<String> requestBody,
                               AtomicReference<String> authHeader) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            if (requestBody != null) {
                requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            }
            if (authHeader != null) {
                authHeader.set(exchange.getRequestHeaders().getFirst("Authorization"));
            }
            byte[] bytes = responseBody.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
    }

    @Test
    void sendsOpenAiRequestShapeAndParsesReply() throws Exception {
        AtomicReference<String> sentBody = new AtomicReference<>();
        AtomicReference<String> auth = new AtomicReference<>();
        String baseUrl = startServer(200, "{\"id\":\"1\",\"model\":\"deepseek-chat\",\"choices\":[{\"index\":0,"
                + "\"message\":{\"role\":\"assistant\",\"content\":\"hello back\"}}],"
                + "\"usage\":{\"prompt_tokens\":12,\"completion_tokens\":7,\"total_tokens\":19}}", sentBody, auth);
        OpenAiCompatibleProvider provider = new OpenAiCompatibleProvider("deepseek", baseUrl, "sk-test", "deepseek-chat");
        ChatRequest request = new ChatRequest(null,
                List.of(ChatMessage.system("be brief"), ChatMessage.user("hi")), 0.3, 64, "t");

        ChatResponse response = provider.chat(request);

        assertEquals("hello back", response.content());
        assertEquals("deepseek-chat", response.model());
        assertEquals("deepseek", response.provider());
        assertEquals(12, response.usage().promptTokens());
        assertEquals(7, response.usage().completionTokens());
        assertEquals("Bearer sk-test", auth.get());
        String body = sentBody.get();
        assertTrue(body.contains("\"model\":\"deepseek-chat\""));
        assertTrue(body.contains("\"role\":\"system\""));
        assertTrue(body.contains("\"role\":\"user\""));
        assertTrue(body.contains("\"stream\":false"));
        assertTrue(body.contains("\"max_tokens\":64"));
        assertTrue(body.contains("\"temperature\":0.3"));
    }

    @Test
    void modelOverrideWinsOverDefault() throws Exception {
        AtomicReference<String> sentBody = new AtomicReference<>();
        String baseUrl = startServer(200, "{\"model\":\"other\",\"choices\":[{\"message\":{\"content\":\"ok\"}}]}", sentBody, null);
        OpenAiCompatibleProvider provider = new OpenAiCompatibleProvider("p", baseUrl, "", "default-model");

        provider.chat(new ChatRequest("other", List.of(ChatMessage.user("hi")), 0.5, 16, "t"));

        assertTrue(sentBody.get().contains("\"model\":\"other\""));
        assertFalse(sentBody.get().contains("default-model"));
    }

    @Test
    void rateLimitAndServerErrorsAreRetryable() throws Exception {
        String baseUrl = startServer(429, "{\"error\":\"slow down\"}", null, null);
        OpenAiCompatibleProvider provider = new OpenAiCompatibleProvider("p", baseUrl, "k", "m");

        ProviderException error = assertThrows(ProviderException.class,
                () -> provider.chat(ChatRequest.simple("hi")));

        assertTrue(error.retryable());
        assertTrue(error.getMessage().contains("429"));
    }

    @Test
    void clientErrorsAndMalformedBodiesAreNotRetryable() throws Exception {
        String baseUrl = startServer(400, "{\"error\":\"bad request\"}", null, null);
        OpenAiCompatibleProvider provider = new OpenAiCompatibleProvider("p", baseUrl, "k", "m");
        ProviderException clientError = assertThrows(ProviderException.class,
                () -> provider.chat(ChatRequest.simple("hi")));
        assertFalse(clientError.retryable());

        server.stop(0);
        String secondBaseUrl = startServer(200, "{\"choices\":[]}", null, null);
        OpenAiCompatibleProvider second = new OpenAiCompatibleProvider("p", secondBaseUrl, "k", "m");
        ProviderException missing = assertThrows(ProviderException.class,
                () -> second.chat(ChatRequest.simple("hi")));
        assertFalse(missing.retryable());
        assertTrue(missing.getMessage().contains("choices"));
    }

    @Test
    void connectionFailuresAreRetryable() throws Exception {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        OpenAiCompatibleProvider provider = new OpenAiCompatibleProvider(
                "p", "http://127.0.0.1:" + closedPort + "/v1", "k", "m", Duration.ofSeconds(2));

        ProviderException error = assertThrows(ProviderException.class,
                () -> provider.chat(ChatRequest.simple("hi")));

        assertTrue(error.retryable());
    }

    @Test
    void missingUsageFallsBackToEstimates() throws Exception {
        String baseUrl = startServer(200, "{\"choices\":[{\"message\":{\"content\":\"abcdefgh\"}}]}", null, null);
        OpenAiCompatibleProvider provider = new OpenAiCompatibleProvider("p", baseUrl, "k", "m");
        ChatRequest request = ChatRequest.simple("hello");

        ChatResponse response = provider.chat(request);

        assertEquals(TokenEstimator.estimatePrompt(request), response.usage().promptTokens());
        assertEquals(TokenEstimator.estimateText("abcdefgh"), response.usage().completionTokens());
        assertEquals("m", response.model());
    }
}