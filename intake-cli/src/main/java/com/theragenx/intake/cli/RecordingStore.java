package com.theragenx.intake.cli;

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

    RecordingStore(Path root, String credential) {
        this.root = root;
        this.credential = credential;
    }

    void validateId(String id) throws IOException {
        if (!id.matches("[a-zA-Z0-9_-][a-zA-Z0-9._-]{0,127}") || id.contains(credential))
            throw new IOException("Invalid recording source ID");
    }

    Path append(SourceDocument src, String model, String request, Integer status, String response) throws IOException {
        String id = src.id();
        String digest;
        try {
            digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(src.text().orElseThrow().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
        Path dir = Files.createDirectories(root.resolve("extract").resolve(id).resolve(digest));
        var record = ExtractionRequest.JSON.createObjectNode().put("operation","extract")
                .put("source_id",id).put("source_digest",digest).put("provider",ClaudeProvider.PROVIDER_NAME)
                .put("model",clean(model)).put("request",clean(request));
        if (status == null) record.put("transport_failure","Transport failure");
        else record.put("status",status).put("response",clean(response));
        return publish(dir,record);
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

    private String clean(String text) { return text.replace(credential,"[redacted]"); }
}
