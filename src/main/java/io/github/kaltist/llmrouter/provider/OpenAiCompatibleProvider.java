package io.github.kaltist.llmrouter.provider;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.kaltist.llmrouter.core.ChatMessage;
import io.github.kaltist.llmrouter.core.ChatRequest;
import io.github.kaltist.llmrouter.core.ChatResponse;
import io.github.kaltist.llmrouter.core.TokenEstimator;
import io.github.kaltist.llmrouter.core.TokenUsage;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.Objects;

/**
 * Adapter for any OpenAI-compatible {@code /chat/completions} endpoint
 * (OpenAI, DeepSeek, vLLM, Ollama's OpenAI compatibility layer, ...).
 * Non-streaming only; relies on java.net.http and Jackson.
 */
public final class OpenAiCompatibleProvider implements LlmProvider {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final int ERROR_BODY_LIMIT = 300;

    private final String name;
    private final String endpoint;
    private final String apiKey;
    private final String defaultModel;
    private final Duration requestTimeout;
    private final HttpClient httpClient;

    public OpenAiCompatibleProvider(String name, String baseUrl, String apiKey, String defaultModel) {
        this(name, baseUrl, apiKey, defaultModel, Duration.ofSeconds(30));
    }

    public OpenAiCompatibleProvider(String name, String baseUrl, String apiKey, String defaultModel,
                                    Duration requestTimeout) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("name must not be blank");
        }
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalArgumentException("baseUrl must not be blank");
        }
        this.name = name;
        this.endpoint = (baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl)
                + "/chat/completions";
        this.apiKey = apiKey == null ? "" : apiKey;
        this.defaultModel = defaultModel;
        this.requestTimeout = Objects.requireNonNull(requestTimeout, "requestTimeout");
        this.httpClient = HttpClient.newBuilder().connectTimeout(requestTimeout).build();
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public ChatResponse chat(ChatRequest request) {
        String model = request.model() != null && !request.model().isBlank() ? request.model() : defaultModel;
        if (model == null || model.isBlank()) {
            throw new ProviderException(name + ": no model configured", false);
        }
        String payload = buildPayload(request, model);
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(endpoint))
                .timeout(requestTimeout)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8));
        if (!apiKey.isBlank()) {
            builder.header("Authorization", "Bearer " + apiKey);
        }
        HttpResponse<String> response;
        try {
            response = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new ProviderException(name + ": upstream I/O error: " + e.getMessage(), true, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ProviderException(name + ": interrupted while calling upstream", false, e);
        }
        int status = response.statusCode();
        String body = response.body() == null ? "" : response.body();
        if (status < 200 || status >= 300) {
            boolean retryable = status == 429 || status >= 500;
            throw new ProviderException(name + ": upstream HTTP " + status + ": " + truncate(body), retryable);
        }
        return parseResponse(body, model, request);
    }

    private String buildPayload(ChatRequest request, String model) {
        ObjectNode root = MAPPER.createObjectNode();
        root.put("model", model);
        ArrayNode messages = root.putArray("messages");
        for (ChatMessage message : request.messages()) {
            ObjectNode node = messages.addObject();
            node.put("role", message.role().name().toLowerCase(Locale.ROOT));
            node.put("content", message.content());
        }
        root.put("temperature", request.temperature());
        root.put("max_tokens", request.maxTokens());
        root.put("stream", false);
        try {
            return MAPPER.writeValueAsString(root);
        } catch (JsonProcessingException e) {
            throw new ProviderException(name + ": could not serialise request", false, e);
        }
    }

    private ChatResponse parseResponse(String body, String requestedModel, ChatRequest request) {
        JsonNode root;
        try {
            root = MAPPER.readTree(body);
        } catch (JsonProcessingException e) {
            throw new ProviderException(name + ": upstream returned invalid JSON", false, e);
        }
        JsonNode contentNode = root.path("choices").path(0).path("message").get("content");
        if (contentNode == null || contentNode.isNull()) {
            throw new ProviderException(name + ": upstream response has no choices[0].message.content", false);
        }
        String content = contentNode.asText();
        String model = root.path("model").asText(requestedModel);
        JsonNode usage = root.path("usage");
        int promptTokens = usage.path("prompt_tokens").isNumber()
                ? usage.path("prompt_tokens").asInt() : TokenEstimator.estimatePrompt(request);
        int completionTokens = usage.path("completion_tokens").isNumber()
                ? usage.path("completion_tokens").asInt() : TokenEstimator.estimateText(content);
        return new ChatResponse(content, model, name, new TokenUsage(promptTokens, completionTokens),
                0.0, 0L, false);
    }

    private static String truncate(String value) {
        return value.length() <= ERROR_BODY_LIMIT ? value : value.substring(0, ERROR_BODY_LIMIT) + "...";
    }
}