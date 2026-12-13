package com.theragenx.intake.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class SourceDocumentTest {
    @TempDir Path root;

    @Test
    void sortsInputsAndPreservesText() throws IOException {
        Path nested = Files.createDirectory(root.resolve("nested"));
        Files.createFile(root.resolve("C.pdf"));
        Files.createFile(root.resolve("B.txt"));
        Files.createFile(nested.resolve("A.pdf"));
        Files.writeString(nested.resolve("A.txt"), "🧪\r\n");
        Files.createFile(root.resolve("ignore.json"));

        assertEquals(List.of(
                new SourceDocument("A", Optional.of("🧪\r\n")),
                new SourceDocument("B", Optional.of("")),
                new SourceDocument("C", Optional.empty())), SourceDocument.discover(root));
    }

    @Test
    void rejectsMatchingStemsFromDifferentDirectories() throws IOException {
        Files.createFile(root.resolve("A.pdf"));
        Files.createFile(Files.createDirectory(root.resolve("nested")).resolve("A.txt"));
        assertThrows(IOException.class, () -> SourceDocument.discover(root));
    }

    @Test
    void discoversSuppliedCorpus() throws IOException {
        var inputs = SourceDocument.discover(Path.of("..", "documents"));
        assertEquals(12, inputs.size());
        assertEquals(List.of("S03"), inputs.stream().filter(input -> input.text().isEmpty())
                .map(SourceDocument::id).toList());
    }
}
