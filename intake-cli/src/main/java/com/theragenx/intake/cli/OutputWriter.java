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
        var errors = SCHEMA.validate(result);
        if (!errors.isEmpty()) throw new IllegalArgumentException("Invalid extraction: " + errors.getFirst());

        Path directory = Files.createDirectories(target.toAbsolutePath().getParent());
        Path temporary = Files.createTempFile(directory, ".extraction-", ".tmp");
        try {
            Files.writeString(temporary, result.toPrettyString() + "\n");
            Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
