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
}
