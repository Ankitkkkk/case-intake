package com.theragenx.intake.cli;

import com.fasterxml.jackson.core.io.JsonEOFException;
import com.fasterxml.jackson.databind.JsonNode;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

final class OutputWriter {
    private static final Schema SCHEMA = loadSchema("extraction.schema.json");
    private static final Schema DUPLICATES = loadSchema("duplicates.schema.json");

    private OutputWriter() {}

    private static Schema loadSchema(String name) {
        try (var input = OutputWriter.class.getResourceAsStream("/" + name)) {
            if (input == null) throw new IllegalStateException("Missing " + name);
            return SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_7).getSchema(input);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read " + name, e);
        }
    }

    static void write(Path target, JsonNode result) throws IOException {
        write(target, result, null);
    }

    static void write(Path target, JsonNode result, Path attempt) throws IOException {
        if (target.endsWith("duplicates.json")) throw new IllegalArgumentException("Reserved document ID: duplicates");
        writeValidated(target, result, attempt, SCHEMA);
    }

    static void writeDuplicates(Path directory, JsonNode groups) throws IOException {
        writeValidated(directory.resolve("duplicates.json"), groups, null, DUPLICATES);
    }

    /** Match both the filename and the output schema before replacing or removing existing data. */
    static void requireOutput(Path file, boolean recoverTruncation) throws IOException {
        String name = file.getFileName().toString();
        if (name.endsWith(".json") && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            JsonNode previous;
            try {
                previous = ExtractionRequest.JSON.readTree(file.toFile());
            } catch (IOException failure) {
                if (recoverTruncation && failure instanceof JsonEOFException) return;
                throw new IOException("Cannot validate existing output " + file, failure);
            }
            if (recoverTruncation && (previous == null || previous.isMissingNode())) return;
            boolean index = name.equals("duplicates.json");
            if (previous != null && (index || name.equals(previous.path("document_id").asText() + ".json"))
                    && (index ? DUPLICATES : SCHEMA).validate(previous).isEmpty()) return;
        }
        throw new IOException("Refusing to replace a non-output file: " + file);
    }

    private static void writeValidated(Path target, JsonNode result, Path attempt, Schema schema) throws IOException {
        var errors = schema.validate(result);
        if (!errors.isEmpty()) throw new IllegalArgumentException("Invalid output: " + errors.getFirst());
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) requireOutput(target, false);

        Path directory = Files.createDirectories(target.toAbsolutePath().getParent());
        Path temporary = Files.createTempFile(directory, ".extraction-", ".tmp");
        try {
            Files.writeString(temporary, result.toPrettyString() + "\n");
            if (attempt == null) replace(temporary, target);
            else publishRecorded(temporary, target, attempt);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static synchronized void publishRecorded(Path temporary, Path target, Path attempt) throws IOException {
        // Serialize publication for this recording series across both threads and CLI processes.
        Path lock = attempt.resolveSibling(".publication.lock");
        try (var channel = java.nio.channels.FileChannel.open(lock, java.nio.file.StandardOpenOption.CREATE,
                java.nio.file.StandardOpenOption.WRITE); var ignored = channel.lock()) {
            Path previous = null;
            if (Files.exists(target)) {
                previous = Files.createTempFile(temporary.getParent(), ".previous-", ".tmp");
            }
            try {
                if (previous != null) Files.copy(target, previous, StandardCopyOption.REPLACE_EXISTING);
                replace(temporary, target);
                try {
                    RecordingStore.select(attempt);
                } catch (IOException selectionFailure) {
                    try {
                        if (previous == null) Files.delete(target);
                        else replace(previous, target);
                    } catch (IOException rollbackFailure) {
                        selectionFailure.addSuppressed(rollbackFailure);
                        previous = null; // Retain the backup for manual recovery.
                    }
                    throw selectionFailure;
                }
            } finally {
                if (previous != null) Files.deleteIfExists(previous);
            }
        }
    }

    private static void replace(Path from, Path to) throws IOException {
        Files.move(from, to, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }
}
