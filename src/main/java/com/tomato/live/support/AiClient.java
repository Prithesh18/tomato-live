package com.tomato.live.support;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Tool-calling loop against any OpenAI-compatible chat API. */
@Component
public class AiClient {
    private static final String SYSTEM = """
            You are Tomato's order support assistant. You must call get_order before answering.
            Use only facts returned by the tool. Never guess a status, time or reason.
            Write the status exactly as the tool gives it. Answer in two short sentences.""";

    private final JsonMapper json;
    private final RestClient http;
    private final String key;
    private final String model;

    public AiClient(JsonMapper json, @Value("${app.ai.api-key}") String key,
                    @Value("${app.ai.base-url}") String baseUrl, @Value("${app.ai.model}") String model) {
        this.json = json;
        this.key = key;
        this.model = model;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(3));
        factory.setReadTimeout(Duration.ofSeconds(8));
        this.http = RestClient.builder().requestFactory(factory).baseUrl(baseUrl).build();
    }

    /** Returns null when there is no key, the call fails, or the model skipped the tool. */
    public String answer(String question, long orderId, Function<Long, Map<String, Object>> getOrder) {
        if (key.isBlank()) return null;
        try {
            List<Object> messages = new ArrayList<>();
            messages.add(Map.of("role", "system", "content", SYSTEM));
            messages.add(Map.of("role", "user", "content", "Order " + orderId + ". " + question));
            Object tools = List.of(Map.of("type", "function", "function", Map.of(
                    "name", "get_order",
                    "description", "Live status, payment, ETA and delay reason of the customer's order",
                    "parameters", Map.of("type", "object",
                            "properties", Map.of("order_id", Map.of("type", "integer")),
                            "required", List.of("order_id")))));
            boolean used = false;

            for (int round = 0; round < 3; round++) {
                String response = http.post().uri("/chat/completions")
                        .header("Authorization", "Bearer " + key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(json.writeValueAsString(Map.of("model", model, "messages", messages, "tools", tools)))
                        .retrieve().body(String.class);
                JsonNode message = json.readTree(response).path("choices").path(0).path("message");
                JsonNode calls = message.path("tool_calls");
                if (calls.isEmpty()) {
                    String text = message.path("content").asString("");
                    return used && !text.isBlank() ? text : null;
                }
                messages.add(message);
                for (JsonNode call : calls) {
                    // The order id comes from our server, not from the model.
                    messages.add(Map.of("role", "tool",
                            "tool_call_id", call.path("id").asString(""),
                            "content", json.writeValueAsString(getOrder.apply(orderId))));
                    used = true;
                }
            }
        } catch (RuntimeException e) {
            LoggerFactory.getLogger(AiClient.class).warn("AI call failed: {}", e.getMessage());
        }
        return null;
    }
}
