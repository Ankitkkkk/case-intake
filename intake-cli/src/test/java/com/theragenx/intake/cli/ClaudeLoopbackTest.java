package com.theragenx.intake.cli;

import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class ClaudeLoopbackTest {
    @TempDir Path fixtures;

    @Test void sendsAndRecordsWireBytes() throws Exception {
        HttpServer server;
        try { server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(),0),0); }
        catch (SocketException ex) {
            String reason = String.valueOf(ex.getMessage()).toLowerCase(java.util.Locale.ROOT);
            Assumptions.assumeFalse(reason.contains("operation not permitted") || reason.contains("permission denied"),
                    "OS prohibits loopback sockets");
            throw ex;
        }
        var seen = new AtomicReference<String>();
        String response = ClaudeProviderTest.response("end_turn",ClaudeProviderTest.EMPTY);
        server.createContext("/v1/messages", e -> {
            try (e) {
                seen.set(new String(e.getRequestBody().readAllBytes(),StandardCharsets.UTF_8));
                byte[] body = response.getBytes(StandardCharsets.UTF_8);
                e.sendResponseHeaders(200,body.length);
                e.getResponseBody().write(body);
            }
        });
        server.start();
        try {
            String base = new URI("http",null,server.getAddress().getAddress().getHostAddress(),server.getAddress().getPort(),null,null,null).toString();
            var provider = ClaudeProvider.create(base,"model",ClaudeProviderTest.KEY,fixtures);
            provider.extract(ClaudeProviderTest.SOURCE,ClaudeProviderTest.catalog());
            try (var paths = Files.walk(fixtures)) {
                var record = ClaudeProviderTest.JSON.readTree(Files.readString(paths.filter(p -> p.getFileName().toString().endsWith(".json")).findFirst().orElseThrow()));
                assertEquals(seen.get(),record.get("request").textValue());
                assertEquals(response,record.get("response").textValue());
            }
        } finally { server.stop(0); }
    }
}
