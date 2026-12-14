package com.theragenx.intake.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class GroundingTest {
    static final ObjectMapper JSON = new ObjectMapper();

    @Test void validatesActiveDefinitions() throws Exception {
        var root = (ObjectNode) JSON.readTree("""
                {"catalog_version":"1","fields":[
                 {"id":"s","type":"string","validation":{"pattern":"[A-Z]+"}},
                 {"id":"n","type":"number","validation":{"min":0}},{"id":"i","type":"integer"},
                 {"id":"d","type":"date"},{"id":"l","type":"string_list"},
                 {"id":"c","type":"coded","options":[{"code":"x"}]},
                 {"id":"m","type":"coded_multi","options":[{"code":"x"},{"code":"none"}]}]}
                """);
        root.put("catalog_version", "modified");
        var catalog = Catalog.parse(root);
        assertEquals("modified", catalog.json().path("catalog_version").asText());
        for (var field : root.path("fields")) {
            String type = field.path("type").asText();
            String valid = switch (type) {
                case "number", "integer" -> "1";
                case "date" -> "2024-02-29";
                case "coded", "coded_multi" -> field.path("options").get(0).path("code").asText();
                default -> "AB";
            };
            assertDoesNotThrow(() -> Catalog.convert(field, JSON.createArrayNode().add(valid)));
            assertThrows(IllegalArgumentException.class, () -> Catalog.convert(field, JSON.createArrayNode().add(1)));
            if (!type.equals("string_list"))
                assertThrows(IllegalArgumentException.class, () -> Catalog.convert(field, JSON.createArrayNode()));
            else assertTrue(Catalog.convert(field, JSON.createArrayNode()).isEmpty());
            if (type.equals("coded_multi"))
                assertThrows(IllegalArgumentException.class, () -> Catalog.convert(field, JSON.createArrayNode().add(valid).add("none")));
            if (type.equals("date") || type.equals("integer") || type.equals("coded") || field.has("validation"))
                assertThrows(IllegalArgumentException.class, () -> Catalog.convert(field, JSON.createArrayNode().add("2025-02-29")));
        }
    }

    @Test void rejectsMalformedCatalogAndValuesOutsideCheckerRange() throws Exception {
        var root = JSON.readTree("""
                {"catalog_version":"1","fields":[{"id":123,"type":"number"}]}
                """);
        assertThrows(IllegalArgumentException.class, () -> Catalog.parse(root));
        var number = JSON.readTree("{\"type\":\"number\"}");
        assertThrows(IllegalArgumentException.class, () -> Catalog.convert(number,JSON.createArrayNode().add("1e1000")));
        var patterned = JSON.readTree("{\"type\":\"string\",\"validation\":{\"pattern\":\"[A-Z]+\"}}");
        assertThrows(IllegalArgumentException.class, () -> Catalog.convert(patterned,JSON.createArrayNode().add("9ABC")));
    }

    @Test void resolvesOriginalCodePointBoundaries() {
        var resolver = new EvidenceResolver("🧪 rash first. RASH\r\n returned. rash again.");
        assertTrue(resolver.resolve("rash", "").isEmpty());
        assertTrue(resolver.resolve("ra", "rash first").isEmpty());
        var span = resolver.resolve("rash returned", "").orElseThrow();
        assertEquals("RASH\r\n returned", span.path("quote").asText());
        assertEquals(14, span.path("start").asInt());
        assertEquals(29, span.path("end").asInt());
        assertEquals(2, resolver.resolve("rash", "rash first").orElseThrow().path("start").asInt());
    }

    @Test void contextCanIdentifyAnotherPatientsDifferentlyFormattedQuote() {
        String text = "First patient denied rash. Second patient developed RASH.";
        var resolver = new EvidenceResolver(text);
        var span = resolver.resolve("rash", "Second patient developed rash.").orElseThrow();
        assertEquals(text.indexOf("RASH"), span.get("start").asInt());
        assertEquals("RASH", span.get("quote").asText());
        assertTrue(resolver.resolve("rash", "").isEmpty());
        assertTrue(resolver.resolve("rash", "rash").isEmpty());
        var repeated = new EvidenceResolver("One: developed rash. Two: developed RASH.");
        assertTrue(repeated.resolve("rash", "developed rash").isEmpty());

        var doses = new EvidenceResolver("First patient: 100 mg. Second patient: 100\r\nmg.");
        assertEquals("100\r\nmg", doses.resolve("100 mg", "Second patient: 100 mg.")
                .orElseThrow().get("quote").asText());
    }

    @Test void matchesWholeWordsAndNumbersOnly() {
        for (String source : java.util.List.of("digoxin 0.25 mg daily", "digoxin 0,25 mg daily")) {
            var resolver = new EvidenceResolver(source);
            assertTrue(resolver.resolve("25 mg", "").isEmpty());
            assertTrue(resolver.resolve("digoxin 0", "").isEmpty());
        }
        assertTrue(new EvidenceResolver("female").resolve("male", "").isEmpty());
        assertTrue(new EvidenceResolver("rashes").resolve("rash", "").isEmpty());
        var resolver = new EvidenceResolver("bisoprolol 2.5 mg and apixaban 5 mg");
        assertEquals(31, resolver.resolve("5 mg", "").orElseThrow().get("start").asInt());
    }

    @Test void leadingFractionSeparatorsBelongToTheNumber() {
        for (String fraction : java.util.List.of(".25 mg", ",25 mg")) {
            for (String prefix : java.util.List.of("", "digoxin ")) {
                var resolver = new EvidenceResolver(prefix + fraction);
                assertTrue(resolver.resolve("25 mg", "").isEmpty());
                assertEquals(fraction, resolver.resolve(fraction, "").orElseThrow().get("quote").asText());
            }
        }
    }

    @Test void handlesTrailingPeriodsAndTypographicPunctuation() {
        assertTrue(new EvidenceResolver("54.").resolve("54.", "").isEmpty());
        var resolver = new EvidenceResolver("🧪 “Patient’s” dose—5 mg");
        var span = resolver.resolve("\"Patient's\" dose-5 mg", "").orElseThrow();
        assertEquals("“Patient’s” dose—5 mg", span.get("quote").asText());
        assertEquals(2, span.get("start").asInt());
        assertEquals(23, span.get("end").asInt());
    }

    @Test void projectsCatalogWithRecoveredElement() throws Exception {
        var catalog = Catalog.parse(JSON.readTree("""
            {"catalog_version":"2","fields":[{"id":"new_field","type":"string"},{"id":"symptom","type":"string"}]}
            """));
        var draft = JSON.createObjectNode();
        var candidate = draft.putArray("cases").addObject();
        candidate.put("label","Patient");
        var elements = candidate.putObject("elements");
        for (String key : java.util.List.of("patient","reporter","drug","event")) {
            var element = elements.putObject(key).put("present",true).put("context","").put("quote",key);
            element.putArray("field_ids").add("removed");
        }
        var fields = candidate.putArray("fields");
        for (String id : java.util.List.of("removed","symptom")) {
            var field = fields.addObject().put("field_id",id).put("status","extracted")
                    .put("confidence","high").put("basis","derived").put("note","");
            field.putArray("values").add("rash");
            field.putArray("evidence").addObject().put("quote","rash").put("context","");
        }
        var result = CaseAssembler.assemble(new SourceDocument("x",Optional.of("patient reporter drug rash")),catalog,draft,"test/model");
        assertEquals("unknown",result.at("/cases/0/fields/new_field/status").asText());
        assertEquals("medium",result.at("/cases/0/fields/symptom/confidence").asText());
        assertTrue(result.at("/cases/0/fields/removed").isMissingNode());
        assertEquals("2",result.path("catalog_version").asText());
        assertTrue(result.path("flags").toString().contains("recovered_event_evidence"));
        ((ObjectNode) fields.get(0)).put("status","unknown");
        var unresolved = CaseAssembler.assemble(new SourceDocument("x",Optional.of("patient reporter drug rash")),
                catalog,draft,"test/model");
        assertTrue(unresolved.path("cases").isEmpty());
        assertTrue(unresolved.path("flags").toString().contains("processing_failure"));
    }
}
