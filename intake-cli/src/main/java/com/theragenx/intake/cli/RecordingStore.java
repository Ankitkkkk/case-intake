package com.theragenx.intake.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.theragenx.intake.core.SourceDocument;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.HexFormat;

final class RecordingStore {
    private final Path root;
    private final String credential;
    private final ProviderProtocol protocol;

    RecordingStore(Path root, String credential) {
        this(root, credential, ProviderProtocol.ANTHROPIC);
    }

    RecordingStore(Path root, String credential, ProviderProtocol protocol) {
        this.root = root;
        this.credential = credential;
        this.protocol = protocol;
    }

    void validateId(String id) throws IOException {
        if (!id.matches("[a-zA-Z0-9_-][a-zA-Z0-9._-]{0,127}") || id.contains(credential))
            throw new IOException("Invalid recording source ID");
    }

    private static String digest(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
    }

    private Path directory(String id, String digest) throws IOException {
        return Files.createDirectories(root.resolve("extract").resolve(id).resolve(digest));
    }

    void checkWritable(SourceDocument source) throws IOException {
        // Exercise the same write and hard-link operations as publish, in the actual target directory.
        var dir = directory(source.id(), digest(source.text().orElseThrow()));
        Path probe = Files.createTempFile(dir, ".probe-", ".tmp");
        try {
            Files.writeString(probe, "test");
            Path link = Files.createLink(probe.resolveSibling(probe.getFileName() + ".link"), probe);
            Files.delete(link);
        } catch (UnsupportedOperationException unsupported) {
            throw new IOException("Recording storage must support hard links", unsupported);
        } finally {
            Files.deleteIfExists(probe);
        }
    }

    Path append(SourceDocument src, String model, String request, Integer status, String response) throws IOException {
        String id = src.id();
        String digest = digest(src.text().orElseThrow());
        Path dir = directory(id, digest);
        var record = ExtractionRequest.JSON.createObjectNode().put("operation","extract")
                .put("source_id",id).put("source_digest",digest).put("provider",protocol.id)
                .put("model",redact(model)).put("request",redact(request));
        if (status == null) record.put("transport_failure","Transport failure");
        else {
            String body = redact(response);
            record.put("status",status).put("response",body).put("response_digest", digest(body));
        }
        return publish(dir,record);
    }

    static JsonNode selected(Path root, SourceDocument source) throws IOException {
        String id = source.id();
        String digest = digest(source.text().orElseThrow());
        Path dir = root.resolve("extract").resolve(id).resolve(digest);
        Path marker = dir.resolve("selected");
        if (!Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Missing selection for " + id + " and source digest " + digest);
        }
        String name = Files.readString(marker).strip();
        if (!name.matches("attempt-[0-9]{8}\\.json") || !Files.isRegularFile(dir.resolve(name), LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Missing or invalid selected attempt for " + id);
        }
        int number = Integer.parseInt(name.substring(8, 16));
        var record = ExtractionRequest.JSON.readTree(dir.resolve(name).toFile());
        if (record == null || !id.equals(record.path("source_id").textValue())
                || !digest.equals(record.path("source_digest").textValue())
                || !"extract".equals(record.path("operation").textValue())
                || !record.path("provider").isTextual()
                || !record.path("model").isTextual() || record.get("model").asText().isBlank()
                || !record.path("attempt").isInt() || number < 1 || number != record.get("attempt").intValue()
                || !record.path("status").isInt() || record.get("status").intValue() != 200
                || !record.path("request").isTextual() || !record.path("response").isTextual()) {
            throw new IOException("Invalid recording metadata for " + id);
        }
        try {
            ProviderProtocol.find(record.get("provider").textValue())
                    .verifyRequest(record, source.text().orElseThrow());
        } catch (IllegalArgumentException unsupported) {
            throw new IOException("Unknown recorded provider for " + id);
        }
        if (record.has("response_digest") && !digest(record.get("response").textValue()).equals(record.get("response_digest").textValue())) {
            throw new IOException("Damaged response for " + id);
        }
        return record;
    }

    private static Path publish(Path dir, ObjectNode record) throws IOException {
        Path tmp = Files.createTempFile(dir,".pending-", ".tmp");
        try {
            for (int attempt = 1; ; attempt++) {
                Path target = dir.resolve(String.format(java.util.Locale.ROOT,"attempt-%08d.json",attempt));
                if (Files.exists(target)) continue;
                Files.writeString(tmp,record.put("attempt",attempt).toString());
                try {
                    Files.createLink(target,tmp);
                    return target;
                } catch (FileAlreadyExistsException ignored) { /* Another writer recorded this attempt. */ }
            }
        } finally { Files.deleteIfExists(tmp); }
    }

    static void select(Path attempt) throws IOException {
        Path dir = attempt.getParent();
        Path tmp = Files.createTempFile(dir, ".selected-", ".tmp");
        try {
            Files.writeString(tmp, attempt.getFileName().toString());
            Files.move(tmp, dir.resolve("selected"), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(tmp); }
    }

    String redact(String text) { return CredentialRedactor.redact(text, credential); }
}
