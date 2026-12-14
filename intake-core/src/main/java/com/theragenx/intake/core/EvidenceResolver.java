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
                int normalized = space ? ' ' : normalizeCharacter(cp);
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

    private static int normalizeCharacter(int cp) {
        return switch (cp) {
            case '‘', '’' -> 39;
            case '“', '”' -> '"';
            case '‐', '‑', '‒', '–', '—', '―' -> '-';
            default -> Character.toLowerCase(cp);
        };
    }

    private static boolean isWord(int cp) {
        return Character.isLetterOrDigit(cp) || cp == '_' || Character.getType(cp) == Character.NON_SPACING_MARK
                || Character.getType(cp) == Character.COMBINING_SPACING_MARK;
    }

    private boolean insideToken(int at) {
        if (at <= 0 || at >= source.length()) return false;
        int left = source.codePointBefore(at);
        int right = source.codePointAt(at);
        if (isWord(left) && isWord(right)) return true;
        // A decimal or grouping separator between digits belongs to the number on both sides.
        if ((left == '.' || left == ',') && Character.isDigit(right)) {
            if (at == 1) return true;
            int beforeSeparator = source.codePointBefore(at - 1);
            return Character.isDigit(beforeSeparator) || !isWord(beforeSeparator);
        }
        if ((right == '.' || right == ',') && Character.isDigit(left))
            return at + 1 < source.length() && Character.isDigit(source.codePointAt(at + 1));
        return false;
    }

    private List<Span> matches(String needle, boolean wholeTokens) {
        var result = new ArrayList<Span>();
        if (needle.isEmpty()) return result;
        for (int i = normalized.indexOf(needle); i >= 0; i = normalized.indexOf(needle, i + 1)) {
            var span = new Span(boundaries.get(i), boundaries.get(i + needle.length()));
            if (!wholeTokens || (!insideToken(span.start) && !insideToken(span.end))) result.add(span);
        }
        return result;
    }

    public Optional<ObjectNode> resolve(String quote, String context) {
        String needle = normalize(quote, null).strip();
        int significantEnd = needle.length();
        while (significantEnd > 0 && needle.charAt(significantEnd - 1) == '.') significantEnd--;
        if (needle.codePointCount(0, significantEnd) < 3) return Optional.empty();
        // Differences in case or line wrapping alone must not pick one patient over another.
        var candidates = matches(needle, true);
        if (candidates.size() > 1) {
            var scope = matches(normalize(context, null).strip(), false);
            candidates = candidates.stream().filter(span -> scope.stream()
                    .anyMatch(c -> c.start <= span.start && c.end >= span.end)).toList();
        }
        if (candidates.size() != 1) return Optional.empty();
        Span span = candidates.getFirst();
        return Optional.of(Catalog.JSON.objectNode().put("quote", source.substring(span.start, span.end))
                .put("start", source.codePointCount(0, span.start)).put("end", source.codePointCount(0, span.end)));
    }
}
