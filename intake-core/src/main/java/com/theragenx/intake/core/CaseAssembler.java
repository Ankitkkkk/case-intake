package com.theragenx.intake.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class CaseAssembler {
    private static final List<String> ELEMENTS = List.of("patient", "reporter", "drug", "event");

    private CaseAssembler() {}

    public static JsonNode assemble(SourceDocument source, Catalog catalog, JsonNode draft, String model) {
        var definitions = catalog.json();
        var result = Catalog.JSON.objectNode().put("document_id", source.id())
                .put("catalog_version", definitions.get("catalog_version").textValue());
        if (model != null) result.put("model", model);
        var flags = result.putArray("flags");
        var cases = result.putArray("cases");
        if (source.text().isEmpty()) {
            flags.add("unsupported_format");
            return result;
        }
        var observations = new LinkedHashSet<String>();
        var resolver = new EvidenceResolver(source.text().get());
        try {
            Catalog.require(draft != null && draft.path("cases").isArray(), "Missing cases array");
            if (draft.path("cases").isEmpty()) observations.add("no_adverse_event");
            for (var candidate : draft.get("cases")) {
                Catalog.require(candidate.path("fields").isArray() && candidate.path("elements").isObject()
                        && candidate.path("label").isTextual(), "Malformed candidate");
                var raw = indexFields(candidate.get("fields"));
                if (!eligible(candidate.get("elements"), raw, resolver, observations)) continue;
                var output = cases.addObject().put("case_index", cases.size() - 1)
                        .put("label", candidate.get("label").asText());
                var fields = output.putObject("fields");
                for (var field : definitions.get("fields")) {
                    String id = field.get("id").asText();
                    fields.set(id, project(field, raw.getOrDefault(id, List.of()), resolver));
                }
                pairFields(definitions.get("fields"), fields);
            }
        } catch (IllegalArgumentException e) {
            cases.removeAll();
            observations.clear();
            observations.add("unsupported_format");
            observations.add("processing_failure");
            observations.add(e.getMessage());
        }
        if (!cases.isEmpty()) observations.remove("no_adverse_event");
        if (cases.size() > 1) observations.add("multiple_patients");
        observations.forEach(flags::add);
        return result;
    }

    private static Map<String, List<JsonNode>> indexFields(JsonNode fields) {
        var indexed = new LinkedHashMap<String, List<JsonNode>>();
        for (var field : fields)
            indexed.computeIfAbsent(field.path("field_id").asText(), ignored -> new ArrayList<>()).add(field);
        return indexed;
    }

    private static boolean eligible(JsonNode elements, Map<String,List<JsonNode>> raw,
                                    EvidenceResolver resolver, Set<String> flags) {
        boolean complete = true;
        for (String key : ELEMENTS) {
            var element = elements.path(key);
            Catalog.require(element.path("present").isBoolean(), "Malformed case element: " + key);
            if (!element.get("present").booleanValue()) {
                flags.add("missing_" + key);
                if (key.equals("event")) flags.add("no_adverse_event");
                complete = false;
            }
        }
        if (!complete) return false;
        for (String key : ELEMENTS) {
            var element = elements.get(key);
            if (resolve(element, resolver).isPresent()) continue;
            boolean recovered = false;
            for (var id : element.path("field_ids")) {
                var records = raw.getOrDefault(id.asText(), List.of());
                if (records.size() != 1 || !"extracted".equals(records.getFirst().path("status").asText())) continue;
                for (var citation : records.getFirst().path("evidence"))
                    if (resolve(citation, resolver).isPresent()) recovered = true;
            }
            Catalog.require(recovered, "Unresolved case element: " + key);
            flags.add("recovered_" + key + "_evidence");
        }
        return true;
    }

    private static java.util.Optional<ObjectNode> resolve(JsonNode citation, EvidenceResolver resolver) {
        return resolver.resolve(citation.path("quote").asText(""), citation.path("context").asText(""));
    }

    private static ObjectNode project(JsonNode definition, List<JsonNode> records, EvidenceResolver resolver) {
        if (records.isEmpty()) return unknown("Missing draft field");
        if (records.size() != 1) return unknown("Duplicate draft field");
        var record = records.getFirst();
        String note = record.path("note").asText("");
        var result = Catalog.JSON.objectNode();
        switch (record.path("status").asText()) {
            case "unknown" -> { return unknown(note.isBlank() ? "Value unknown in draft" : note); }
            case "conflict" -> {
                return note.isBlank() ? unknown("Missing conflict candidates")
                        : result.put("status","conflict").put("note",note);
            }
            case "extracted" -> { }
            default -> { return unknown("Invalid field status"); }
        }
        try {
            var value = Catalog.convert(definition, record.path("values"));
            String confidence = record.path("confidence").asText();
            String basis = record.path("basis").asText();
            Catalog.require(Set.of("low","medium","high").contains(confidence), "Invalid confidence");
            Catalog.require(Set.of("stated","derived").contains(basis), "Invalid extraction basis");
            var evidence = record.path("evidence");
            Catalog.require(evidence.isArray(), "Expected evidence array");
            ArrayNode spans = Catalog.JSON.arrayNode();
            for (var citation : evidence) {
                var span = resolve(citation, resolver);
                Catalog.require(!value.isArray() || span.isPresent(), "Unresolved list evidence");
                span.ifPresent(spans::add);
            }
            Catalog.require(!spans.isEmpty(), "No resolved evidence");
            result.put("status","extracted").set("value",value);
            result.put("confidence", basis.equals("derived") && confidence.equals("high") ? "medium" : confidence);
            result.set("provenance", spans);
            if (!note.isBlank()) result.put("note",note);
            return result;
        } catch (IllegalArgumentException e) {
            return unknown(e.getMessage());
        }
    }

    private static ObjectNode unknown(String note) {
        return Catalog.JSON.objectNode().put("status","unknown").put("note",note);
    }

    private static void pairFields(JsonNode definitions, ObjectNode fields) {
        var types = new LinkedHashMap<String,String>();
        for (var definition : definitions)
            types.put(definition.get("id").asText(), definition.get("type").asText());
        for (var entry : types.entrySet()) {
            String id = entry.getKey();
            if (!id.endsWith("_value") || !Set.of("integer","number").contains(entry.getValue())) continue;
            String unit = id.substring(0,id.length() - "_value".length()) + "_unit";
            if (!"coded".equals(types.get(unit))) continue;
            boolean hasValue = fields.get(id).path("status").asText().equals("extracted");
            boolean hasUnit = fields.get(unit).path("status").asText().equals("extracted");
            if (hasValue != hasUnit)
                fields.set(hasValue ? id : unit, unknown("Paired value and unit both require supporting evidence"));
        }
    }
}
