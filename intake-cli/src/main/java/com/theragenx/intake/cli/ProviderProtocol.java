package com.theragenx.intake.cli;

import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;

/** The protocol named in each recording determines how to decode it, even in a mixed batch. */
enum ProviderProtocol {
    ANTHROPIC(ClaudeProvider.PROVIDER_NAME, "Claude", "https://api.anthropic.com"),
    OPENAI("openai", "OpenAI", "https://api.openai.com/v1");

    final String id;
    final String label;
    final String baseUrl;

    ProviderProtocol(String id, String label, String baseUrl) {
        this.id = id;
        this.label = label;
        this.baseUrl = baseUrl;
    }

    static ProviderProtocol find(String id) {
        for (var protocol : values()) if (protocol.id.equals(id)) return protocol;
        throw new IllegalArgumentException("Unsupported INTAKE_PROVIDER. Choose anthropic or openai");
    }

    void verifyRequest(JsonNode record, String source) throws IOException {
        var request = ExtractionRequest.JSON.readTree(record.get("request").textValue());
        if (request == null || !request.isObject()) throw new IOException("Invalid recorded request");
        // Earlier fixtures may omit the message array. Do not compare prompts or catalog versions.
        if (!request.has("messages")) return;
        var user = switch (this) {
            case ANTHROPIC -> request.at("/messages/0");
            case OPENAI -> request.at("/messages/1");
        };
        if (!record.get("model").equals(request.get("model")) || !"user".equals(user.path("role").textValue())
                || !source.equals(user.path("content").textValue())) {
            throw new IOException("Recorded request disagrees with provider, model or source");
        }
    }

    JsonNode parse(String response) throws IOException {
        return switch (this) {
            case ANTHROPIC -> ClaudeProvider.parseResponse(response);
            case OPENAI -> OpenAiProvider.parseResponse(response);
        };
    }
}
