package com.theragenx.intake.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.theragenx.intake.core.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.*;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;
import static org.junit.jupiter.api.Assertions.*;

class ClaudeProviderTest {
    static final ObjectMapper JSON = new ObjectMapper();
    static final SourceDocument SOURCE = new SourceDocument("sample", Optional.of("Patient Jo reported rash after X."));
    static final String KEY = "dummy-credential-for-stub";
    @TempDir Path fixtures;
    RestClient.Builder client = RestClient.builder().baseUrl("http://localhost");
    MockRestServiceServer server = MockRestServiceServer.bindTo(client).build();
    List<Long> delays = new ArrayList<>();

    ClaudeProvider provider(int rpm, long tpm, long daily) {
        return new ClaudeProvider(client.build(), "stub-model", KEY, fixtures,
                new ClaudeProvider.Limits(rpm, tpm, daily, 300), "medium", delays::add, () -> 0L);
    }

    static Catalog catalog() {
        var root = JSON.createObjectNode().put("catalog_version", "test");
        var fields = root.putArray("fields");
        var types = List.of("string","coded","number","date","integer","string_list","coded_multi");
        for (int i = 0; i < 30; i++) {
            String type = types.get(i % types.size());
            var field = fields.addObject().put("type", type).put("id", "field_" + i);
            if (type.startsWith("coded")) field.putArray("options").addObject().put("code","x");
        }
        return Catalog.parse(root);
    }

    @Test void schemaIsClosedAndCatalogDriven() {
        var schema = ExtractionRequest.schema(catalog());
        checkClosed(schema);
        var ids = schema.at("/properties/cases/items/properties/fields/items/properties/field_id/enum");
        assertEquals(30, ids.size());
        for (int i = 0; i < 30; i++) assertEquals("field_" + i, ids.get(i).asText());
    }

    void checkClosed(JsonNode schema) {
        assertTrue(schema.path("type").isTextual());
        assertFalse(schema.has("oneOf") || schema.has("anyOf"));
        if (schema.has("properties")) {
            var properties = new HashSet<String>();
            schema.get("properties").fieldNames().forEachRemaining(properties::add);
            var required = new HashSet<String>();
            schema.path("required").forEach(id -> required.add(id.asText()));
            assertEquals(properties, required);
            assertEquals(false, schema.get("additionalProperties").asBoolean());
            schema.get("properties").forEach(this::checkClosed);
        }
        if (schema.has("items")) checkClosed(schema.get("items"));
    }

    static String response(String reason, String draft) {
        var msg = JSON.createObjectNode().put("stop_reason", reason);
        var blocks = msg.putArray("content");
        blocks.addObject().put("type","thinking").put("thinking","irrelevant");
        blocks.addObject().put("type","text").put("text",draft);
        return "  " + msg + "\n";
    }

    static final String EMPTY = "{\"cases\":[]}";
    List<JsonNode> records() throws IOException {
        try (var paths = Files.walk(fixtures)) {
            return paths.filter(p -> p.getFileName().toString().endsWith(".json")).sorted().map(p -> {
                try { return JSON.readTree(Files.readString(p)); }
                catch (IOException e) { throw new UncheckedIOException(e); }
            }).toList();
        }
    }

    static void fillUnknowns(JsonNode candidate, Catalog catalog, int count) {
        var fields = (com.fasterxml.jackson.databind.node.ArrayNode) candidate.get("fields");
        var seen = new HashSet<String>();
        fields.forEach(f -> seen.add(f.get("field_id").asText()));
        for (var definition : catalog.json().get("fields")) {
            if (fields.size() >= count) break;
            String id = definition.get("id").asText();
            if (!seen.add(id)) continue;
            var field = fields.addObject().put("field_id", id).put("status", "unknown")
                    .put("basis", "none").put("confidence", "none").put("note", "");
            field.putArray("values");
            field.putArray("evidence");
        }
    }

    @Test void retriesAndRecordsExactExchangeAndGroundsCase() throws Exception {
        var draft = JSON.createObjectNode();
        var candidate = draft.putArray("cases").addObject().put("label","Jo");
        var elements = candidate.putObject("elements");
        for (String name : List.of("patient","reporter","drug","event"))
            elements.putObject(name).put("present",true).put("quote", SOURCE.text().get()).put("context","").putArray("field_ids");
        var field = candidate.putArray("fields").addObject().put("field_id","field_0").put("status","extracted")
                .put("basis","stated").put("confidence","high").put("note","");
        field.putArray("values").add("Jo");
        field.putArray("evidence").addObject().put("quote","Patient Jo").put("context","");
        fillUnknowns(candidate, catalog(), 30);
        String answer = response("end_turn",draft.toString());
        var seen = new AtomicReference<String>();
        server.expect(r -> {}).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS).header("Retry-After","2").body("oops " + KEY));
        server.expect(r -> {
            assertEquals("/v1/messages", r.getURI().getPath());
            assertEquals(HttpMethod.POST,r.getMethod());
            assertEquals(KEY,r.getHeaders().getFirst("x-api-key"));
            assertEquals("2026-10-21",r.getHeaders().getFirst("anthropic-version"));
            seen.set(((MockClientHttpRequest)r).getBodyAsString(StandardCharsets.UTF_8));
        }).andRespond(withSuccess(answer,MediaType.APPLICATION_JSON));
        var selected = provider(10,100000,100000).extract(SOURCE,catalog());
        field.put("field_id","retired_field");
        var replayDraft = ClaudeProvider.parseResponse(response("end_turn",draft.toString()));
        assertEquals("retired_field",replayDraft.at("/cases/0/fields/0/field_id").asText());
        field.put("confidence",false);
        assertThrows(IOException.class, () -> ClaudeProvider.parseResponse(response("end_turn",draft.toString())));
        var assembled = CaseAssembler.assemble(SOURCE,catalog(),selected,"stub-model");
        assertEquals("Jo",assembled.at("/cases/0/fields/field_0/value").asText());
        var records = records();
        assertEquals(2,records.size());
        assertFalse(records.toString().contains(KEY));
        assertEquals(seen.get(),records.getLast().get("request").textValue());
        assertEquals(answer,records.getLast().get("response").textValue());
        assertTrue(delays.contains(2000L));
        var body = JSON.readTree(seen.get());
        assertEquals("anthropic",records.getLast().path("provider").asText());
        assertEquals("medium",body.at("/output_config/effort").asText());
        assertEquals("json_schema",body.at("/output_config/format/type").asText());
        assertEquals(SOURCE.text().get(),body.at("/messages/0/content").asText());
        assertFalse(body.has("tools") || body.has("temperature") || body.has("thinking"));
        server.verify();
    }

    @Test void refusesTransportWhenTheRecordingDirectoryCannotBeCreated() throws Exception {
        var obstruction = Files.writeString(fixtures.resolve("extract"), "keep me");
        // The mock server has no expected requests. Even one outgoing attempt fails this test.
        assertThrows(IOException.class, () -> provider(30,100000,100000).stage(SOURCE,catalog()));
        assertEquals("keep me", Files.readString(obstruction));
        server.verify();
    }

    @Test void rechecksRecordingStorageBeforeRetrying() throws Exception {
        server.expect(r -> {}).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));
        var provider = new ClaudeProvider(client.build(), "stub-model", KEY, fixtures,
                HttpModelProvider.DEFAULT_LIMITS, "medium", delay -> {
                    try {
                        Files.move(fixtures.resolve("extract"), fixtures.resolve("saved"));
                        Files.createFile(fixtures.resolve("extract"));
                    } catch (IOException failure) {
                        throw new UncheckedIOException(failure);
                    }
                }, () -> 0L);
        assertThrows(IOException.class, () -> provider.stage(SOURCE, catalog()));
        assertEquals(1, records().size());
        server.verify();
    }

    @Test void badKeyAndDailyBudgetFailBeforeTransport() {
        assertThrows(IllegalArgumentException.class, () -> ClaudeProvider.create("http://localhost","model"," ",fixtures));
        assertThrows(IOException.class, () -> provider(30,100000,1).extract(SOURCE,catalog()));
        server.verify();
    }

    @Test void redactsMixedEscapesAndPreservesSurroundingWireBytes() {
        var store = new RecordingStore(fixtures, "demo/token");
        String text = "prefix\\t demo\\/token, demo\\u005cu002ftoken, demo/token \\u00e9";
        assertEquals("prefix\\t [redacted], [redacted], [redacted] \\u00e9", store.redact(text));
    }

    @Test void redactsEvenACompletelyEscapedCredentialInAnErrorBody() throws Exception {
        StringBuilder encoded = new StringBuilder();
        for (char c : KEY.toCharArray()) encoded.append("\\u%04x".formatted((int) c));
        server.expect(r -> {}).andRespond(withStatus(HttpStatus.UNAUTHORIZED)
                .body("{\"error\":\"" + encoded + "\"}"));
        var failure = assertThrows(IOException.class, () -> provider(30,100000,100000).extract(SOURCE,catalog()));
        assertFalse(failure.getMessage().contains(KEY));
        var body = records().getFirst().get("response").textValue();
        assertEquals("[redacted]", JSON.readTree(body).get("error").textValue());
    }

    @Test void refusalAndTruncationAreRecordedFailures() throws Exception {
        for (String reason : List.of("refusal","max_tokens")) {
            var builder = RestClient.builder().baseUrl("http://localhost");
            var stub = MockRestServiceServer.bindTo(builder).build();
            stub.expect(r -> {}).andRespond(withSuccess(response(reason,EMPTY),MediaType.APPLICATION_JSON));
            var p = new ClaudeProvider(builder.build(),"model",KEY,fixtures,new ClaudeProvider.Limits(10,100000,100000,300),"medium",delays::add,()->0L);
            assertThrows(IOException.class,()->p.extract(SOURCE,catalog()));
            stub.verify();
        }
        assertEquals(2,records().size());
    }

    @Test void dropsAndMalformedDraftRetryWithinRequestBudget() throws Exception {
        server.expect(r -> {}).andRespond(r -> {throw new java.net.SocketTimeoutException(KEY);});
        server.expect(r -> {}).andRespond(withSuccess(response("end_turn","{\"cases\":[null]}"),MediaType.APPLICATION_JSON));
        server.expect(r -> {}).andRespond(withSuccess(response("end_turn",EMPTY),MediaType.APPLICATION_JSON));
        assertEquals(JSON.readTree(EMPTY),provider(1,100000,100000).extract(SOURCE,catalog()));
        assertEquals(3,records().size());
        assertFalse(records().toString().contains(KEY));
        assertTrue(delays.stream().anyMatch(ms -> ms >= 59000));
        server.verify();
    }

    @Test void malformedDataStagesTheFinalAttempt() throws Exception {
        for (String body : List.of("bad json", response("end_turn","{} trailing"), response("end_turn","{\"cases\":[null]}")))
            server.expect(r -> {}).andRespond(withSuccess(body,MediaType.APPLICATION_JSON));
        var staged = provider(10,100000,100000).stage(SOURCE,catalog());
        assertNotNull(staged.failure());
        assertNull(staged.draft());
        assertEquals(3, records().size());
        assertEquals("attempt-00000003.json",staged.attempt().getFileName().toString());
        assertFalse(Files.exists(staged.attempt().resolveSibling("selected")));
        server.verify();
    }

    @Test void stagingResponsesLeavesSelectionToPublisher() throws Exception {
        server.expect(r -> {}).andRespond(withSuccess(response("end_turn",EMPTY),MediaType.APPLICATION_JSON));
        server.expect(r -> {}).andRespond(withSuccess(response("refusal",""),MediaType.APPLICATION_JSON));
        server.expect(r -> {}).andRespond(withStatus(HttpStatus.UNAUTHORIZED));
        var provider = provider(10,100000,100000);
        var first = provider.stage(SOURCE,catalog());
        var second = provider.stage(SOURCE,catalog());
        assertNull(first.failure());
        assertNotNull(second.failure());
        assertEquals("attempt-00000001.json",first.attempt().getFileName().toString());
        assertEquals("attempt-00000002.json",second.attempt().getFileName().toString());
        assertThrows(IOException.class,()->provider.extract(SOURCE,catalog()));
        assertFalse(Files.exists(second.attempt().resolveSibling("selected")));
    }

    @Test void dailyExhaustionBlocksFurtherCallsAndUnsafeIdsNeverSend() throws Exception {
        var provider = provider(10,100000,100000);
        assertThrows(IOException.class, () -> provider.extract(new SourceDocument("../escape",SOURCE.text()),catalog()));
        server.expect(r -> {}).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS).body("Daily token limit reached"));
        assertThrows(IOException.class,()->provider.extract(SOURCE,catalog()));
        assertThrows(IOException.class,()->provider.extract(SOURCE,catalog()));
        assertEquals(1,records().size());
        server.verify();
    }

    @Test void requiresFiniteConnectAndReadTimeouts() {
        var positive = java.time.Duration.ofSeconds(2);
        var zero = java.time.Duration.ZERO;
        var limits = new ClaudeProvider.Limits(10,10000,10000,300);
        assertThrows(IllegalArgumentException.class, () -> ClaudeProvider.create("http://localhost","test",KEY,
                fixtures,limits,zero,positive,"medium"));
        assertThrows(IllegalArgumentException.class, () -> ClaudeProvider.create("http://localhost","test",KEY,
                fixtures,limits,positive,zero,"medium"));
    }

    @Test void quoteExamplesAreAbsentFromEverySuppliedText() throws IOException {
        String system = ExtractionRequest.body("stub", 300, "medium", SOURCE, catalog()).get("system").asText();
        String instructions = system.split("Trusted catalog:", 2)[0];
        var examples = java.util.regex.Pattern.compile("\"([^\"]+)\"").matcher(instructions)
                .results().map(match -> match.group(1)).toList();
        assertEquals(2, examples.size());
        var sources = SourceDocument.discover(Path.of("../documents"));
        assertFalse(sources.isEmpty());
        for (var source : sources) {
            String text = source.text().orElse("").toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
            for (String example : examples) {
                assertFalse(text.contains(example.toLowerCase(Locale.ROOT)), example + " occurs in " + source.id());
            }
        }
    }

    @Test void promptDistinguishesApproximateCalendarDatesFromVaguePeriods() {
        String prompt = ExtractionRequest.body("stub", 300, "medium", SOURCE, catalog())
                .get("system").asText().replaceAll("\\s+", " ");
        assertTrue(prompt.contains("If the report has no qualifying case, return one candidate indicating each missing element. Otherwise return only real patients, never an empty or placeholder candidate."));
        assertTrue(prompt.contains("exactly once per candidate, even when its status is unknown"));
        assertTrue(prompt.contains("A date with day, month and year is complete even when the report calls it approximate. Extract it with basis derived and confidence medium, never unknown. Do the same when a relative time points to one calendar day."));
        assertTrue(prompt.contains("basis derived and confidence medium"));
        assertTrue(prompt.contains("Use unknown when only a vague period is given"));
    }

    @Test void effortConfigurationAndPublishedDefaults() throws Exception {
        assertEquals(32000,ClaudeProvider.DEFAULT_LIMITS.outputTokens());
        assertEquals(java.time.Duration.ofSeconds(600),ClaudeProvider.DEFAULT_READ_TIMEOUT);
        var limits = new ClaudeProvider.Limits(10,100000,100000,300);
        assertThrows(IllegalArgumentException.class,
                () -> new ClaudeProvider(client.build(),"model",KEY,fixtures,limits,"other",delays::add,()->0L));
        var provider = new ClaudeProvider(client.build(),"model",KEY,fixtures,limits,"high",delays::add,()->0L);
        server.expect(r -> {
            var body = JSON.readTree(((MockClientHttpRequest)r).getBodyAsString(StandardCharsets.UTF_8));
            assertEquals("high",body.at("/output_config/effort").asText());
            assertEquals(300,body.get("max_tokens").intValue());
            String prompt = body.path("system").asText();
            for (String required : List.of("_value","_unit","three normalized characters"))
                assertTrue(prompt.contains(required));
        }).andRespond(withSuccess(response("end_turn",EMPTY),MediaType.APPLICATION_JSON));
        provider.extract(SOURCE,catalog());
        server.verify();
    }

    @Test void tokenWindowWaitsBeforeSecondRequest() throws Exception {
        var request = ExtractionRequest.body("stub-model",300,"medium",SOURCE,catalog()).toString();
        long tokens = request.getBytes(StandardCharsets.UTF_8).length + 300;
        var provider = provider(10,tokens,2*tokens);
        for (int i=0; i<2; i++)
            server.expect(r -> {}).andRespond(withSuccess(response("end_turn",EMPTY),MediaType.APPLICATION_JSON));
        provider.extract(SOURCE,catalog());
        provider.extract(SOURCE,catalog());
        assertEquals(List.of(60000L),delays);
        server.verify();
    }
}
