package com.theragenx.intake.cli;

import java.util.BitSet;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

/** Find credential spans through JSON escaping without reformatting the recorded wire body. */
final class CredentialRedactor {
    private static final Pattern ESCAPE = Pattern.compile("\\\\(?:u[0-9a-fA-F]{4}|[\"\\\\/bfnrt])");
    private static final String MASK = "[redacted]";

    private CredentialRedactor() {}

    static String redact(String raw, String credential) {
        if (credential.isEmpty()) throw new IllegalArgumentException("Empty credential");
        if (raw.indexOf('\\') < 0) return raw.replace(credential, MASK);
        // The model draft is itself JSON inside a string in the provider envelope. Keep the
        // original boundaries while decoding each layer, including in malformed error bodies.
        int[] offsets = IntStream.rangeClosed(0, raw.length()).toArray();
        var sensitive = new BitSet();
        String layer = raw;
        while (true) {
            for (int i = layer.indexOf(credential); i >= 0; i = layer.indexOf(credential, i + credential.length())) {
                sensitive.set(offsets[i], offsets[i + credential.length()]);
            }
            var escapes = ESCAPE.matcher(layer);
            if (!escapes.find()) break;
            var decoded = new StringBuilder(layer.length());
            int start = 0;
            do {
                System.arraycopy(offsets, start, offsets, decoded.length(), escapes.start() - start + 1);
                decoded.append(layer, start, escapes.start()).append(decode(layer, escapes.start()));
                start = escapes.end();
            } while (escapes.find());
            System.arraycopy(offsets, start, offsets, decoded.length(), layer.length() - start + 1);
            layer = decoded.append(layer, start, layer.length()).toString();
        }
        if (sensitive.isEmpty()) return raw;
        var safe = new StringBuilder();
        int start = 0;
        for (int i = sensitive.nextSetBit(0); i >= 0; i = sensitive.nextSetBit(start)) {
            safe.append(raw, start, i).append(MASK);
            start = sensitive.nextClearBit(i);
        }
        return safe.append(raw, start, raw.length()).toString();
    }

    private static char decode(String text, int start) {
        char code = text.charAt(start + 1);
        return switch (code) {
            case 'u' -> (char) Integer.parseInt(text, start + 2, start + 6, 16);
            case 'b' -> '\b';
            case 'f' -> '\f';
            case 'n' -> '\n';
            case 'r' -> '\r';
            case 't' -> '\t';
            default -> code; // Escaped quote, slash or backslash
        };
    }
}
