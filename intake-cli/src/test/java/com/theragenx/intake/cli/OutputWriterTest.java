package com.theragenx.intake.cli;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class OutputWriterTest {
    @Test void validatesTheSuppliedSchemaBeforeReplacingAnExistingOutput(@TempDir Path out) throws Exception {
        var json = new ObjectMapper();
        var result = json.readTree(Path.of("../schema/EXAMPLE-output-D01.json").toFile());
        var output = out.resolve("sample.json");
        OutputWriter.write(output, result);
        assertEquals(result, json.readTree(output.toFile()));
        var saved = Files.readString(output);
        ((com.fasterxml.jackson.databind.node.ObjectNode) result.at("/cases/0")).put("extra", true);
        assertThrows(IllegalArgumentException.class, () -> OutputWriter.write(output, result));
        assertEquals(saved, Files.readString(output));
    }

    @Test void markerPublicationFailureRestoresThePreviousOutput(@TempDir Path out) throws Exception {
        var result = new ObjectMapper().readTree(Path.of("../schema/EXAMPLE-output-D01.json").toFile());
        var target = out.resolve("sample.json");
        var recordings = Files.createDirectory(out.resolve("recordings"));
        var attempt = Files.createFile(recordings.resolve("attempt-00000002.json"));
        Files.createDirectory(recordings.resolve("selected"));
        assertThrows(java.io.IOException.class, () -> OutputWriter.write(target,result,attempt));
        assertFalse(Files.exists(target));
        Files.writeString(target,"previous output");
        assertThrows(java.io.IOException.class, () -> OutputWriter.write(target,result,attempt));
        assertEquals("previous output",Files.readString(target));
        assertTrue(Files.isDirectory(recordings.resolve("selected")));
    }
}
