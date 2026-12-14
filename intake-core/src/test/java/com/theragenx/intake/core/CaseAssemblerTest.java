package com.theragenx.intake.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CaseAssemblerTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final SourceDocument source = new SourceDocument("sample", Optional.of("patient reporter drug event rash and itching 500 mg"));
    private final ObjectNode draft = JSON.createObjectNode();
    private final ObjectNode candidate = draft.putArray("cases").addObject().put("label","Patient");
    private final ArrayNode fields = candidate.putArray("fields");
    private Catalog catalog;

    @BeforeEach void setUp() throws Exception {
        catalog = Catalog.parse(JSON.readTree(Path.of("../catalog/field_catalog.json").toFile()));
        var elements = candidate.putObject("elements");
        for (var key : List.of("patient","reporter","drug","event")) {
            elements.putObject(key).put("present",true).put("quote",key).put("context","").putArray("field_ids");
        }
    }

    private ObjectNode addExtracted(String id, List<String> values, String... quotes) {
        var field = fields.addObject().put("field_id",id).put("status","extracted").put("note","")
                .put("confidence","high").put("basis","stated");
        var array = field.putArray("values");
        values.forEach(array::add);
        var evidence = field.putArray("evidence");
        for (String quote : quotes) evidence.addObject().put("quote",quote).put("context","");
        return field;
    }

    private JsonNode project() {
        return CaseAssembler.assemble(source,catalog,draft,"test/model");
    }

    @Test void dropsOnlyExactRepeatedCandidatesBeforeCountingPatients() {
        addExtracted("event_terms", List.of("rash"), "rash");
        var candidates = (ArrayNode) draft.get("cases");
        candidates.add(candidate.deepCopy());
        var single = project();
        assertEquals(1, single.path("cases").size());
        assertEquals(List.of("duplicate_candidate_dropped"),
                single.path("flags").valueStream().map(JsonNode::asText).toList());

        var differentElement = candidate.deepCopy();
        ((ObjectNode) differentElement.at("/elements/event")).put("quote", "rash");
        candidates.add(differentElement);
        var differentField = candidate.deepCopy();
        ((ArrayNode) differentField.at("/fields/0/values")).set(0, JSON.getNodeFactory().textNode("itching"));
        ((ObjectNode) differentField.at("/fields/0/evidence/0")).put("quote", "itching");
        candidates.add(differentField);
        var distinct = project();
        assertEquals(3, distinct.path("cases").size());
        assertEquals(2, distinct.at("/cases/2/case_index").intValue());
        assertTrue(distinct.path("flags").toString().contains("multiple_patients"));
    }

    @Test void onlyCompletelyEmptyCandidatesAreIgnoredBesideARealPatient() {
        var other = candidate.deepCopy();
        other.get("elements").forEach(e -> ((ObjectNode)e).put("present", false));
        ((ArrayNode) draft.get("cases")).add(other);
        assertTrue(project().get("flags").isEmpty());
        ((ObjectNode)other.at("/elements/patient")).put("present", true);
        assertTrue(project().get("flags").toString().contains("missing_reporter"));
        ((ArrayNode)draft.get("cases")).remove(0);
        ((ObjectNode)other.at("/elements/patient")).put("present", false);
        assertTrue(project().get("flags").toString().contains("missing_patient"));
    }

    @Test void preservesOnlyResolvedScalarEvidenceAndRequiresAllListEvidence() {
        addExtracted("suspect_drug_name",List.of("drug"),"drug","missing");
        addExtracted("event_terms",List.of("rash"),"rash","missing");
        addExtracted("seriousness_criteria",List.of("none"),"event","missing");
        var empty = addExtracted("concomitant_drugs",List.of());
        var results = project().at("/cases/0/fields");
        var scalar = results.path("suspect_drug_name");
        assertEquals("extracted",scalar.path("status").asText());
        assertEquals(1,scalar.path("provenance").size());
        for (var id : List.of("event_terms","seriousness_criteria","concomitant_drugs")) {
            assertEquals("unknown",results.path(id).path("status").asText());
            assertFalse(results.path(id).has("value"));
            assertTrue(results.path(id).hasNonNull("note"));
        }
        ((ArrayNode) empty.get("evidence")).addObject().put("quote","reporter").put("context","");
        assertTrue(project().at("/cases/0/fields/concomitant_drugs/value").isArray());
    }

    @Test void malformedCitationsCannotGroundFieldsOrEligibility() {
        var field = addExtracted("suspect_drug_name", List.of("drug"), "500");
        var citation = (ObjectNode) field.at("/evidence/0");
        citation.put("quote", 500);
        assertEquals("unknown", project().at("/cases/0/fields/suspect_drug_name/status").asText());
        citation.put("quote", "drug").put("context", 500);
        assertEquals("unknown", project().at("/cases/0/fields/suspect_drug_name/status").asText());
        citation.remove("context");
        assertEquals("unknown", project().at("/cases/0/fields/suspect_drug_name/status").asText());
        var event = (ObjectNode) candidate.at("/elements/event");
        event.put("quote", 500);
        assertTrue(project().path("cases").isEmpty());
        event.put("quote", "event").putNull("context");
        assertTrue(project().path("cases").isEmpty());
    }

    @Test void recoveryRequiresTextualIdsAndAnArrayOfGroundedCitations() {
        var event = (ObjectNode) candidate.at("/elements/event");
        event.put("quote", "unavailable").putArray("field_ids").add(123);
        var field = addExtracted("123", List.of("rash"), "rash");
        assertTrue(project().path("cases").isEmpty());
        event.putArray("field_ids").add("123");
        field.put("field_id", 123);
        assertTrue(project().path("cases").isEmpty());
        field.put("field_id", "123");
        var citation = field.at("/evidence/0").deepCopy();
        field.putObject("evidence").set("item", citation);
        assertTrue(project().path("cases").isEmpty());
        var evidence = field.putArray("evidence");
        var rawCitation = evidence.addObject().put("quote", 500).put("context", "");
        assertTrue(project().path("cases").isEmpty());
        rawCitation.put("quote", "rash").put("context", false);
        assertTrue(project().path("cases").isEmpty());
        rawCitation.put("context", "");
        event.putObject("field_ids").put("item", "123");
        assertTrue(project().path("cases").isEmpty());
        event.putArray("field_ids").add("123");
        assertEquals(1, project().path("cases").size());
    }

    @Test void requiresAnEvidenceEntryForEveryListItemAndDeduplicatesSharedSpans() {
        var list = addExtracted("event_terms", List.of("rash", "itching"), "rash and itching");
        assertEquals("unknown", project().at("/cases/0/fields/event_terms/status").asText());
        ((ArrayNode) list.get("evidence")).add(list.at("/evidence/0").deepCopy());
        var result = project().at("/cases/0/fields/event_terms");
        assertEquals("extracted", result.path("status").asText());
        assertEquals(1, result.path("provenance").size());
        ((ArrayNode) list.get("evidence")).addObject().put("quote","event").put("context","");
        assertEquals("unknown", project().at("/cases/0/fields/event_terms/status").asText());
    }

    @Test void rejectsPartialPairsAndInvalidOrDuplicateFields() {
        addExtracted("suspect_drug_dose_value",List.of("500"),"500 mg");
        var age = addExtracted("patient_age_years",List.of("121"),"patient");
        fields.add(age.deepCopy());
        addExtracted("patient_initials",List.of("m!"),"patient");
        var results = project().at("/cases/0/fields");
        assertTrue(results.path("patient_age_years").path("note").asText().contains("Duplicate"));
        assertEquals("unknown",results.path("suspect_drug_dose_value").path("status").asText());
        assertEquals("unknown",results.path("patient_initials").path("status").asText());
        fields.remove(1);
        addExtracted("suspect_drug_dose_unit",List.of("mg"),"500 mg");
        results = project().at("/cases/0/fields");
        assertEquals("unknown",results.path("patient_age_years").path("status").asText());
        assertEquals(500,results.path("suspect_drug_dose_value").path("value").intValue());
        assertEquals("mg",results.path("suspect_drug_dose_unit").path("value").asText());
    }

    @Test void separatesPatientsAndPreservesConflictCandidates() {
        var conflict = addExtracted("patient_age_years", List.of());
        conflict.put("status","conflict").put("basis","none").put("confidence","none").put("note","42 or 43");
        ((ArrayNode) draft.get("cases")).add(candidate.deepCopy().put("label","Second"));
        var result = project();
        assertTrue(result.path("flags").toString().contains("multiple_patients"));
        assertEquals(1,result.at("/cases/1/case_index").intValue());
        assertEquals("Second",result.at("/cases/1/label").asText());
        var field = result.at("/cases/1/fields/patient_age_years");
        assertEquals("conflict",field.path("status").asText());
        assertEquals("42 or 43",field.path("note").asText());
        assertFalse(field.has("value"));
    }

    @Test void distinguishesNoEventFromMissingElementsAndProcessingFailure() {
        var event = (ObjectNode) candidate.at("/elements/event");
        event.put("present",false);
        var output = project();
        assertTrue(output.path("cases").isEmpty());
        assertTrue(output.path("flags").toString().contains("no_adverse_event"));
        event.put("present",true).put("quote","missing");
        output = project();
        assertTrue(output.path("cases").isEmpty());
        assertTrue(output.path("flags").toString().contains("unsupported_format"));
        assertFalse(output.path("flags").toString().contains("no_adverse_event"));
        var pdf = CaseAssembler.assemble(new SourceDocument("pdf",Optional.empty()),catalog,null,null);
        assertEquals("unsupported_format",pdf.at("/flags/0").asText());
        assertEquals(1,pdf.path("flags").size());
        assertTrue(pdf.path("cases").isEmpty());
        assertTrue(CaseAssembler.assemble(source,catalog,null,null).path("flags").toString().contains("processing_failure"));
    }

    @Test void emptyDraftHasNeutralFlagAndFailedPatientIsIdentified() {
        var cases = (ArrayNode) draft.get("cases");
        var second = candidate.deepCopy().put("label", "Infant");
        ((ObjectNode) second.at("/elements/event")).put("quote", "missing");
        cases.add(second);
        var failed = project();
        assertTrue(failed.path("cases").isEmpty());
        assertTrue(failed.path("flags").toString().contains("Case 1 (Infant)"));
        cases.removeAll();
        assertEquals("no_case_reported", project().at("/flags/0").asText());
        assertFalse(project().path("flags").toString().contains("no_adverse_event"));
    }

    @Test void projectsTheSuppliedExample() throws Exception {
        var example = JSON.readTree(Path.of("../schema/EXAMPLE-output-D01.json").toFile());
        var text = Files.readString(Path.of("../documents/D01.txt"));
        var exampleFields = example.at("/cases/0/fields");
        for (var entry : exampleFields.properties()) {
            var field = entry.getValue();
            if (!field.path("status").asText().equals("extracted")) continue;
            var value = field.get("value");
            var values = value.isArray() ? value.valueStream().map(JsonNode::asText).toList() : List.of(value.asText());
            String[] quotes = field.get("provenance").valueStream().map(p -> p.get("quote").asText()).toArray(String[]::new);
            var raw = addExtracted(entry.getKey(),values,quotes).put("confidence",field.get("confidence").asText());
            for (int i = 0; i < quotes.length; i++) {
                var original = field.get("provenance").get(i);
                int start = text.offsetByCodePoints(0, original.get("start").asInt());
                int end = text.offsetByCodePoints(0, original.get("end").asInt());
                ((ObjectNode) raw.get("evidence").get(i)).put("context",
                        text.substring(Math.max(0,start - 20),Math.min(text.length(),end + 20)));
            }
            if (value.isArray() && quotes.length == 1) {
                var evidence = (ArrayNode) raw.get("evidence");
                while (evidence.size() < value.size()) evidence.add(evidence.get(0).deepCopy());
            }
        }
        var elements = candidate.get("elements");
        for (var entry : java.util.Map.of("patient","patient_initials","reporter","reporter_type",
                "drug","suspect_drug_name","event","event_terms").entrySet()) {
            var raw = fields.valueStream().filter(f -> f.path("field_id").asText().equals(entry.getValue()))
                    .findFirst().orElseThrow();
            var element = (ObjectNode) elements.get(entry.getKey());
            element.put("quote",raw.at("/evidence/0/quote").asText()).put("context",raw.at("/evidence/0/context").asText());
        }
        var projected = CaseAssembler.assemble(new SourceDocument("D01",Optional.of(text)),catalog,draft,"test/model");
        for (var entry : exampleFields.properties()) {
            var field = projected.at("/cases/0/fields").path(entry.getKey());
            var expected = entry.getValue();
            assertEquals(expected.get("status"),field.get("status"),entry.getKey());
            if (!expected.has("value")) continue;
            assertEquals(expected.get("value").toString(),field.get("value").toString(),entry.getKey());
            assertEquals(expected.get("provenance"),field.get("provenance"),entry.getKey());
        }
    }
}
