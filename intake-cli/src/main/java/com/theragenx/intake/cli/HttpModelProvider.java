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

/** Request recording, throttling, retry and draft validation shared by the HTTP adapters. */
abstract class HttpModelProvider implements ModelProvider {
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
    private final String model, key;
    private final ProviderProtocol protocol;
    private final RecordingStore recordings;
    private final Limits limits;
    private final Delay delay;
    private final LongSupplier clock;
    private long minuteStart = -1, minuteTokens, requests, day = -1, dayTokens, logicalTime;

    static RestClient client(String baseUrl, Duration connectTimeout, Duration readTimeout) {
        if (connectTimeout.isNegative() || connectTimeout.isZero() || readTimeout.isNegative() || readTimeout.isZero())
            throw new IllegalArgumentException("Connect and read timeouts must be positive");
        var http = HttpClient.newBuilder().connectTimeout(connectTimeout).followRedirects(HttpClient.Redirect.NEVER).build();
        var factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(readTimeout);
        return RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
    }

    HttpModelProvider(ProviderProtocol protocol, RestClient client, String model, String key, Path fixtures,
                      Limits limits, Delay delay, LongSupplier clock) {
        if (key == null || key.isBlank()) throw new IllegalArgumentException("Missing " + protocol.label + " API credential");
        if (model == null || model.isBlank()) throw new IllegalArgumentException("Specify --model=ID for " + protocol.id);
        if (model.contains(key)) throw new IllegalArgumentException("Invalid model ID");
        this.protocol = protocol;
        this.client = client;
        this.model = model;
        this.key = key;
        this.recordings = new RecordingStore(fixtures, key, protocol);
        this.limits = limits;
        this.delay = delay;
        this.clock = clock;
    }

    @Override public String modelId() { return protocol.id + "/" + model; }

    abstract RestClient.RequestBodySpec post(RestClient client, String key);
    abstract JsonNode request(String model, int maxTokens, SourceDocument source, Catalog catalog);

    @Override public JsonNode extract(SourceDocument source, Catalog catalog) throws IOException {
        var recorded = stage(source, catalog);
        if (recorded.failure() != null) throw recorded.failure();
        return recorded.draft();
    }

    @Override public synchronized RecordedDraft stage(SourceDocument source, Catalog catalog) throws IOException {
        if (source.text().isEmpty()) throw new IOException("Missing source text");
        recordings.validateId(source.id());
        String request = request(model, limits.outputTokens(), source, catalog).toString();
        byte[] bytes = request.getBytes(StandardCharsets.UTF_8);
        for (int i = 0; i < 3; i++) {
            // Conservatively reserve one input token per UTF-8 byte plus the maximum completion.
            reserve((long) bytes.length + limits.outputTokens());
            recordings.checkWritable(source);
            Response response;
            try {
                response = post(client, key).contentType(MediaType.APPLICATION_JSON).body(bytes)
                        .exchange((req, res) -> new Response(res.getStatusCode().value(),
                                new String(res.getBody().readAllBytes(),StandardCharsets.UTF_8),
                                res.getHeaders().getFirst("Retry-After")));
            } catch (RestClientException e) {
                recordings.append(source,model,request,null,null);
                if (i == 2) throw new IOException(protocol.label + " transport failed after retries");
                pause(1000L << i);
                continue;
            }
            Path attempt = recordings.append(source,model,request,response.status,response.body);
            if (response.status == 429 && dailyExhausted(response.body)) {
                dayTokens = limits.tokensPerDay();
                throw new IOException(protocol.label + " daily quota exhausted");
            }
            if (response.status != 200) {
                boolean transientStatus = response.status == 429 || response.status == 408 || response.status >= 500;
                if (!transientStatus || i == 2) throw new IOException(protocol.label + " returned HTTP " + response.status);
                pause(retryDelay(response.retryAfter, i));
                continue;
            }
            JsonNode draft;
            try {
                // Parse the same sanitized text replay sees, including any echoed credential.
                draft = protocol.parse(recordings.redact(response.body));
            } catch (InvalidResponseException e) {
                return new RecordedDraft(null, attempt, e);
            } catch (IOException e) {
                if (i == 2) {
                    return new RecordedDraft(null, attempt, new InvalidResponseException("Malformed model response after retries"));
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

    static JsonNode parseDraft(String text) throws IOException {
        JsonNode draft = readJson(text);
        if (!WIRE_SCHEMA.validate(draft).isEmpty()) throw new IOException("Invalid extraction draft structure");
        return draft;
    }

    static JsonNode readJson(String text) throws IOException {
        if (text != null) {
            try {
                var value = ExtractionRequest.JSON.readTree(text);
                if (value != null && !value.isMissingNode()) return value;
            } catch (com.fasterxml.jackson.core.JsonProcessingException ignored) {
                // Parser diagnostics may contain raw provider content.
            }
        }
        throw new IOException("Malformed model JSON");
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
            throw new IOException(protocol.label + " extraction interrupted");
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
        if (tokens > limits.tokensPerDay() - dayTokens) throw new IOException(protocol.label + " daily token budget exhausted");
        requests++;
        minuteTokens += tokens;
        dayTokens += tokens;
    }

    private void resetMinute(long now) { minuteStart = now; requests = 0; minuteTokens = 0; }
}
