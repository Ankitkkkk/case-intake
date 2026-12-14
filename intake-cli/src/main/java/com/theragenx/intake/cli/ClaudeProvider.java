package com.theragenx.intake.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.theragenx.intake.core.Catalog;
import com.theragenx.intake.core.SourceDocument;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.function.LongSupplier;

public final class ClaudeProvider extends HttpModelProvider {
    public static final String DEFAULT_MODEL = "claude-sonnet-5-5";
    public static final String PROVIDER_NAME = "anthropic";
    static final java.util.Set<String> EFFORTS = java.util.Set.of("low","medium","high","xhigh","max");
    public static final String DEFAULT_EFFORT = "medium";

    public static ClaudeProvider create(String baseUrl, String model, String apiKey, Path fixtures) {
        return create(baseUrl, model, apiKey, fixtures, DEFAULT_LIMITS,
                DEFAULT_CONNECT_TIMEOUT,DEFAULT_READ_TIMEOUT,DEFAULT_EFFORT);
    }

    public static ClaudeProvider create(String baseUrl, String model, String apiKey, Path fixtures,
                                       Limits limits, Duration connectTimeout, Duration readTimeout, String effort) {
        return new ClaudeProvider(client(baseUrl, connectTimeout, readTimeout), model, apiKey, fixtures,
                limits, effort, Thread::sleep, System::currentTimeMillis);
    }

    ClaudeProvider(RestClient client, String model, String key, Path fixtures,
                   Limits limits, String effort, Delay delay, LongSupplier clock) {
        super(ProviderProtocol.ANTHROPIC, client, model == null || model.isBlank() ? DEFAULT_MODEL : model,
                key, fixtures, limits, delay, clock);
        if (effort == null || !EFFORTS.contains(effort)) throw new IllegalArgumentException("Invalid Claude effort");
        this.effort = effort;
    }

    private final String effort;

    @Override RestClient.RequestBodySpec post(RestClient client, String key) {
        return client.post().uri("/v1/messages").header("x-api-key", key)
                .header("anthropic-version", "2026-10-21");
    }

    @Override JsonNode request(String model, int maxTokens, SourceDocument source, Catalog catalog) {
        return ExtractionRequest.body(model, maxTokens, effort, source, catalog);
    }

    public static JsonNode parseResponse(String body) throws IOException {
        JsonNode envelope = readJson(body);
        var reason = envelope.path("stop_reason");
        if (!reason.isTextual()) throw new IOException("Missing Claude stop reason");
        if (!reason.asText().equals("end_turn"))
            throw new InvalidResponseException("Claude did not complete extraction");
        var content = envelope.path("content");
        if (!content.isArray()) throw new IOException("Missing Claude content");
        var text = new StringBuilder();
        for (var block : content) {
            if (block.path("type").asText().equals("text")) {
                if (!block.path("text").isTextual()) throw new IOException("Invalid Claude text block");
                text.append(block.get("text").textValue());
            }
        }
        return parseDraft(text.toString());
    }
}
