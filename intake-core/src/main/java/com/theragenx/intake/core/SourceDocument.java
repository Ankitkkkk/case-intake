package com.theragenx.intake.core;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.TreeMap;

public record SourceDocument(String id, Optional<String> text) {
    public static List<SourceDocument> discover(Path root) throws IOException {
        var documents = new ArrayList<SourceDocument>();
        for (var input : inputs(root)) documents.add(input.read());
        return List.copyOf(documents);
    }

    /** Index paths first so a read failure can be handled per document by a batch caller. */
    public static List<Input> inputs(Path root) throws IOException {
        var byId = new TreeMap<String, List<Path>>();
        try (var paths = Files.walk(root)) {
            var files = paths.filter(Files::isRegularFile).iterator();
            while (files.hasNext()) {
                Path file = files.next();
                String name = file.getFileName().toString();
                String lower = name.toLowerCase(Locale.ROOT);
                if (lower.endsWith(".pdf") || lower.endsWith(".txt")) {
                    String id = name.substring(0, name.length() - 4);
                    byId.computeIfAbsent(id, ignored -> new ArrayList<>()).add(file);
                }
            }
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }

        return byId.entrySet().stream().map(e -> new Input(e.getKey(), List.copyOf(e.getValue()))).toList();
    }

    public record Input(String id, List<Path> files) {
        public boolean hasText() {
            return files.stream().anyMatch(SourceDocument::isText);
        }

        public SourceDocument read() throws IOException {
            Path first = files.getFirst();
            if (files.size() > 2 || (files.size() == 2 &&
                    (!first.getParent().equals(files.getLast().getParent()) ||
                            isText(first) == isText(files.getLast())))) {
                throw new IOException("Ambiguous source document " + id + ": " + files);
            }
            Optional<String> text = Optional.empty();
            for (Path file : files) {
                if (isText(file)) {
                    try {
                        text = Optional.of(Files.readString(file));
                    } catch (IOException e) {
                        throw new IOException("Failed to read " + file, e);
                    }
                }
            }
            return new SourceDocument(id, text);
        }
    }

    private static boolean isText(Path file) {
        return file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".txt");
    }
}
