package com.theragenx.intake.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

final class OutputWriter {
    private static final Schema SCHEMA = loadSchema();

    private OutputWriter() {}

    private static Schema loadSchema() {
        try (var input = OutputWriter.class.getResourceAsStream("/extraction.schema.json")) {
            if (input == null) throw new IllegalStateException("Missing extraction.schema.json");
            return SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_7).getSchema(input);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read extraction.schema.json", e);
        }
    }

    static void write(Path target, JsonNode result) throws IOException {
        write(target, result, null);
    }

    static void write(Path target, JsonNode result, Path attempt) throws IOException {
        var errors = SCHEMA.validate(result);
        if (!errors.isEmpty()) throw new IllegalArgumentException("Invalid extraction: " + errors.getFirst());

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
