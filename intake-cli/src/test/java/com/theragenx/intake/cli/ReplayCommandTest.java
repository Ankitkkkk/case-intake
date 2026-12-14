package com.theragenx.intake.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.theragenx.intake.core.SourceDocument;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.DefaultApplicationArguments;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static com.theragenx.intake.cli.ExtractionRequest.JSON;
import static org.junit.jupiter.api.Assertions.*;

class ReplayCommandTest {
    @TempDir Path root;
    private final Path trial = Path.of("src/test/resources/trial");
    private final TrialCommand command = new TrialCommand(model -> { throw new AssertionError("Live provider requested"); });
    private Path inputs, fixtures, out, catalog, attempt;
    private static final String PREVIOUS = """
            {"document_id":"previous","catalog_version":"old","cases":[]}
            """;

    @BeforeEach void setUp() throws IOException {
        inputs = Files.createDirectory(root.resolve("inputs"));
        fixtures = root.resolve("fixtures");
        out = Files.createDirectory(root.resolve("out"));
        Files.writeString(out.resolve("previous.json"), PREVIOUS);
        catalog = Files.copy(Path.of("../catalog/field_catalog.json"), root.resolve("catalog.json"));
        Files.createFile(inputs.resolve("S03.pdf"));
        Files.copy(trial.resolve("demo.txt"), inputs.resolve("demo.txt"));
        var source = SourceDocument.discover(inputs).getLast();
        var store = new RecordingStore(fixtures, "dummy-key");
        String response = ClaudeProviderTest.response("end_turn", Files.readString(trial.resolve("draft.json")));
        attempt = store.append(source, "recorded-model", "{}", 200, response);
        RecordingStore.select(attempt);
        store.append(source, "ignored-model", "{}", 200, ClaudeProviderTest.response("end_turn", "{\"cases\":[]}"));
    }

    private JsonNode replay() throws IOException {
        command.run(new DefaultApplicationArguments("--replay", "--documents=" + inputs, "--fixtures=" + fixtures,
                "--out=" + out, "--catalog=" + catalog));
        return JSON.readTree(out.resolve("demo.json").toFile());
    }

    @Test void replaysTheSelectedAttemptAndAlsoWritesAPdfWithNoRecording() throws Exception {
        var original = replay();
        assertEquals("anthropic/recorded-model", original.path("model").asText());
        assertEquals(42, original.at("/cases/0/fields/patient_age_years/value").intValue());
        assertEquals("pharmacist", original.at("/cases/0/fields/reporter_type/value").asText());
        assertFalse(Files.exists(out.resolve("previous.json")));
        var scan = JSON.readTree(out.resolve("S03.json").toFile());
        assertEquals("unsupported_format", scan.at("/flags/0").textValue());
        assertTrue(scan.path("cases").isEmpty());
        assertEquals(original, replay());
        assertEquals(attempt.getFileName().toString(), Files.readString(attempt.resolveSibling("selected")));
    }

    @Test void olderRecordingsDoNotDependOnTheCurrentPromptOrNewChecksum() throws IOException {
        var record = (ObjectNode) JSON.readTree(attempt.toFile());
        record.remove("response_digest");
        record.put("request", "{\"system\":\"Previous prompt\"}");
        Files.writeString(attempt, record.toString());
        assertEquals(42, replay().at("/cases/0/fields/patient_age_years/value").intValue());
        Files.writeString(attempt, record.put("response", "damaged").toString());
        assertThrows(IOException.class, this::replay);
        assertTrue(Files.exists(out.resolve("demo.json")));
    }

    @Test void aReplacementCatalogRevalidatesFromTheSameRecording() throws Exception {
        Files.writeString(catalog, """
                {"catalog_version":"changed","fields":[
                  {"id":"new_field","type":"string"},
                  {"id":"reporter_type","type":"coded","options":[{"code":"other"}]},
                  {"id":"patient_age_years","type":"integer","validation":{"max":41}},
                  {"id":"event_terms","type":"string_list"}]}
                """);
        var result = replay();
        assertEquals("changed", result.get("catalog_version").asText());
        var fields = result.at("/cases/0/fields");
        assertEquals(4, fields.size());
        assertFalse(fields.has("suspect_drug_name"));
        assertEquals("The recording does not cover this field", fields.at("/new_field/note").asText());
        assertEquals("rash", fields.at("/event_terms/value/0").textValue());
        for (String id : java.util.List.of("new_field", "reporter_type", "patient_age_years")) {
            assertEquals("unknown", fields.path(id).path("status").textValue());
            assertFalse(fields.path(id).has("value"));
            assertFalse(fields.path(id).path("note").asText().isBlank());
        }
    }

    private void expectIntactOutput() throws IOException {
        var error = assertThrows(IOException.class, this::replay);
        assertTrue(error.getMessage().contains("demo"), error::getMessage);
        assertEquals(PREVIOUS, Files.readString(out.resolve("previous.json")));
        assertFalse(Files.exists(out.resolve("S03.json")));
        try (var paths = Files.list(root)) {
            assertFalse(paths.anyMatch(p -> p.getFileName().toString().startsWith(".replay-")));
        }
    }

    @Test void preservesFinderMetadataWhileReplacingGeneratedFiles() throws IOException {
        var metadata = Files.writeString(out.resolve(".DS_Store"), "Finder metadata");
        replay();
        assertEquals("Finder metadata", Files.readString(metadata));
        assertFalse(Files.exists(out.resolve("previous.json")));
    }

    @Test void regeneratesTruncatedReportsAndIndexOnlyAtCurrentTargetPaths() throws IOException {
        Files.writeString(out.resolve("demo.json"), "{");
        Files.writeString(out.resolve("S03.json"), "");
        Files.writeString(out.resolve("duplicates.json"), "{\"groups\":[");
        assertEquals(1, replay().path("cases").size());
        assertTrue(JSON.readTree(out.resolve("duplicates.json").toFile()).path("groups").isArray());
        assertTrue(JSON.readTree(out.resolve("S03.json").toFile()).path("cases").isEmpty());
    }

    @Test void restoresGeneratedFilesCutJustAfterACommaOrInsideAPropertyName() throws IOException {
        replay();
        var report = out.resolve("demo.json");
        var index = out.resolve("duplicates.json");
        var original = Files.readString(report);
        var groups = Files.readString(index);
        Files.writeString(report, original.substring(0, original.indexOf(",\n") + 2));
        Files.writeString(index, groups.substring(0, groups.indexOf("groups") + 3));
        replay();
        assertEquals(original, Files.readString(report));
        assertEquals(groups, Files.readString(index));
    }

    @Test void refusalNamesDamagedForeignFilesAndProtectsValidNonOutputsEvenAtTargetPaths() throws IOException {
        Path other = Files.writeString(out.resolve("other.json"), "{");
        var error = assertThrows(IOException.class, this::replay);
        assertTrue(error.getMessage().contains("other.json"), error::getMessage);
        assertEquals("{", Files.readString(other));
        Files.delete(other);
        Path collision = Files.copy(catalog, out.resolve("demo.json"));
        assertThrows(IOException.class, this::replay);
        assertEquals(-1, Files.mismatch(catalog, collision));
    }

    @Test void replayNeverDeletesUnrelatedJsonAlongsideOldOutputs() throws IOException {
        var foreign = Files.copy(catalog, out.resolve("field_catalog.json"));
        assertThrows(IOException.class, this::replay);
        assertEquals(-1, Files.mismatch(catalog, foreign));
        assertEquals(PREVIOUS, Files.readString(out.resolve("previous.json")));
        assertFalse(Files.exists(out.resolve("demo.json")));
    }

    @Test void missingAttemptAbortsTheWholeReplacement() throws IOException {
        Files.delete(attempt);
        expectIntactOutput();
    }

    @Test void unreadableTextReplaysWithoutARecordingAndOtherReportsStillRun() throws IOException {
        Files.write(inputs.resolve("broken.txt"), new byte[]{(byte) 0xff});
        Files.writeString(out.resolve("broken.json"), PREVIOUS.replace("previous", "broken"));
        assertEquals(1, replay().path("cases").size());
        var result = JSON.readTree(out.resolve("broken.json").toFile());
        assertTrue(result.path("cases").isEmpty());
        assertEquals("unsupported_format", result.at("/flags/0").textValue());
        assertEquals("unreadable_text", result.at("/flags/1").textValue());
    }

    @Test void changedSourceCannotReuseTheRecording() throws IOException {
        Files.writeString(inputs.resolve("demo.txt"), "changed text");
        expectIntactOutput();
    }

    @Test void rejectsAnInvalidSelectionOrMismatchedMetadata() throws IOException {
        var marker = attempt.resolveSibling("selected");
        Files.writeString(marker, "../" + attempt.getFileName());
        expectIntactOutput();
        RecordingStore.select(attempt);
        var record = (ObjectNode) JSON.readTree(attempt.toFile());
        for (String key : java.util.List.of("operation", "attempt", "source_digest", "source_id", "provider", "status", "response")) {
            Files.writeString(attempt, record.deepCopy().put(key, "invalid").toString());
            expectIntactOutput();
        }
    }

    @Test void aSelectedTruncationReproducesThePublishedProcessingFailure() throws IOException {
        var source = SourceDocument.discover(inputs).getLast();
        var store = new RecordingStore(fixtures, "dummy-key");
        RecordingStore.select(store.append(source, "recorded-model", "{}", 200, ClaudeProviderTest.response("max_tokens", "{")));
        var result = replay();
        assertTrue(result.get("cases").isEmpty());
        assertTrue(result.get("flags").toString().contains("processing_failure"));
    }

    @Test void changingTheProtocolModelOrRequestSourceDoesNotReplaceGoodResults() throws IOException {
        var source = SourceDocument.discover(inputs).getLast();
        var record = (ObjectNode) JSON.readTree(attempt.toFile());
        var request = ExtractionRequest.body("recorded-model", 300, "medium", source,
                com.theragenx.intake.core.Catalog.parse(JSON.readTree(catalog.toFile())));
        record.put("request", request.toString());
        Files.writeString(attempt, record.deepCopy().put("provider", "openai").toString());
        expectIntactOutput();
        Files.writeString(attempt, record.deepCopy().put("model", "different").toString());
        expectIntactOutput();
        ((ObjectNode)request.at("/messages/0")).put("content", "A different report");
        Files.writeString(attempt, record.put("request", request.toString()).toString());
        expectIntactOutput();
    }

    @Test void replayRejectsLiveOrTrialOptions() {
        for (String other : java.util.List.of("--live", "--draft=file", "--batch", "--id=demo", "--model=other")) {
            assertThrows(IllegalArgumentException.class, () -> command.run(new DefaultApplicationArguments("--replay", other)));
        }
    }
}
