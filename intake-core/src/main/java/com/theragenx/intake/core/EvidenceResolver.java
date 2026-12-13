package com.theragenx.intake.core;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

public final class EvidenceResolver {
    private record Span(int start, int end) {}
    private final String source;
    private final String normalized;
    private final List<Integer> boundaries = new ArrayList<>();

    public EvidenceResolver(String source) {
        this.source = source;
        this.normalized = normalize(source, boundaries);
    }

    private static String normalize(String input, List<Integer> boundaries) {
        var buffer = new StringBuilder();
        boolean previousSpace = false;
        for (int i = 0; i < input.length();) {
            int cp = input.codePointAt(i);
            boolean space = Character.isWhitespace(cp) || Character.isSpaceChar(cp);
            if (!(space && previousSpace)) {
                int normalized = space ? ' ' : Character.toLowerCase(cp);
                buffer.appendCodePoint(normalized);
                if (boundaries != null)
                    for (int j = 0; j < Character.charCount(normalized); j++) boundaries.add(i);
            }
            i += Character.charCount(cp);
            previousSpace = space;
        }
        if (boundaries != null) boundaries.add(input.length());
        return buffer.toString();
    }

    private List<Span> matches(String query, boolean exact) {
        String needle = exact ? query : normalize(query, null).strip();
        String text = exact ? source : normalized;
        var result = new ArrayList<Span>();
        if (!needle.isEmpty()) {
            for (int i = text.indexOf(needle); i >= 0; i = text.indexOf(needle, i + 1)) {
                int end = i + needle.length();
                result.add(exact ? new Span(i, end) : new Span(boundaries.get(i), boundaries.get(end)));
            }
        }
        return result;
    }

    public Optional<ObjectNode> resolve(String quote, String context) {
        String needle = normalize(quote, null).strip();
        if (needle.codePointCount(0, needle.length()) < 3) return Optional.empty();
        var candidates = matches(quote, true);
        if (candidates.isEmpty()) candidates = matches(quote, false);
        if (candidates.size() > 1) {
            var contexts = matches(context, true);
            if (contexts.isEmpty()) contexts = matches(context, false);
            final var scope = contexts;
            candidates = candidates.stream().filter(span -> scope.stream()
                    .anyMatch(c -> c.start <= span.start && c.end >= span.end)).toList();
        }
        if (candidates.size() != 1) return Optional.empty();
        Span span = candidates.getFirst();
        return Optional.of(Catalog.JSON.objectNode().put("quote", source.substring(span.start, span.end))
                .put("start", source.codePointCount(0, span.start)).put("end", source.codePointCount(0, span.end)));
    }
}
