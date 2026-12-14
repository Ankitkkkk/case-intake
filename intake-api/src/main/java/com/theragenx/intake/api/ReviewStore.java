package com.theragenx.intake.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.theragenx.intake.core.Catalog;
import com.theragenx.intake.core.SourceDocument;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Set;

import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;

/** Per-document review state for a single local server. Never writes to the extraction folder. */
final class ReviewStore {
    private final ObjectMapper json;
    private final Path directory;

    ReviewStore(ObjectMapper json, Path directory) {
        this.json = json;
        this.directory = directory;
    }

    record Update(JsonNode decision, int reviewedFields, int totalFields) {}

    static int reviewed(JsonNode decisions) {
        return decisions.valueStream().mapToInt(JsonNode::size).sum();
    }

    static int total(JsonNode data) {
        return data.path("cases").valueStream().mapToInt(c -> c.path("fields").size()).sum();
    }

    private static String hash(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    // A page can remain open through a replay. Only the material being reviewed belongs in the
    // revision, so deciding one field does not invalidate the next decision from the same page.
    String revision(SourceDocument source, JsonNode data, Catalog catalog) {
        var snapshot = json.createArrayNode().add(source.text().orElse(null)).add(data).add(catalog.json());
        return hash(snapshot.toString());
    }

    private String binding(String digest, JsonNode patient, String id) {
        var identity = json.createArrayNode().add(digest).add(patient.path("case_index"))
                .add(patient.path("label")).add(id).add(patient.path("fields").get(id));
        return hash(identity.toString());
    }

    ObjectNode load(SourceDocument source, JsonNode data, Catalog catalog) throws IOException {
        Path file = directory.resolve(source.id() + ".json");
        var current = json.createObjectNode();
        if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) return current;
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Expected a review file");
        var stored = json.readTree(file.toFile());
        if (stored == null || !stored.isObject() || stored.properties().stream().anyMatch(entry ->
                !entry.getKey().matches("[0-9]+") || !entry.getValue().isObject()
                        || entry.getValue().valueStream().anyMatch(decision ->
                                !decision.path("binding").isTextual() || !decision.path("action").isTextual()))) {
            throw new IOException("Invalid review file");
        }
        String digest = hash(source.text().orElse(""));
        for (var patient : data.path("cases")) {
            String index = patient.get("case_index").asText();
            var fields = stored.path(index);
            for (var entry : fields.properties()) {
                String id = entry.getKey();
                var decision = entry.getValue();
                if (!patient.path("fields").has(id) || !catalog.contains(id)
                        || !binding(digest, patient, id).equals(decision.path("binding").textValue())) continue;
                try {
                    if ("edit".equals(decision.path("action").textValue())) catalog.validateEdit(id, decision.get("value"));
                } catch (IllegalArgumentException stale) {
                    continue;
                }
                current.withObjectProperty(index).set(id, decision);
            }
        }
        return current;
    }

    synchronized Update save(SourceDocument source, JsonNode data, Catalog catalog, int index,
                             String id, JsonNode request) throws IOException {
        var patient = data.path("cases").valueStream().filter(c -> c.path("case_index").asInt(-1) == index)
                .findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (!patient.path("fields").has(id) || !catalog.contains(id)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        String action = request.path("action").asText();
        boolean edit = action.equals("edit");
        if (!Set.of("accept", "reject", "edit", "clear").contains(action)
                || request.size() != (edit ? 2 : 1) || edit != request.has("value")) {
            throw new IllegalArgumentException("Choose accept, reject, clear, or edit with a value");
        }
        var current = load(source, data, catalog);
        String key = String.valueOf(index);
        var fields = current.withObjectProperty(key);
        ObjectNode decision = null;
        if ("clear".equals(action)) {
            fields.remove(id);
            if (fields.isEmpty()) current.remove(key);
        } else {
            decision = json.createObjectNode().put("action", action)
                    .put("binding", binding(hash(source.text().orElse("")), patient, id));
            if (edit) decision.set("value", catalog.validateEdit(id, request.get("value")));
            fields.set(id, decision);
        }
        Files.createDirectories(directory);
        var temp = Files.createTempFile(directory, ".review-", ".tmp");
        try {
            json.writeValue(temp.toFile(), current);
            Files.move(temp, directory.resolve(source.id() + ".json"), ATOMIC_MOVE, REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
        return new Update(decision, reviewed(current), total(data));
    }
}
