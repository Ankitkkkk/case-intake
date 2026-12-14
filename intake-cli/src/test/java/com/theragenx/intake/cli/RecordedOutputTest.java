package com.theragenx.intake.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.theragenx.intake.core.CaseAssembler;
import com.theragenx.intake.core.Catalog;
import com.theragenx.intake.core.SourceDocument;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class RecordedOutputTest {
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"partial", "duplicate", "exhausted"})
    void liveCoverageAndReplay(String scenario, @TempDir Path root) throws Exception {
        var json = new ObjectMapper();
        var input = Path.of("src/test/resources/trial");
        var catalogFile = Path.of("../catalog/field_catalog.json");
        var catalog = Catalog.parse(json.readTree(catalogFile.toFile()));
        var draft = json.readTree(input.resolve("draft.json").toFile());
        var candidate = draft.at("/cases/0");
        ClaudeProviderTest.fillUnknowns(candidate, catalog, 8);
        var empty = candidate.deepCopy();
        empty.get("elements").forEach(e -> ((ObjectNode)e).put("present", false));
        ((ArrayNode) empty.get("fields")).removeAll();
        ((ArrayNode) draft.get("cases")).insert(0, empty);
        String partial = draft.toString();
        ClaudeProviderTest.fillUnknowns(candidate, catalog, 16);
        String complete = draft.toString();
        ((ObjectNode)candidate.at("/fields/15")).put("field_id",candidate.at("/fields/0/field_id").asText());
        var builder = RestClient.builder().baseUrl("http://localhost");
        var stub = MockRestServiceServer.bindTo(builder).build();
        boolean exhausted = "exhausted".equals(scenario);
        int count = exhausted ? 3 : 2;
        for (int i = 0; i < count; i++) {
            String body = exhausted ? partial : i == 1 ? complete : "duplicate".equals(scenario) ? draft.toString() : partial;
            stub.expect(r -> {}).andRespond(withSuccess(ClaudeProviderTest.response("end_turn",body), MediaType.APPLICATION_JSON));
        }
        var provider = new ClaudeProvider(builder.build(), "test-model", "dummy", root,
                ClaudeProvider.DEFAULT_LIMITS, ClaudeProvider.DEFAULT_EFFORT, millis -> {}, () -> 0L);
        var command = new TrialCommand(model -> provider);
        var args = new DefaultApplicationArguments("--id=demo", "--documents=" + input, "--catalog=" + catalogFile,
                "--out=" + root.resolve("live"), "--live", "--model=test-model");
        if (exhausted) assertTrue(assertThrows(IllegalStateException.class, () -> command.run(args)).getMessage().contains("demo"));
        else command.run(args);
        stub.verify();
        try (var paths = Files.walk(root.resolve("extract/demo"))) {
            assertEquals("attempt-0000000" + count + ".json", Files.readString(paths.filter(p -> p.endsWith("selected")).findFirst().orElseThrow()));
        }
        var result = json.readTree(root.resolve("live/demo.json").toFile());
        assertEquals("anthropic/test-model", result.get("model").textValue());
        assertTrue(result.get("flags").isEmpty());
        assertEquals(42, result.at("/cases/0/fields/patient_age_years/value").asInt());
        command.run(new DefaultApplicationArguments("--replay", "--documents=" + input, "--catalog=" + catalogFile,
                "--fixtures=" + root, "--out=" + root.resolve("replay")));
        assertEquals(result, json.readTree(root.resolve("replay/demo.json").toFile()));
    }

    @Test void selectionFollowsOutputWhenASecondResponseIsTruncated(@TempDir Path root) throws Exception {
        var json = new ObjectMapper();
        Path input = Path.of("src/test/resources/trial");
        Path catalogFile = Path.of("../catalog/field_catalog.json");
        var catalog = Catalog.parse(json.readTree(catalogFile.toFile()));
        var source = SourceDocument.discover(input).getFirst();
        var args = new DefaultApplicationArguments("--id=demo", "--documents=" + input,
                "--catalog=" + catalogFile, "--out=" + root, "--live", "--model=test-model");
        var builder = RestClient.builder().baseUrl("http://localhost");
        var stub = MockRestServiceServer.bindTo(builder).build();
        var fullDraft = json.readTree(input.resolve("draft.json").toFile());
        ClaudeProviderTest.fillUnknowns(fullDraft.at("/cases/0"), catalog, 16);
        String first = ClaudeProviderTest.response("end_turn", fullDraft.toString());
        String second = ClaudeProviderTest.response("max_tokens", "{");
        stub.expect(r -> {}).andRespond(withSuccess(first, MediaType.APPLICATION_JSON));
        stub.expect(r -> {}).andRespond(withSuccess(first, MediaType.APPLICATION_JSON));
        stub.expect(r -> {}).andRespond(withSuccess(second, MediaType.APPLICATION_JSON));
        stub.expect(r -> {}).andRespond(withSuccess(second, MediaType.APPLICATION_JSON));
        var provider = new ClaudeProvider(builder.build(), "test-model", "dummy-key", root,
                ClaudeProvider.DEFAULT_LIMITS, ClaudeProvider.DEFAULT_EFFORT, millis -> fail("Unexpected retry"), () -> 0L);
        var command = new TrialCommand(model -> provider);
        command.run(args);
        assertEquals(1, json.readTree(root.resolve("demo.json").toFile()).path("cases").size());
        Path output = root.resolve("demo.json");
        String previous = Files.readString(output);
        var blocked = new DefaultApplicationArguments("--id=demo", "--documents=" + input,
                "--catalog=" + catalogFile, "--out=" + output, "--live", "--model=test-model");
        Path selected;
        try (var paths = Files.walk(root.resolve("extract/demo"))) {
            selected = paths.filter(p -> p.endsWith("selected")).findFirst().orElseThrow();
        }
        for (int i = 2; i <= 3; i++) {
            assertThrows(java.io.IOException.class, () -> command.run(blocked));
            assertEquals(previous, Files.readString(output));
            assertEquals("attempt-00000001.json", Files.readString(selected));
            assertTrue(Files.isRegularFile(selected.resolveSibling("attempt-0000000" + i + ".json")));
        }
        assertThrows(IllegalStateException.class, () -> command.run(args));
        stub.verify();

        try (var paths = Files.walk(root.resolve("extract/demo"))) {
            Path marker = paths.filter(p -> p.endsWith("selected")).findFirst().orElseThrow();
            JsonNode record = json.readTree(marker.resolveSibling(Files.readString(marker)).toFile());
            assertEquals(second, record.get("response").textValue());
            assertThrows(ModelProvider.InvalidResponseException.class,
                    () -> ClaudeProvider.parseResponse(record.get("response").textValue()));
            String model = record.get("provider").textValue() + "/" + record.get("model").textValue();
            var expected = CaseAssembler.assemble(source, catalog, null, model);
            assertEquals(expected, json.readTree(root.resolve("demo.json").toFile()));
        }
    }
}
