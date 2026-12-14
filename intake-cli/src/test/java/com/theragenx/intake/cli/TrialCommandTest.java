package com.theragenx.intake.cli;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.DefaultApplicationArguments;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class TrialCommandTest {
    @TempDir Path root;
    private final ObjectMapper json = new ObjectMapper();

    private DefaultApplicationArguments options(String id, String... extra) throws IOException {
        Path catalog = Files.writeString(root.resolve("catalog.json"), """
                {"catalog_version":"trial","fields":[{"id":"detail","type":"string"}]}
                """);
        var args = new java.util.ArrayList<>(java.util.List.of(
                "--catalog=" + catalog, "--documents=" + root, "--out=" + root.resolve("output")));
        if (id != null) args.add("--id=" + id);
        args.addAll(java.util.List.of(extra));
        return new DefaultApplicationArguments(args.toArray(String[]::new));
    }

    @Test void offlineTrialDoesNotConstructALiveProvider() throws Exception {
        Files.writeString(root.resolve("sample.txt"), "Unused product. No adverse event.");
        Path draft = Files.writeString(root.resolve("draft.json"), "{\"cases\":[]}");
        var command = new TrialCommand(opt -> { throw new AssertionError("Live provider requested"); });
        command.run(options("sample", "--draft=" + draft));
        var actual = json.readTree(root.resolve("output/sample.json").toFile());
        assertEquals("trial", actual.path("catalog_version").asText());
        assertEquals("no_case_reported", actual.at("/flags/0").asText());
        assertTrue(actual.path("cases").isEmpty());
    }

    @Test void refusesAccidentalLiveCallsOrMixedModes() throws Exception {
        Files.writeString(root.resolve("example.txt"), "A report");
        var command = new TrialCommand(opt -> { throw new AssertionError("Live provider requested"); });
        assertThrows(IllegalArgumentException.class, () -> command.run(options("example")));
        assertThrows(IllegalArgumentException.class, () -> command.run(options("example", "--live", "--draft=test")));
        assertThrows(IllegalArgumentException.class, () -> command.run(options("example", "--live=false")));
        assertThrows(IllegalArgumentException.class, () -> command.run(options("../example", "--live")));
        assertThrows(IllegalArgumentException.class, () -> command.run(options(null, "--live")));
        assertThrows(IllegalArgumentException.class, () -> command.run(options("example", "--live", "--batch")));
        assertThrows(IllegalArgumentException.class, () -> command.run(options(null, "--live", "--batch=false")));
        assertThrows(IllegalArgumentException.class, () -> command.run(options(null, "--batch", "--draft=x")));
    }

    @Test void batchSharesOneProviderAndContinuesAfterEachTypeOfFailure() throws Exception {
        Path nested = Files.createDirectory(root.resolve("nested"));
        for (var id : java.util.List.of("a", "c", "d", "z")) Files.writeString(nested.resolve(id + ".txt"), id);
        Files.write(root.resolve("b.txt"), new byte[] {(byte) 0xff});
        Files.createFile(nested.resolve("scan.pdf"));
        var opened = new java.util.ArrayList<String>();
        var processed = new java.util.ArrayList<String>();
        var command = new TrialCommand(model -> {
            opened.add(model);
            return (source, catalog) -> {
                processed.add(source.id());
                return switch (source.id()) {
                    case "c" -> throw new IOException("Transport failure");
                    case "d" -> throw new ModelProvider.InvalidResponseException("Refusal");
                    default -> json.readTree("{\"cases\":[]}");
                };
            };
        });
        var failure = assertThrows(IllegalStateException.class,
                () -> command.run(options(null, "--batch", "--live", "--model=fake")));
        assertEquals(java.util.List.of("fake"), opened);
        assertEquals(java.util.List.of("a", "c", "d", "z"), processed);
        assertEquals("Failed documents: c, d", failure.getMessage());
        Path output = root.resolve("output");
        assertFalse(Files.exists(output.resolve("c.json")));
        for (var id : java.util.List.of("b", "d", "scan")) {
            var result = json.readTree(output.resolve(id + ".json").toFile());
            assertEquals("unsupported_format", result.at("/flags/0").textValue());
        }
        assertFalse(json.readTree(output.resolve("z.json").toFile()).has("model"));
    }

    @Test void unreadableTextReplacesStaleCasesWithoutCredentials() throws Exception {
        Files.write(root.resolve("bad.txt"), new byte[]{(byte) 0xff});
        var target = Files.createDirectory(root.resolve("output")).resolve("bad.json");
        String previous = Files.readString(Path.of("../schema/EXAMPLE-output-D01.json")).replace("D01", "bad");
        Files.writeString(target, previous);
        new TrialCommand(model -> { throw new AssertionError("Live provider requested"); })
                .run(options("bad", "--live"));
        var result = json.readTree(target.toFile());
        assertEquals("unsupported_format", result.at("/flags/0").asText());
        assertEquals("unreadable_text", result.at("/flags/1").asText());
        assertTrue(result.path("cases").isEmpty());
    }

    @Test void batchOfScansDoesNotNeedCredentials() throws Exception {
        Files.createFile(root.resolve("scan.pdf"));
        new TrialCommand(model -> { throw new AssertionError("Live provider requested"); })
                .run(options(null, "--live", "--batch"));
        assertTrue(Files.isRegularFile(root.resolve("output/scan.json")));
    }

    @Test void unsupportedPdfNeedsNeitherADraftNorCredentials() throws Exception {
        Files.createFile(root.resolve("scan.pdf"));
        new TrialCommand(opt -> { throw new AssertionError("Live provider requested"); })
                .run(options("scan", "--live"));
        var result = json.readTree(root.resolve("output/scan.json").toFile());
        assertEquals("unsupported_format", result.at("/flags/0").asText());
        assertEquals(0, result.path("cases").size());
    }

    @Test void processingFailureIsVisibleAndStillProducesAFlaggedFile() throws Exception {
        Files.writeString(root.resolve("bad.txt"), "No usable model response.");
        Path draft = Files.writeString(root.resolve("bad.json"), "{}");
        var command = new TrialCommand(opt -> { throw new AssertionError("Live provider requested"); });
        var error = assertThrows(IllegalStateException.class, () -> command.run(options("bad", "--draft=" + draft)));
        assertTrue(error.getMessage().contains("bad"));
        var result = json.readTree(root.resolve("output/bad.json").toFile());
        assertEquals("unsupported_format", result.at("/flags/0").asText());
    }

    @Test void invalidResponseWritesAFlaggedFileAndFailsTheRun() throws Exception {
        Files.writeString(root.resolve("broken.txt"), "A report");
        var command = new TrialCommand(model -> (source, catalog) -> {
            throw new ModelProvider.InvalidResponseException("Truncated response");
        });
        var error = assertThrows(IllegalStateException.class, () -> command.run(options("broken", "--live")));
        assertTrue(error.getMessage().contains("broken"));
        var result = json.readTree(root.resolve("output/broken.json").toFile());
        assertEquals("unsupported_format", result.at("/flags/0").textValue());
        assertTrue(result.path("cases").isEmpty());
    }

    @Test void transportFailurePreservesPreviousResult() throws Exception {
        Files.writeString(root.resolve("previous.txt"), "A report");
        Path existing = Files.writeString(Files.createDirectory(root.resolve("output")).resolve("previous.json"), "{}");
        var command = new TrialCommand(model -> (source, catalog) -> {
            assertEquals("test-model", model);
            throw new IOException("Transport failed");
        });
        assertThrows(IOException.class, () -> command.run(options("previous", "--live", "--model=test-model")));
        assertEquals("{}", Files.readString(existing));
    }
}
