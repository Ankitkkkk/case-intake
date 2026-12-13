package com.theragenx.intake.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.theragenx.intake.core.CaseAssembler;
import com.theragenx.intake.core.Catalog;
import com.theragenx.intake.core.SourceDocument;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;

import java.io.IOException;
import java.nio.file.Path;
import java.util.function.Function;

/** Process a single document. Credentials and the live adapter are loaded only on explicit opt-in. */
final class TrialCommand implements ApplicationRunner {
    private final ObjectMapper json = new ObjectMapper();
    private final Function<String, ModelProvider> liveProvider;

    TrialCommand(Function<String, ModelProvider> liveProvider) {
        this.liveProvider = liveProvider;
    }

    @Override
    public void run(ApplicationArguments args) throws IOException {
        boolean live = args.containsOption("live");
        if (live == args.containsOption("draft") || (live && !args.getOptionValues("live").isEmpty())) {
            throw new IllegalArgumentException("Choose exactly one of --draft=FILE or --live");
        }
        String id = option(args, "id", null);
        Path documents = Path.of(option(args, "documents", "documents"));
        Path out = Path.of(option(args, "out", "out"));
        Path catalogPath = Path.of(option(args, "catalog", "catalog/field_catalog.json"));
        var catalog = Catalog.parse(json.readTree(catalogPath.toFile()));
        var source = SourceDocument.discover(documents).stream().filter(d -> d.id().equals(id))
                .findFirst().orElseThrow(() -> new IllegalArgumentException("No document with ID " + id));

        JsonNode draft = null;
        String model = null;
        ModelProvider.InvalidResponseException invalidResponse = null;
        if (source.text().isPresent()) {
            if (live) {
                String modelId = option(args, "model", ClaudeProvider.DEFAULT_MODEL);
                model = ClaudeProvider.PROVIDER_NAME + "/" + modelId;
                try {
                    draft = liveProvider.apply(modelId).extract(source, catalog);
                } catch (ModelProvider.InvalidResponseException e) {
                    invalidResponse = e;
                }
            } else {
                draft = json.readTree(Path.of(option(args, "draft", null)).toFile());
            }
        }
        var result = CaseAssembler.assemble(source, catalog, draft, model);
        Path target = out.resolve(source.id() + ".json");
        OutputWriter.write(target, result);
        if (source.text().isPresent() && result.path("flags").valueStream()
                .anyMatch(flag -> "unsupported_format".equals(flag.textValue()))) {
            throw new IllegalStateException("Unusable draft for " + id + ". See flags in " + target, invalidResponse);
        }
        int count = result.path("cases").size();
        System.out.println(target + " (" + count + (count == 1 ? " case)" : " cases)"));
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
