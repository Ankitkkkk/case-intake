package com.theragenx.intake.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.BooleanNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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
            if (source.unreadableText()) flags.add("unreadable_text");
            return result;
        }
        var observations = new LinkedHashSet<String>();
        var resolver = new EvidenceResolver(source.text().get());
        String caseDescription = "";
        try {
            Catalog.require(draft != null && draft.path("cases").isArray(), "Missing cases array");
            if (draft.path("cases").isEmpty()) observations.add("no_case_reported");
            var candidates = draft.get("cases");
            var seen = new HashSet<JsonNode>();
            boolean hasPatient = candidates.valueStream().anyMatch(candidate -> ELEMENTS.stream()
                    .allMatch(key -> BooleanNode.TRUE.equals(candidate.path("elements").path(key).path("present"))));
            for (int i = 0; i < candidates.size(); i++) {
                var candidate = candidates.get(i);
                // Compare the full draft. Catalog projection can hide differences between patients.
                if (!seen.add(candidate)) {
                    observations.add("duplicate_candidate_dropped");
                    continue;
                }
                caseDescription = "Case " + i + " (" + candidate.path("label").asText("unlabeled") + "): ";
                Catalog.require(candidate.path("fields").isArray() && candidate.path("elements").isObject()
                        && candidate.path("label").isTextual(), "Malformed candidate");
                if (hasPatient && ELEMENTS.stream().allMatch(key ->
                        BooleanNode.FALSE.equals(candidate.path("elements").path(key).path("present")))) continue;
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
            observations.add(caseDescription + e.getMessage());
        }
        if (!cases.isEmpty()) observations.remove("no_adverse_event");
        if (cases.size() > 1) observations.add("multiple_patients");
        observations.forEach(flags::add);
        return result;
    }

    private static Map<String, List<JsonNode>> indexFields(JsonNode fields) {
        var indexed = new LinkedHashMap<String, List<JsonNode>>();
        for (var field : fields) {
            var id = field.path("field_id");
            if (id.isTextual() && !id.textValue().isBlank())
                indexed.computeIfAbsent(id.textValue(), ignored -> new ArrayList<>()).add(field);
        }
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
            Catalog.require(recover(element.path("field_ids"), raw, resolver), "Unresolved case element: " + key);
            flags.add("recovered_" + key + "_evidence");
        }
        return true;
    }

    private static boolean recover(JsonNode ids, Map<String, List<JsonNode>> raw, EvidenceResolver resolver) {
        if (!ids.isArray()) return false;
        for (var id : ids) {
            if (!id.isTextual()) continue;
            var records = raw.getOrDefault(id.textValue(), List.of());
            if (records.size() != 1) continue;
            var record = records.getFirst();
            var evidence = record.path("evidence");
            if (!"extracted".equals(record.path("status").textValue()) || !evidence.isArray()) continue;
            for (var citation : evidence)
                if (resolve(citation, resolver).isPresent()) return true;
        }
        return false;
    }

    private static Optional<ObjectNode> resolve(JsonNode citation, EvidenceResolver resolver) {
        var quote = citation.path("quote");
        var context = citation.path("context");
        if (!quote.isTextual() || !context.isTextual()) return Optional.empty();
        return resolver.resolve(quote.textValue(), context.textValue());
    }

    private static ObjectNode project(JsonNode definition, List<JsonNode> records, EvidenceResolver resolver) {
        if (records.isEmpty()) return unknown("The recording does not cover this field");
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
            Catalog.require(!value.isArray() || value.isEmpty() || evidence.size() == value.size(),
                    "Expected one evidence entry per list item");
            var spans = new LinkedHashSet<ObjectNode>();
            for (var citation : evidence) {
                var span = resolve(citation, resolver);
                Catalog.require(!value.isArray() || span.isPresent(), "Unresolved list evidence");
                span.ifPresent(spans::add);
            }
            Catalog.require(!spans.isEmpty(), "No resolved evidence");
            result.put("status","extracted").set("value",value);
            result.put("confidence", basis.equals("derived") && confidence.equals("high") ? "medium" : confidence);
            result.putArray("provenance").addAll(spans);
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
