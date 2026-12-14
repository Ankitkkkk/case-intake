package com.theragenx.intake.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.theragenx.intake.core.Catalog;
import com.theragenx.intake.core.SourceDocument;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.springframework.boot.DefaultApplicationArguments;
import java.util.List;

import static com.theragenx.intake.cli.ExtractionRequest.JSON;
import static org.junit.jupiter.api.Assertions.*;

class DuplicateIndexTest {
    @TempDir Path out;

    private JsonNode replay(JsonNode definition) throws IOException {
        ReplayCommand.run(SourceDocument.inputs(Path.of("../documents")), Catalog.parse(definition),
                Path.of("../fixtures"), out);
        return JSON.readTree(out.resolve("duplicates.json").toFile()).get("groups");
    }

    @Test void replayLinksTheTwoIndependentReportsAndRechecksChangedCatalogs() throws Exception {
        var catalog = JSON.readTree(Path.of("../catalog/field_catalog.json").toFile());
        var groups = replay(catalog);
        assertEquals(1, groups.size());
        assertEquals(List.of("S01","S02"), groups.at("/0/document_ids").valueStream().map(JsonNode::asText).toList());
        assertTrue(groups.at("/0/reason").asText().contains("digoxin"));
        assertFalse(groups.toString().contains("D01"));
        assertFalse(groups.toString().contains("S04"));
        var fields = (ArrayNode) catalog.get("fields");
        fields.insertObject(0).put("id","new").put("section","patient").put("type","string");
        assertEquals(groups, replay(catalog));
        var reduced = catalog.deepCopy();
        ((ArrayNode) reduced.get("fields")).removeIf(f -> "event_terms".equals(f.path("id").asText()));
        assertTrue(replay(reduced).isEmpty());
        for (var field : fields) {
            if ("patient_age_years".equals(field.get("id").asText())) {
                ((ObjectNode)field.get("validation")).put("max",80);
            }
        }
        assertTrue(replay(catalog).isEmpty());
    }

    @Test void anUnrelatedPatientOrMissingTimingEvidenceCannotMatch() throws Exception {
        var catalog = Catalog.parse(JSON.readTree(Path.of("../catalog/field_catalog.json").toFile()));
        replay(catalog.json());
        var one = (ObjectNode) JSON.readTree(out.resolve("S01.json").toFile());
        var two = (ObjectNode) JSON.readTree(out.resolve("S02.json").toFile());
        one.put("document_id", "A");
        two.put("document_id", "B");
        assertEquals(1, DuplicateIndex.build(catalog, List.of(one, two)).path("groups").size());
        for (String key : List.of("patient_initials","patient_age_years","suspect_drug_name","event_terms","event_onset_date")) {
            var copy = two.deepCopy();
            ((ObjectNode)copy.at("/cases/0/fields/" + key)).remove("provenance");
            assertTrue(DuplicateIndex.build(catalog, List.of(one, copy)).path("groups").isEmpty(), key);
        }
        ((ObjectNode)two.at("/cases/0/fields/patient_initials")).put("value","AB");
        assertTrue(DuplicateIndex.build(catalog, List.of(one, two)).path("groups").isEmpty());
    }

    @Test void batchIndexesEvenAPublishedPartialCaseWhenItsMatchingEvidenceIsIntact() throws Exception {
        var docs = Files.createDirectory(out.resolve("inputs"));
        for (String id : List.of("S01", "S02")) {
            Files.copy(Path.of("../documents/stretch", id + ".txt"), docs.resolve(id + ".txt"));
        }
        var command = new TrialCommand(model -> new ModelProvider() {
            public JsonNode extract(SourceDocument source, Catalog catalog) throws IOException {
                var record = RecordingStore.selected(Path.of("../fixtures"), source);
                return ClaudeProvider.parseResponse(record.path("response").asText());
            }

            public RecordedDraft stage(SourceDocument source, Catalog catalog) throws IOException {
                var draft = extract(source, catalog);
                if ("S01".equals(source.id())) {
                    var fields = (ArrayNode) draft.at("/cases/0/fields");
                    fields.removeIf(f -> "country".equals(f.path("field_id").asText()));
                    return new RecordedDraft(draft, null, new InvalidResponseException("Incomplete coverage"));
                }
                return new RecordedDraft(draft, null, null);
            }
        });
        var failure = assertThrows(IllegalStateException.class, () -> command.run(new DefaultApplicationArguments(
                "--live", "--batch", "--documents=" + docs, "--out=" + out, "--catalog=../catalog/field_catalog.json")));
        assertTrue(failure.getMessage().contains("S01"));
        assertEquals(1, JSON.readTree(out.resolve("duplicates.json").toFile()).get("groups").size());
    }
}
