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

        var documents = new ArrayList<SourceDocument>();
        for (var entry : byId.entrySet()) {
            var files = entry.getValue();
            Path first = files.getFirst();
            if (files.size() > 2 || (files.size() == 2 &&
                    (!first.getParent().equals(files.getLast().getParent()) ||
                            isText(first) == isText(files.getLast())))) {
                throw new IOException("Ambiguous source document " + entry.getKey() + ": " + files);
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
            documents.add(new SourceDocument(entry.getKey(), text));
        }
        return List.copyOf(documents);
    }

    private static boolean isText(Path file) {
        return file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".txt");
    }
}
