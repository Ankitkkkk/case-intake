package com.theragenx.intake.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.theragenx.intake.core.Catalog;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;

/** Conservative pairwise links. Only the revalidated, cited values enter the comparison. */
final class DuplicateIndex {
    private DuplicateIndex() {}

    // The supplied sections have one extracted field of each of these types.
    // Abstain if a replacement catalog makes a role ambiguous.
    private enum Role {
        IDENTITY("patient", "string"), AGE("patient", "integer"), SEX("patient", "coded"),
        MEDICINE("drug", "string"), START("drug", "date"),
        REACTIONS("event", "string_list"), ONSET("event", "date");

        final String section;
        final String type;
        Role(String section, String type) { this.section = section; this.type = type; }
    }

    private record Candidate(String document, int index, Map<Role, JsonNode> values) {}

    static JsonNode build(Catalog catalog, List<JsonNode> documents) {
        var candidates = new ArrayList<Candidate>();
        var definitions = catalog.json().get("fields");
        for (var document : documents) {
            for (var patient : document.get("cases")) {
                var values = new EnumMap<Role, JsonNode>(Role.class);
                for (var definition : definitions) {
                    var field = patient.path("fields").path(definition.get("id").asText());
                    if (!"extracted".equals(field.path("status").textValue()) || field.path("provenance").isEmpty()) continue;
                    for (Role role : Role.values()) {
                        if (role.section.equals(definition.path("section").textValue())
                                && role.type.equals(definition.path("type").textValue())) {
                            values.put(role, values.containsKey(role) ? null : field.get("value"));
                        }
                    }
                }
                if (values.size() == Role.values().length && !values.containsValue(null)) {
                    candidates.add(new Candidate(document.get("document_id").asText(), patient.get("case_index").asInt(), values));
                }
            }
        }
        candidates.sort(Comparator.comparing(Candidate::document).thenComparingInt(Candidate::index));
        var result = ExtractionRequest.JSON.createObjectNode();
        var groups = result.putArray("groups");
        for (int i = 0; i < candidates.size(); i++) {
            var left = candidates.get(i);
            for (int j = i + 1; j < candidates.size(); j++) {
                var right = candidates.get(j);
                if (left.document.equals(right.document)) continue;
                String reason = reason(left.values, right.values);
                if (reason == null) continue;
                var group = groups.addObject();
                group.putArray("document_ids").add(left.document).add(right.document);
                group.putObject("case_indices").put(left.document, left.index).put(right.document, right.index);
                group.put("confidence", "high").put("reason", reason);
            }
        }
        return result;
    }

    private static String reason(Map<Role, JsonNode> left, Map<Role, JsonNode> right) {
        for (Role role : Role.values()) {
            if (role != Role.REACTIONS && !left.get(role).asText().equalsIgnoreCase(right.get(role).asText())) return null;
        }
        var shared = terms(left.get(Role.REACTIONS));
        shared.retainAll(terms(right.get(Role.REACTIONS)));
        if (shared.isEmpty()) return null;
        return "Both reports describe %s, age %s, %s. Both give %s from %s, with onset on %s. Shared reactions include %s."
                .formatted(left.get(Role.IDENTITY).asText(), left.get(Role.AGE).asText(), left.get(Role.SEX).asText(),
                        left.get(Role.MEDICINE).asText(), left.get(Role.START).asText(), left.get(Role.ONSET).asText(),
                        String.join(", ", shared));
    }

    private static TreeSet<String> terms(JsonNode reactions) {
        var terms = new TreeSet<String>();
        for (var term : reactions) terms.add(term.asText().strip().toLowerCase(Locale.ROOT));
        return terms;
    }
}
