package com.theragenx.intake.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.HashSet;
import java.util.Set;

public final class Catalog {
    static final JsonNodeFactory JSON = JsonNodeFactory.instance;
    private final JsonNode root;

    private Catalog(JsonNode root) { this.root = root.deepCopy(); }

    public static Catalog parse(JsonNode root) {
        require(root != null && root.path("catalog_version").isTextual() && root.path("fields").isArray(),
                "Expected a catalog version and field definitions");
        var ids = new HashSet<String>();
        for (var field : root.path("fields")) {
            require(field.path("id").isTextual(), "Expected a string catalog field ID");
            String id = field.get("id").textValue();
            require(!id.isBlank() && ids.add(id), "Missing or duplicate catalog ID: " + id);
            require(Set.of("string","number","integer","coded","coded_multi","date","string_list")
                    .contains(field.path("type").asText()), "Unsupported type for " + id);
            var validation = field.path("validation");
            if (field.has("validation")) require(validation.isObject(), "Invalid validation for " + id);
            if (validation.has("pattern")) {
                require(validation.get("pattern").isTextual(), "Invalid pattern for " + id);
                java.util.regex.Pattern.compile(validation.get("pattern").textValue());
            }
            for (String bound : java.util.List.of("min","max")) {
                if (validation.has(bound))
                    require(validation.get(bound).isNumber(), "Invalid " + bound + " for " + id);
            }
            if (validation.has("min") && validation.has("max"))
                require(validation.get("min").decimalValue().compareTo(validation.get("max").decimalValue()) <= 0,
                        "Reversed bounds for " + id);
            if (field.path("type").asText().startsWith("coded")) {
                var options = field.path("options");
                require(options.isArray() && !options.isEmpty(), "Missing options for " + id);
                var codes = new HashSet<String>();
                for (var option : options) {
                    var code = option.path("code");
                    require(code.isTextual() && !code.textValue().isBlank() && codes.add(code.textValue()),
                            "Invalid or duplicate option for " + id);
                }
            }
        }
        return new Catalog(root);
    }

    public JsonNode json() { return root.deepCopy(); }

    public boolean contains(String id) {
        return root.get("fields").valueStream().anyMatch(field -> id.equals(field.get("id").textValue()));
    }

    /** Accept typed JSON at the review boundary, then apply the same value checks as extraction. */
    public JsonNode validateEdit(String id, JsonNode value) {
        var field = root.get("fields").valueStream().filter(f -> id.equals(f.get("id").textValue()))
                .findFirst().orElseThrow(() -> new IllegalArgumentException("Unknown field"));
        require(value != null && !value.isNull(), "Provide an edited value");
        var values = JSON.arrayNode();
        switch (field.get("type").asText()) {
            case "string_list", "coded_multi" -> {
                require(value.isArray(), "Expected a list");
                value.forEach(values::add);
            }
            case "integer" -> {
                require(value.isIntegralNumber(), "Expected a whole number");
                values.add(value.asText());
            }
            case "number" -> {
                require(value.isNumber(), "Expected a number");
                values.add(value.asText());
            }
            default -> {
                require(value.isTextual(), "Expected text");
                values.add(value.textValue());
            }
        }
        return convert(field, values);
    }

    static JsonNode convert(JsonNode field, JsonNode values) {
        String type = field.path("type").asText();
        require(values.isArray(), "Expected an array of draft values");
        boolean list = type.equals("coded_multi") || type.equals("string_list");
        require(list || values.size() == 1, "Expected one scalar value");
        var result = JSON.arrayNode();
        var options = new HashSet<String>();
        for (var option : field.path("options")) options.add(option.path("code").asText());
        var seen = new HashSet<String>();
        for (var item : values) {
            require(item.isTextual() && !item.textValue().isBlank(), "Expected a nonempty string");
            String value = item.textValue();
            var validation = field.path("validation");
            if (validation.has("pattern"))
                require(java.util.regex.Pattern.compile(validation.get("pattern").asText()).matcher(value).lookingAt(),
                        "Value fails the catalog pattern");
            if (type.equals("coded") || type.equals("coded_multi"))
                require(options.contains(value) && seen.add(value), "Invalid or duplicate option");
            if (type.equals("date")) {
                require(value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}"), "Expected an ISO date");
                try { LocalDate.parse(value); }
                catch (DateTimeParseException e) { throw new IllegalArgumentException("Invalid calendar date", e); }
            }
            if (type.equals("integer") || type.equals("number")) {
                String pattern = type.equals("integer") ? "-?(0|[1-9][0-9]*)"
                        : "-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?";
                require(value.matches(pattern), "Invalid " + type);
                var number = new BigDecimal(value);
                require(Double.isFinite(number.doubleValue()), "Number exceeds finite range");
                require(!validation.has("min") || number.compareTo(validation.get("min").decimalValue()) >= 0,
                        "Below catalog minimum");
                require(!validation.has("max") || number.compareTo(validation.get("max").decimalValue()) <= 0,
                        "Above catalog maximum");
                if (type.equals("integer")) result.add(new BigInteger(value));
                else result.add(number);
            } else result.add(value);
        }
        if (type.equals("coded_multi"))
            require(!seen.isEmpty() && !(seen.size() > 1 && seen.contains("none")), "Expected options or none alone");
        return list ? result : result.get(0);
    }

    static void require(boolean valid, String message) {
        if (!valid) throw new IllegalArgumentException(message);
    }
}
