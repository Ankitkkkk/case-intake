package com.theragenx.intake.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.theragenx.intake.core.CaseAssembler;
import com.theragenx.intake.core.Catalog;
import com.theragenx.intake.core.SourceDocument;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;

final class ReplayCommand {
    private ReplayCommand() {}

    static void run(List<SourceDocument.Input> inputs, Catalog catalog, Path fixtures, Path output) throws IOException {
        Path out = output.toAbsolutePath().normalize();
        if (out.getParent() == null || Files.isSymbolicLink(out)) {
            throw new IOException("Expected a dedicated output directory: " + out);
        }
        Files.createDirectories(out.getParent());
        Path work = Files.createTempDirectory(out.getParent(), ".replay-");
        Path stage = work.resolve("next");
        Path previous = work.resolve("previous");
        try {
            Files.createDirectory(stage);
            var results = new ArrayList<JsonNode>();
            for (var input : inputs) {
                try {
                    var result = rebuild(input.read(), catalog, fixtures);
                    OutputWriter.write(stage.resolve(input.id() + ".json"), result);
                    results.add(result);
                } catch (IOException failure) {
                    throw new IOException("Cannot replay " + input.id() + ": " + failure.getMessage(), failure);
                }
            }
            OutputWriter.writeDuplicates(stage, DuplicateIndex.build(catalog, results));
            if (Files.exists(out)) {
                checkOutputDirectory(out, stage);
                Files.move(out, previous, ATOMIC_MOVE);
            }
            try {
                Files.move(stage, out, ATOMIC_MOVE);
            } catch (IOException failure) {
                if (Files.exists(previous)) Files.move(previous, out, ATOMIC_MOVE);
                throw failure;
            }
            // Only discard the backup after the complete replacement is in place.
            if (Files.exists(previous)) deleteOutputs(previous);
            System.out.println("Replayed " + inputs.size() + " documents into " + output);
        } finally {
            if (Files.exists(stage)) deleteOutputs(stage);
            if (!Files.exists(previous)) Files.delete(work);
        }
    }

    private static JsonNode rebuild(SourceDocument source, Catalog catalog, Path fixtures) throws IOException {
        if (source.text().isEmpty()) return CaseAssembler.assemble(source, catalog, null, null);
        var record = RecordingStore.selected(fixtures, source);
        var protocol = ProviderProtocol.find(record.get("provider").textValue());
        String model = protocol.id + "/" + record.get("model").asText();
        JsonNode draft = null;
        try {
            draft = protocol.parse(record.get("response").textValue());
        } catch (ModelProvider.InvalidResponseException terminal) {
            // A selected refusal or truncation was published as a flagged document.
        } catch (IOException malformed) {
            // A verified malformed response can be the final recorded attempt after retries.
            // Older records lack checksums, so we cannot distinguish this from a damaged file.
            if (!record.has("response_digest")) throw malformed;
        }
        return CaseAssembler.assemble(source, catalog, draft, model);
    }

    private static void checkOutputDirectory(Path directory, Path stage) throws IOException {
        try (var files = Files.list(directory)) {
            for (var file : files.toList()) {
                Path replacement = stage.resolve(file.getFileName());
                if (file.endsWith(".DS_Store") && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                    Files.copy(file, replacement, LinkOption.NOFOLLOW_LINKS);
                    continue;
                }
                boolean staged = Files.isRegularFile(replacement, LinkOption.NOFOLLOW_LINKS);
                // A cut after a comma, inside a number or within UTF-8 need not raise JsonEOFException.
                // An exact byte prefix of a staged report is safe to regenerate at any cut point.
                if (staged && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                        && Files.size(file) < Files.size(replacement)
                        && Files.mismatch(file, replacement) == Files.size(file)) continue;
                OutputWriter.requireOutput(file, staged);
            }
        }
    }

    private static void deleteOutputs(Path directory) throws IOException {
        try (var files = Files.list(directory)) {
            for (Path path : files.toList()) Files.delete(path);
        }
        Files.delete(directory);
    }
}
