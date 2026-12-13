package com.theragenx.intake.cli;

import com.fasterxml.jackson.databind.JsonNode;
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
import java.util.function.LongSupplier;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.*;

public final class ClaudeProvider implements ModelProvider {
    public static final String DEFAULT_MODEL = "claude-sonnet-5-5";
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
    private final RecordingStore recordings;
    private final Limits limits;
    private final Delay delay;
    private final LongSupplier clock;
    private long minuteStart = -1, minuteTokens, requests, day = -1, dayTokens, logicalTime;

    public static ClaudeProvider create(String baseUrl, String model, String apiKey, Path fixtures) {
        return create(baseUrl, model, apiKey, fixtures, new Limits(30,200_000,2_000_000,8192),
                Duration.ofSeconds(10),Duration.ofSeconds(120));
    }

    public static ClaudeProvider create(String baseUrl, String model, String apiKey, Path fixtures,
                                       Limits limits, Duration connectTimeout, Duration readTimeout) {
        if (connectTimeout.isNegative() || connectTimeout.isZero() || readTimeout.isNegative() || readTimeout.isZero())
            throw new IllegalArgumentException("Connect and read timeouts must be positive");
        var http = HttpClient.newBuilder().connectTimeout(connectTimeout).followRedirects(HttpClient.Redirect.NEVER).build();
        var factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(readTimeout);
        var client = RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
        return new ClaudeProvider(client, model, apiKey, fixtures, limits, Thread::sleep, System::currentTimeMillis);
    }

    ClaudeProvider(RestClient client, String model, String key, Path fixtures, Limits limits, Delay delay, LongSupplier clock) {
        if (key == null || key.isBlank()) throw new IllegalArgumentException("Missing Claude API credential");
        this.client = client;
        this.model = model == null || model.isBlank() ? DEFAULT_MODEL : model;
        this.key = key;
        this.recordings = new RecordingStore(fixtures,key);
        this.limits = limits;
        this.delay = delay;
        this.clock = clock;
    }

    @Override public synchronized JsonNode extract(SourceDocument source, Catalog catalog) throws IOException {
        if (source.text().isEmpty()) throw new IOException("Missing source text");
        recordings.validateId(source.id());
        String request = ExtractionRequest.body(model,limits.outputTokens(),source,catalog).toString();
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
                var envelope = ExtractionRequest.JSON.readTree(response.body);
                if (envelope == null) throw new IOException();
                var reason = envelope.path("stop_reason");
                if (reason.isTextual() && !reason.asText().equals("end_turn"))
                    throw new InvalidResponseException("Claude did not complete extraction");
                var content = envelope.path("content");
                if (!reason.isTextual() || !content.isArray()) throw new IOException();
                var text = new StringBuilder();
                for (var block : content)
                    if (block.path("type").asText().equals("text") && block.path("text").isTextual())
                        text.append(block.get("text").textValue());
                draft = ExtractionRequest.JSON.readTree(text.toString());
                if (draft == null || !draft.path("cases").isArray()) throw new IOException();

            } catch (InvalidResponseException e) {
                throw e;
            } catch (IOException e) {
                if (i == 2) throw new InvalidResponseException("Malformed Claude response after retries");
                pause(1000L << i);
                continue;
            }
            RecordingStore.select(attempt);
            return draft;
        }
        throw new AssertionError("Retry bound exceeded");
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
