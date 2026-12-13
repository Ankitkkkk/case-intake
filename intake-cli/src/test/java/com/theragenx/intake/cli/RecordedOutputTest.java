package com.theragenx.intake.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
        String first = ClaudeProviderTest.response("end_turn", Files.readString(input.resolve("draft.json")));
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
