package com.theragenx.intake.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.theragenx.intake.core.Catalog;
import com.theragenx.intake.core.SourceDocument;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicReference;

import static com.theragenx.intake.cli.ExtractionRequest.JSON;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class ChatCompletionsTest {
    @TempDir Path root;
    private static final String TOKEN = "dummy-secret-for-chat";

    private static String answer(String finish, String content, String refusal) {
        var envelope = JSON.createObjectNode();
        envelope.putArray("choices").addObject().put("finish_reason", finish)
                .putObject("message").put("content", content).put("refusal", refusal);
        return envelope.toString();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"literal", "envelope", "draft", "both"})
    void recordsAndReplaysTheConfiguredProtocolWithTheSameCoverageAndRetryRules(String encoding) throws Exception {
        var input = Path.of("src/test/resources/trial");
        var source = SourceDocument.discover(input).getFirst();
        var definition = Path.of("../catalog/field_catalog.json");
        var catalog = Catalog.parse(JSON.readTree(definition.toFile()));
        var draft = JSON.readTree(input.resolve("draft.json").toFile());
        var partial = answer("stop", draft.toString(), null);
        ClaudeProviderTest.fillUnknowns(draft.at("/cases/0"), catalog, catalog.json().get("fields").size());
        // A provider may echo a secret in an otherwise well-formed diagnostic note.
        ((com.fasterxml.jackson.databind.node.ObjectNode) draft.at("/cases/0/fields/0")).put("note", TOKEN);
        var sanitized = answer("stop", draft.toString().replace(TOKEN, "[redacted]"), null);
        String payload = draft.toString();
        if (encoding.equals("draft") || encoding.equals("both"))
            payload = payload.replace(TOKEN, TOKEN.replace("-", "\\u002D"));
        String complete = answer("stop", payload, null);
        if (encoding.equals("envelope") || encoding.equals("both"))
            complete = complete.replace("dummy", "d\\u0075mmy");

        var builder = RestClient.builder().baseUrl("http://localhost/proxy/v1");
        var stub = MockRestServiceServer.bindTo(builder).build();
        var sent = new AtomicReference<String>();
        stub.expect(r -> {}).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS)
                .header("Retry-After", "2").body("slow down " + TOKEN));
        stub.expect(r -> {}).andRespond(withSuccess(partial, MediaType.APPLICATION_JSON));
        stub.expect(r -> {
            assertEquals("/proxy/v1/chat/completions", r.getURI().getPath());
            assertEquals("Bearer " + TOKEN, r.getHeaders().getFirst("Authorization"));
            assertNull(r.getHeaders().getFirst("x-api-key"));
            sent.set(((MockClientHttpRequest)r).getBodyAsString(StandardCharsets.UTF_8));
        }).andRespond(withSuccess(complete, MediaType.APPLICATION_JSON));
        var delays = new ArrayList<Long>();
        var provider = new OpenAiProvider(builder.build(), "demo", TOKEN, root,
                HttpModelProvider.DEFAULT_LIMITS, delays::add, () -> 0L);
        var output = root.resolve("out");
        var command = new TrialCommand(model -> provider);
        command.run(new DefaultApplicationArguments("--live", "--batch", "--model=demo",
                "--documents=" + input, "--catalog=" + definition, "--out=" + output));
        stub.verify();
        assertEquals(2, delays.size());
        assertEquals(2000L, delays.getFirst());
        JsonNode body = JSON.readTree(sent.get());
        assertEquals("demo", body.path("model").asText());
        assertEquals("system", body.at("/messages/0/role").asText());
        assertTrue(body.at("/messages/0/content").asText().contains("Trusted catalog:"));
        assertEquals("user", body.at("/messages/1/role").asText());
        assertEquals(source.text().orElseThrow(), body.at("/messages/1/content").asText());
        assertEquals(ExtractionRequest.schema(catalog), body.at("/response_format/json_schema/schema"));
        assertTrue(body.at("/response_format/json_schema/strict").asBoolean());
        assertEquals(32000, body.get("max_completion_tokens").intValue());
        var record = RecordingStore.selected(root, source);
        assertEquals("openai", record.path("provider").asText());
        assertEquals(3, record.get("attempt").intValue());
        assertEquals(sent.get(), record.get("request").asText());
        assertEquals(sanitized, record.get("response").asText());
        try (var files = Files.walk(root.resolve("extract"))) {
            for (var file : files.filter(Files::isRegularFile).toList()) assertFalse(Files.readString(file).contains(TOKEN));
        }
        var result = JSON.readTree(output.resolve("demo.json").toFile());
        assertEquals("[redacted]", result.at("/cases/0/fields/patient_age_years/note").asText());
        assertFalse(result.toString().contains(TOKEN));
        assertEquals("openai/demo", result.get("model").asText());
        assertEquals(42, result.at("/cases/0/fields/patient_age_years/value").intValue());
        var replay = new TrialCommand(model -> { throw new AssertionError("Live provider requested"); });
        replay.run(new DefaultApplicationArguments("--replay", "--documents=" + input,
                "--catalog=" + definition, "--fixtures=" + root, "--out=" + output));
        assertEquals(result, JSON.readTree(output.resolve("demo.json").toFile()));
    }

    @Test void rejectsARefusalOrTruncationEvenIfTheContentLooksValid() {
        var empty = "{\"cases\":[]}";
        assertThrows(ModelProvider.InvalidResponseException.class,
                () -> OpenAiProvider.parseResponse(answer("length", empty, null)));
        assertThrows(ModelProvider.InvalidResponseException.class,
                () -> OpenAiProvider.parseResponse(answer("stop", empty, "Cannot process")));
        assertThrows(java.io.IOException.class, () -> OpenAiProvider.parseResponse("{}"));
        assertThrows(java.io.IOException.class, () -> OpenAiProvider.parseResponse(answer("stop", "{}", null)));
    }
}
