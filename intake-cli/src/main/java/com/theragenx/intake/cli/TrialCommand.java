package com.theragenx.intake.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.theragenx.intake.core.CaseAssembler;
import com.theragenx.intake.core.Catalog;
import com.theragenx.intake.core.SourceDocument;
import org.springframework.boot.ApplicationArguments;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/** Process one document or an explicit batch. Credentials and the live adapter are loaded only on explicit opt-in. */
final class TrialCommand {
    private final ObjectMapper json = new ObjectMapper();
    private final Function<String, ModelProvider> liveProvider;

    TrialCommand(Function<String, ModelProvider> liveProvider) {
        this.liveProvider = liveProvider;
    }

    public void run(ApplicationArguments args) throws IOException {
        boolean live = flag(args, "live");
        boolean batch = flag(args, "batch");
        boolean replay = flag(args, "replay");
        if (replay && (live || batch || args.containsOption("draft") || args.containsOption("id") || args.containsOption("model"))) {
            throw new IllegalArgumentException("Use --replay alone to rebuild all outputs from recordings");
        }
        if (!replay && live == args.containsOption("draft")) {
            throw new IllegalArgumentException("Choose exactly one of --draft=FILE, --live or --replay");
        }
        if (batch && (!live || args.containsOption("id"))) {
            throw new IllegalArgumentException("Use --batch with --live and without --id");
        }
        String id = batch || replay ? null : option(args, "id", null);
        Path documents = Path.of(option(args, "documents", "documents"));
        Path out = Path.of(option(args, "out", "out"));
        Path catalogPath = Path.of(option(args, "catalog", "catalog/field_catalog.json"));
        var catalog = Catalog.parse(json.readTree(catalogPath.toFile()));
        var inputs = SourceDocument.inputs(documents);
        if (id != null) {
            inputs = List.of(inputs.stream().filter(input -> input.id().equals(id)).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("No document with ID " + id)));
        }
        if (inputs.isEmpty()) throw new IllegalArgumentException("No documents in " + documents);
        if (replay) {
            Path fixtures = Path.of(option(args, "fixtures", System.getenv().getOrDefault("INTAKE_FIXTURES", "fixtures")));
            ReplayCommand.run(inputs, catalog, fixtures, out);
            return;
        }

        String modelId = option(args, "model", ClaudeProvider.DEFAULT_MODEL);
        ModelProvider provider = live && inputs.stream().anyMatch(SourceDocument.Input::hasText)
                ? liveProvider.apply(modelId) : null;
        var failures = new ArrayList<String>();
        var published = new ArrayList<JsonNode>();
        for (var input : inputs) {
            try {
                var source = input.read();
                ModelProvider.RecordedDraft recorded = null;
                String model = null;
                if (source.text().isPresent()) {
                    if (live) {
                        recorded = provider.stage(source, catalog);
                        model = ClaudeProvider.PROVIDER_NAME + "/" + modelId;
                    } else {
                        var draft = json.readTree(Path.of(option(args, "draft", null)).toFile());
                        recorded = new ModelProvider.RecordedDraft(draft, null, null);
                    }
                }
                var result = CaseAssembler.assemble(source, catalog, recorded == null ? null : recorded.draft(), model);
                Path target = out.resolve(source.id() + ".json");
                OutputWriter.write(target, result, recorded == null ? null : recorded.attempt());
                // Replay includes published partial results even when the command reports a failure.
                published.add(result);
                reportPublished(source, recorded, result, target);
            } catch (IOException | IllegalStateException | IllegalArgumentException failure) {
                if (!batch || Thread.currentThread().isInterrupted()) throw failure;
                failures.add(input.id());
                System.err.println(input.id() + " failed: " + failure.getMessage());
            }
        }
        if (batch) OutputWriter.writeDuplicates(out, DuplicateIndex.build(catalog, published));
        if (!failures.isEmpty()) {
            throw new IllegalStateException("Failed documents: " + String.join(", ", failures));
        }
    }

    private static void reportPublished(SourceDocument source, ModelProvider.RecordedDraft recorded,
                                        JsonNode result, Path target) {
        if (recorded != null && recorded.failure() != null && recorded.draft() != null) {
            throw new IllegalStateException(source.id() + ": " + recorded.failure().getMessage()
                    + ". Partial output saved to " + target, recorded.failure());
        }
        if (source.text().isPresent() && result.path("flags").valueStream()
                .anyMatch(flag -> "unsupported_format".equals(flag.textValue()))) {
            throw new IllegalStateException("Unusable draft for " + source.id() + ". See flags in " + target, recorded == null ? null : recorded.failure());
        }
        int count = result.path("cases").size();
        System.out.println(target + " (" + count + (count == 1 ? " case)" : " cases)"));
    }

    private static boolean flag(ApplicationArguments args, String name) {
        if (!args.containsOption(name)) return false;
        if (!args.getOptionValues(name).isEmpty()) throw new IllegalArgumentException("Use --" + name + " without a value");
        return true;
    }

    private static String option(ApplicationArguments args, String name, String fallback) {
        var values = args.getOptionValues(name);
        if (values == null && fallback != null) return fallback;
        if (values == null || values.size() != 1 || values.getFirst().isBlank()) {
            throw new IllegalArgumentException("Provide one --" + name + "=VALUE");
        }
        return values.getFirst();
    }
}
