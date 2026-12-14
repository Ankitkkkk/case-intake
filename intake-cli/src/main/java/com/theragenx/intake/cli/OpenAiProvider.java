package com.theragenx.intake.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.theragenx.intake.core.Catalog;
import com.theragenx.intake.core.SourceDocument;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.nio.file.Path;
import java.util.function.LongSupplier;

/** Chat Completions endpoints supporting strict JSON schema responses. */
final class OpenAiProvider extends HttpModelProvider {
    OpenAiProvider(RestClient client, String model, String key, Path fixtures,
                   Limits limits, Delay delay, LongSupplier clock) {
        super(ProviderProtocol.OPENAI, client, model, key, fixtures, limits, delay, clock);
    }

    @Override RestClient.RequestBodySpec post(RestClient client, String key) {
        return client.post().uri("/chat/completions").headers(headers -> headers.setBearerAuth(key));
    }

    @Override JsonNode request(String model, int maxTokens, SourceDocument source, Catalog catalog) {
        var body = ExtractionRequest.JSON.createObjectNode().put("model", model)
                .put("max_completion_tokens", maxTokens);
        var messages = body.putArray("messages");
        messages.addObject().put("role", "system").put("content", ExtractionRequest.instructions(catalog));
        messages.addObject().put("role", "user").put("content", source.text().orElseThrow());
        body.putObject("response_format").put("type", "json_schema")
                .putObject("json_schema").put("name", "case_intake").put("strict", true)
                .set("schema", ExtractionRequest.schema(catalog));
        return body;
    }

    static JsonNode parseResponse(String response) throws IOException {
        var choice = readJson(response).at("/choices/0");
        var finish = choice.path("finish_reason");
        var message = choice.path("message");
        if (!finish.isTextual()) throw new IOException("Missing completion finish reason");
        if (!"stop".equals(finish.textValue()) || message.hasNonNull("refusal")) {
            throw new InvalidResponseException("Chat completion refused or incomplete");
        }
        return parseDraft(message.path("content").textValue());
    }
}
