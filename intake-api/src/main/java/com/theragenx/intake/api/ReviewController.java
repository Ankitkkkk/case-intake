package com.theragenx.intake.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.theragenx.intake.core.Catalog;
import com.theragenx.intake.core.SourceDocument;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api")
class ReviewController {
    private final ObjectMapper json;
    private final Path catalogFile;
    private final Path documents;
    private final Path out;
    private final ReviewStore reviews;

    ReviewController(ObjectMapper json, @Value("${intake.catalog:catalog/field_catalog.json}") Path catalogFile,
                     @Value("${intake.documents:documents}") Path documents,
                     @Value("${intake.out:out}") Path out,
                     @Value("${intake.reviews:.reviews/decisions}") Path reviewDirectory) {
        this.reviews = new ReviewStore(json, reviewDirectory);
        this.json = json;
        this.catalogFile = catalogFile;
        this.documents = documents;
        this.out = out;
    }

    record Summary(String id, String title, int caseCount, List<String> flags, int reviewedFields,
                   int totalFields, List<String> duplicateIds, String reviewError) {}
    record Detail(String id, String title, String text, boolean hasText, JsonNode extraction,
                  JsonNode decisions, List<JsonNode> duplicates, String reviewRevision) {}

    @GetMapping("/catalog")
    JsonNode catalog() throws IOException {
        return activeCatalog().json();
    }

    private Catalog activeCatalog() throws IOException {
        return Catalog.parse(json.readTree(catalogFile.toFile()));
    }

    @GetMapping("/documents")
    List<Summary> summaries() throws IOException {
        var groups = duplicateGroups();
        var catalog = activeCatalog();
        var results = new ArrayList<Summary>();
        for (var input : SourceDocument.inputs(documents)) {
            if (!published(input)) continue;
            var source = input.read();
            var data = extraction(source);
            var cases = data.get("cases");
            int reviewed = 0;
            String reviewError = null;
            try {
                reviewed = ReviewStore.reviewed(reviews.load(source, data, catalog));
            } catch (IOException failure) {
                reviewError = reviewFileError(source.id());
            }
            var flags = data.path("flags").valueStream().map(JsonNode::asText).toList();
            var related = matching(groups, source.id()).stream()
                    .flatMap(group -> group.path("document_ids").valueStream())
                    .map(JsonNode::asText).filter(id -> !id.equals(source.id())).distinct().toList();
            results.add(new Summary(source.id(), title(source), cases.size(), flags, reviewed,
                    ReviewStore.total(data), related, reviewError));
        }
        return results;
    }

    private static String reviewFileError(String id) {
        return "Cannot read saved decisions in " + id + ".json. Check the review file and try again.";
    }

    @GetMapping("/documents/{id}")
    ResponseEntity<?> document(@PathVariable String id) throws IOException {
        var source = source(id);
        var data = extraction(source);
        var catalog = activeCatalog();
        JsonNode decisions;
        try {
            decisions = reviews.load(source, data, catalog);
        } catch (IOException failure) {
            return ResponseEntity.internalServerError().body(Map.of("error", reviewFileError(id)));
        }
        return ResponseEntity.ok(new Detail(source.id(), title(source), source.text().orElse(null), source.text().isPresent(),
                data, decisions, matching(duplicateGroups(), id), reviews.revision(source, data, catalog)));
    }

    @PatchMapping(path = "/documents/{id}/cases/{index}/fields/{field}",
            consumes = {"application/json", "application/*+json"})
    ResponseEntity<?> decide(@PathVariable String id, @PathVariable int index, @PathVariable String field,
                             @RequestHeader(name = "X-Review-Revision", required = false) String revision,
                             @RequestBody byte[] body) throws IOException {
        JsonNode request;
        try {
            request = reviews.parseRequest(body);
        } catch (IOException malformed) {
            return ResponseEntity.badRequest().body(Map.of("error", "Send one JSON object with unique keys."));
        }
        var source = source(id);
        var data = extraction(source);
        var catalog = activeCatalog();
        if (revision != null && !revision.equals(reviews.revision(source, data, catalog))) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error",
                    "The report or catalog changed. Reload and check the field before saving."));
        }
        try {
            return ResponseEntity.ok(reviews.save(source, data, catalog, index, field, request));
        } catch (IllegalArgumentException invalid) {
            return ResponseEntity.badRequest().body(Map.of("error", invalid.getMessage()));
        } catch (IOException failure) {
            return ResponseEntity.internalServerError().body(Map.of("error", "Could not save the review file"));
        }
    }

    private SourceDocument source(String id) throws IOException {
        return SourceDocument.inputs(documents).stream()
                .filter(input -> input.id().equals(id) && published(input))
                .findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND)).read();
    }

    private boolean published(SourceDocument.Input input) {
        return !"duplicates".equals(input.id())
                && Files.isRegularFile(out.resolve(input.id() + ".json"), LinkOption.NOFOLLOW_LINKS);
    }

    private JsonNode extraction(SourceDocument source) throws IOException {
        var data = json.readTree(out.resolve(source.id() + ".json").toFile());
        if (data == null || !source.id().equals(data.path("document_id").textValue()) || !data.path("cases").isArray()) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Invalid document output");
        }
        return data;
    }

    private List<JsonNode> duplicateGroups() throws IOException {
        Path file = out.resolve("duplicates.json");
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return List.of();
        return json.readTree(file.toFile()).path("groups").valueStream().toList();
    }

    private static List<JsonNode> matching(List<JsonNode> groups, String id) {
        return groups.stream().filter(group -> group.path("document_ids").valueStream()
                .anyMatch(value -> id.equals(value.textValue()))).toList();
    }

    private static String title(SourceDocument source) {
        String text = source.text().orElse("");
        return text.lines().limit(12).map(String::strip)
                .filter(line -> line.regionMatches(true, 0, "Subject:", 0, 8))
                .map(line -> line.substring(8).strip()).filter(s -> !s.isEmpty()).findFirst()
                .orElseGet(() -> text.lines().map(String::strip).filter(s -> !s.isEmpty())
                        .findFirst().orElse(source.id()));
    }
}
