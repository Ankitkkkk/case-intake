package com.theragenx.intake.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import com.theragenx.intake.core.Catalog;
import com.theragenx.intake.core.SourceDocument;
import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.time.format.*;
import java.util.Locale;
import java.util.HashSet;
import java.util.function.LongSupplier;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.*;

public final class ClaudeProvider implements ModelProvider {
    public static final String DEFAULT_MODEL = "claude-sonnet-5-5";
    public static final String PROVIDER_NAME = "anthropic";
    static final java.util.Set<String> EFFORTS = java.util.Set.of("low","medium","high","xhigh","max");
    public static final String DEFAULT_EFFORT = "medium";
    public static final Limits DEFAULT_LIMITS = new Limits(30,200_000,2_000_000,32000);
    public static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(10);
    public static final Duration DEFAULT_READ_TIMEOUT = Duration.ofSeconds(600);
    private static final Schema WIRE_SCHEMA = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_7)
            .getSchema(ExtractionRequest.wireSchema());
    public record Limits(int requestsPerMinute, long tokensPerMinute, long tokensPerDay, int outputTokens) {
        public Limits {
            if (requestsPerMinute < 1 || tokensPerMinute < 1 || tokensPerDay < 1 || outputTokens < 1)
                throw new IllegalArgumentException("Request and token limits must be positive");
        }
    }
    interface Delay { void sleep(long millis) throws InterruptedException; }
    private record Response(int status, String body, String retryAfter) {}
    private final RestClient client;
    private final String model, key, effort;
    private final RecordingStore recordings;
    private final Limits limits;
    private final Delay delay;
    private final LongSupplier clock;
    private long minuteStart = -1, minuteTokens, requests, day = -1, dayTokens, logicalTime;

    public static ClaudeProvider create(String baseUrl, String model, String apiKey, Path fixtures) {
        return create(baseUrl, model, apiKey, fixtures, DEFAULT_LIMITS,
                DEFAULT_CONNECT_TIMEOUT,DEFAULT_READ_TIMEOUT,DEFAULT_EFFORT);
    }

    public static ClaudeProvider create(String baseUrl, String model, String apiKey, Path fixtures,
                                       Limits limits, Duration connectTimeout, Duration readTimeout, String effort) {
        requireCredential(apiKey);
        if (connectTimeout.isNegative() || connectTimeout.isZero() || readTimeout.isNegative() || readTimeout.isZero())
            throw new IllegalArgumentException("Connect and read timeouts must be positive");
        var http = HttpClient.newBuilder().connectTimeout(connectTimeout).followRedirects(HttpClient.Redirect.NEVER).build();
        var factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(readTimeout);
        var client = RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
        return new ClaudeProvider(client, model, apiKey, fixtures, limits, effort, Thread::sleep, System::currentTimeMillis);
    }

    ClaudeProvider(RestClient client, String model, String key, Path fixtures, Limits limits, String effort, Delay delay, LongSupplier clock) {
        requireCredential(key);
        this.client = client;
        this.model = model == null || model.isBlank() ? DEFAULT_MODEL : model;
        if (effort == null || !EFFORTS.contains(effort)) throw new IllegalArgumentException("Invalid Claude effort");
        this.effort = effort;
        this.key = key;
        this.recordings = new RecordingStore(fixtures,key);
        this.limits = limits;
        this.delay = delay;
        this.clock = clock;
    }

    private static void requireCredential(String key) {
        if (key == null || key.isBlank()) throw new IllegalArgumentException("Missing Claude API credential");
    }

    @Override public JsonNode extract(SourceDocument source, Catalog catalog) throws IOException {
        var recorded = stage(source, catalog);
        if (recorded.failure() != null) throw recorded.failure();
        return recorded.draft();
    }

    @Override public synchronized RecordedDraft stage(SourceDocument source, Catalog catalog) throws IOException {
        if (source.text().isEmpty()) throw new IOException("Missing source text");
        recordings.validateId(source.id());
        String request = ExtractionRequest.body(model,limits.outputTokens(),effort,source,catalog).toString();
        byte[] bytes = request.getBytes(StandardCharsets.UTF_8);
        for (int i = 0; i < 3; i++) {
            // Conservatively reserve one input token per UTF-8 byte plus the maximum completion.
            reserve((long) bytes.length + limits.outputTokens());
            Response response;
            try {
                response = client.post().uri("/v1/messages").contentType(MediaType.APPLICATION_JSON)
                        .header("x-api-key",key).header("anthropic-version","2026-10-21").body(bytes)
                        .exchange((req, res) -> new Response(res.getStatusCode().value(),
                                new String(res.getBody().readAllBytes(),StandardCharsets.UTF_8),
                                res.getHeaders().getFirst("Retry-After")));
            } catch (RestClientException e) {
                recordings.append(source,model,request,null,null);
                if (i == 2) throw new IOException("Claude transport failed after retries");
                pause(1000L << i);
                continue;
            }
            Path attempt = recordings.append(source,model,request,response.status,response.body);
            if (response.status == 429 && dailyExhausted(response.body)) {
                dayTokens = limits.tokensPerDay();
                throw new IOException("Claude daily quota exhausted");
            }
            if (response.status != 200) {
                boolean transientStatus = response.status == 429 || response.status == 408 || response.status >= 500;
                if (!transientStatus || i == 2) throw new IOException("Claude returned HTTP " + response.status);
                pause(retryDelay(response.retryAfter, i));
                continue;
            }
            JsonNode draft;
            try {
                draft = parseResponse(response.body);
            } catch (InvalidResponseException e) {
                return new RecordedDraft(null, attempt, e);
            } catch (IOException e) {
                if (i == 2) {
                    return new RecordedDraft(null, attempt, new InvalidResponseException("Malformed Claude response after retries"));
                }
                pause(1000L << i);
                continue;
            }
            if (!coversCatalog(draft, catalog)) {
                if (i == 2) return new RecordedDraft(draft, attempt,
                        new InvalidResponseException("Incomplete catalog coverage after retries"));
                pause(1000L << i);
                continue;
            }
            return new RecordedDraft(draft, attempt, null);
        }
        throw new AssertionError("Retry bound exceeded");
    }

    // Only live selection knows the requested catalog. Replay can use different definitions.
    private static boolean coversCatalog(JsonNode draft, Catalog catalog) {
        var expected = new HashSet<String>();
        catalog.json().get("fields").forEach(field -> expected.add(field.get("id").textValue()));
        for (var candidate : draft.get("cases")) {
            if (candidate.get("elements").valueStream().anyMatch(e -> !e.get("present").booleanValue())) continue;
            var remaining = new HashSet<>(expected);
            for (var field : candidate.get("fields")) {
                if (!remaining.remove(field.get("field_id").textValue())) return false;
            }
            if (!remaining.isEmpty()) return false;
        }
        return true;
    }

    public static JsonNode parseResponse(String body) throws IOException {
        JsonNode envelope = readJson(body);
        var reason = envelope.path("stop_reason");
        if (!reason.isTextual()) throw new IOException("Missing Claude stop reason");
        if (!reason.asText().equals("end_turn"))
            throw new InvalidResponseException("Claude did not complete extraction");
        var content = envelope.path("content");
        if (!content.isArray()) throw new IOException("Missing Claude content");
        var text = new StringBuilder();
        for (var block : content) {
            if (block.path("type").asText().equals("text")) {
                if (!block.path("text").isTextual()) throw new IOException("Invalid Claude text block");
                text.append(block.get("text").textValue());
            }
        }
        JsonNode draft = readJson(text.toString());
        if (!WIRE_SCHEMA.validate(draft).isEmpty()) throw new IOException("Invalid extraction draft structure");
        return draft;
    }

    private static JsonNode readJson(String text) throws IOException {
        if (text != null) {
            try {
                var value = ExtractionRequest.JSON.readTree(text);
                if (value != null && !value.isMissingNode()) return value;
            } catch (com.fasterxml.jackson.core.JsonProcessingException ignored) {
                // Parser diagnostics may contain raw provider content.
            }
        }
        throw new IOException("Malformed Claude JSON");
    }

    private static boolean dailyExhausted(String body) {
        String lower = body.toLowerCase(Locale.ROOT);
        return lower.contains("daily") || lower.contains("per day") || lower.contains("per-day");
    }

    private long retryDelay(String header, int retry) {
        if (header != null) {
            try { return Math.max(0, Math.multiplyExact(Long.parseLong(header.trim()),1000)); }
            catch (NumberFormatException | ArithmeticException ignored) {
                try {
                    long target = ZonedDateTime.parse(header,DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli();
                    return Math.max(0,target-now());
                } catch (DateTimeParseException ignoredDate) { /* Fall back to exponential delay. */ }
            }
        }
        return 1000L << retry;
    }

    private long now() { return Math.max(logicalTime,clock.getAsLong()); }

    private void pause(long millis) throws IOException {
        long start = now();
        try { delay.sleep(millis); }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Claude extraction interrupted");
        }
        logicalTime = start + millis;
    }

    private void reserve(long tokens) throws IOException {
        if (tokens > limits.tokensPerMinute()) throw new IOException("Request exceeds minute token budget");
        long now = now();
        if (minuteStart < 0 || now - minuteStart >= 60_000) resetMinute(now);
        if (requests >= limits.requestsPerMinute() || tokens > limits.tokensPerMinute() - minuteTokens) {
            pause(60_000 - (now-minuteStart));
            now = now();
            resetMinute(now);
        }
        long today = now / 86_400_000;
        if (day != today) { day = today; dayTokens = 0; }
        if (tokens > limits.tokensPerDay() - dayTokens) throw new IOException("Claude daily token budget exhausted");
        requests++;
        minuteTokens += tokens;
        dayTokens += tokens;
    }

    private void resetMinute(long now) { minuteStart = now; requests = 0; minuteTokens = 0; }
}
