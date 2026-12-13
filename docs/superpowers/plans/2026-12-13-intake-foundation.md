# Case intake foundation implementation plan

> For agentic workers, use subagent-driven-development or executing-plans to deliver each testable task in order.

**Goal** — Deliver P1.1 through P1.3 of the [case intake design](../specs/2026-12-13-case-intake-design.md), with no live model traffic.

**Architecture** — One Maven reactor. Both Spring applications depend on intake-core. Only intake-cli knows about providers. The shared layer accepts an extraction draft, original text and an active catalog. Spring's HTTP client lets us record the exact payload at the adapter boundary.

**Tech stack** — Java 21, Spring Boot 3, Jackson, JUnit, Spring Test. React 19 and TypeScript have a separate package boundary.

## Global constraints

Use the unchanged catalog and schemas. No document branches or hardcoded field IDs in production. Never read answers at runtime. Make no live model calls, use only dummy credentials in tests. All tests must run offline with dependencies installed. The root Maven wrapper must work with Java 21. Keep reviewer notes and local state out of implementation commits.

### Task 1 — P1.1 build and source discovery

Create root `pom.xml`, `mvnw`, `.mvn/wrapper/maven-wrapper.properties`, `.gitattributes`, module POMs for `intake-core`, `intake-cli`, `intake-api`. Use Java 21, Spring Boot 3.5.11 if available, Jackson databind for core, starter-web for API, starter and spring-web for CLI, starter-test for tests. Set LF for scripts and preserve text document bytes. Use the unmodified Apache 3.3.4 only-script wrapper with Maven 3.9.12. No local absolute paths in the repository. The controller handles the UI build boundary and user documentation independently.

- [x] In `intake-core/src/test/java/com/theragenx/intake/core/SourceDocumentTest.java`, test nested text/PDF pairs, PDF only, duplicate stems across directories, Unicode and CRLF. Verify sorted IDs. Expect discovery of 12 inputs for the supplied corpus, one without text.
- [x] Run `./mvnw -o test` under JDK 21 and verify the missing production type causes failure. In `intake-core/src/main/java/com/theragenx/intake/core/SourceDocument.java` implement the contract below. Skip unrelated files, reject ambiguous inputs and preserve raw UTF-8 text. PDF-only inputs must be distinguishable by Optional.empty().
- [x] Run `./mvnw -o test` for all modules. Commit just the build and discovery files.

```java
record SourceDocument(String id, Optional<String> text) {
    // public static List<SourceDocument> discover(Path root) throws IOException
}
// assertEquals("🧪\r\n", SourceDocument.discover(root).getFirst().text().orElseThrow());
```

### Task 2 — P1.2 catalog and grounded output

Place production classes in `intake-core/src/main/java/com/theragenx/intake/core/` and corresponding JUnit tests in `intake-core/src/test/java/com/theragenx/intake/core/`. Create Catalog.java, EvidenceResolver.java, CaseAssembler.java and focused helpers as needed. Jackson JsonNode is the interchange type. See the updated spec for the draft and output formats.

- [x] First write failing tests for loading a modified catalog, seven types, strict scalar conversion, options, nonempty multi-select with exclusive none, ranges, patterns, actual ISO dates, lists and explicit empty lists. Run `./mvnw -o -pl intake-core test` before implementing. Expose catalog data to prompt generation via Catalog.json(). Use catalog order for results.
- [x] Test and implement quote resolution to exact original slices with Unicode code point spans, normalized case and whitespace, unique context, repeated and short quotes. Withhold unresolved matches. Require support for extracted values and cap derived confidence at medium.
- [x] Test and implement complete projection to schema/extraction.schema.json using the contracts below. Exercise changes to catalog version, missing, duplicate, removed and invalid fields, conflict, paired numeric value and unit, ambiguity, multiple patients, missing case elements, failed processing, PDF-only inputs and citation recovery from a removed field in the original draft. Validate the supplied example as a contract. Verify JSON with the supplied checker where possible, without answer-dependent production paths.
- [x] Verify the core suite and commit the tested core classes.

```java
// Catalog.parse(JsonNode root) -> Catalog
// catalog.json() -> JsonNode
// CaseAssembler.assemble(SourceDocument source, Catalog catalog, JsonNode draft, String model) -> JsonNode
// assertEquals("unknown", result.at("/cases/0/fields/new_field/status").asText());
```

### Task 3 — P1.3 Claude API recording boundary

Work in `intake-cli/src/{main,test}/java/com/theragenx/intake/cli/`. Create ExtractionRequest.java, ModelProvider.java, ClaudeProvider.java, RecordingStore.java and tests. Use the spec's fixed draft shape, Catalog.json() from Task 2 and an environment-only API key in live mode. Exercise the adapter with Spring RestClient and MockRestServiceServer. Verify a real local HTTP exchange where binding is permitted.

- [x] Write a schema test with 30 unique fields spanning all types and assert every property is required, no unions, and IDs come from the catalog. Run `./mvnw -o -pl intake-cli -am test` to see failures before implementation. Generate a whole-document prompt with separate untrusted text, guidance and rules. Keep tools disabled.
- [x] Test the exact serialized POST body and raw responses using dummy credentials and temporary files. Compare against independent stub observations. Exercise transient 429 then success, timeouts, transport drops, daily exhaustion, refusal, truncation, malformed responses, secret redaction and request budgets. Use injectable delays for deterministic tests. Ensure credential headers are never stored. Parse only after recording. Keep records addressable by operation, source ID, source digest and attempt, independent of catalog changes.
- [x] Implement a provider interface and configurable model, URL and key. Return the selected draft as JsonNode for CaseAssembler. Verify a complete synthetic request through the stub to a grounded case, without a live call. Run `./mvnw -o test` and commit.

```java
// ModelProvider.extract(SourceDocument source, Catalog catalog) -> JsonNode
// assertEquals(observedRequestBody, fixture.path("request").asText());
// assertFalse(fixture.toString().contains(dummyKey));
```

## Boundary

Stop before live recordings, calibration and batch replay (P1.4). The REST review workflow and React screens belong to P1.5 onward. Preserve a clear path to those stages and report tests at each handoff.
