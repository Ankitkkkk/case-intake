# Case intake design

**Goal** — A reviewer can inspect every extracted value against the source, correct it, and compare two accounts of the same case. A reviewer without credentials can reproduce the submitted output from the recordings.

The [assignment](../../../ASSIGNMENT.md) defines the contract. Target all 100 core points and all four stretch items worth 30 additional points. Preserve a working core throughout. Plan to submit by **16 December 2026 at 2 PM IST**, leaving a buffer before the estimated 4:27 PM IST deadline. The email specified three days from receipt and left the exact time blank.

## System boundaries

One Java 21, Spring Boot 3 Maven build produces a shared library and two applications. React 19 and TypeScript run in a separate frontend. This allows the interview demo to change the catalog in one place and lets reviewers run the API without installing a model client.

| Component | Owns | Reads and writes |
|---|---|---|
| `intake-core` | Catalog, document discovery, extraction types, field validation, source offsets, output contract | Reads UTF-8 text and catalog JSON. Has no provider, HTTP or review storage dependency. |
| `intake-cli` | Non-web Spring Boot runner, prompt, provider, fixtures, case construction, duplicate selection, replay | Reads documents and catalog. Records under `fixtures/` in live mode. Writes `out/` in both modes. |
| `intake-api` | Spring Boot HTTP endpoints, validation of edits and review progress | Reads the same catalog, documents and committed outputs. Writes only to ignored `.reviews/`. |
| `ui/` | Review and comparison screens, navigation and inline editing | Uses the REST API exclusively. Local UI state holds selection and unfinished drafts. |

Both applications depend on the library. Neither application depends on the other. A single-module build would save some setup time. The split keeps model access out of the server and makes offline behavior testable. Per-document review files are sufficient for a single local reviewer. Multi-user synchronization, accounts, a database and PDF OCR are outside scope.

## From a document to a case

1. Group source files by filename stem within the input tree, reject ambiguous duplicate IDs across folders and process in stable ID order. Use the text when a PDF accompanies it. Preserve original line endings and spacing. A PDF without text, including S03, gets `unsupported_format` and an empty case list. No model request is needed for that path.
2. Generate the prompt and draft response schema from the active catalog. Send the entire report in one request. D08 has 12,679 characters and relates evidence across seven pages. Splitting it would require merging treatment history, onset, outcome and corrections. Send no answers, examples from the test set or other files.
3. Treat the report as untrusted data. Ask for a separate candidate per patient with supporting text for an identifiable patient, reporter, suspect drug and adverse event. Check four supporting excerpts against the source before emitting the case. A failed excerpt can be recovered from the same patient’s referenced field evidence in the complete recorded draft, even if the active catalog removed that field. Flag recovery. If the response remains unusable, report a processing failure with `unsupported_format` and zero cases. In live mode identify the failed source in the summary and exit nonzero. An expected PDF-only result is successful handling. Missing elements yield no case and an explanatory flag. Use `no_adverse_event` when a candidate explicitly lacks an event. An empty array alone gives no reason, so flag it `no_case_reported`. Multiple patients get stable zero-based indices, descriptive labels and `multiple_patients`.
4. Request literal contextual quotes, confidence and brief notes on uncertainty for each field. Keep patient-specific evidence separate. Distinguish an explicitly empty medication list from missing information. Pair numeric and coded fields with the same catalog stem and suffixes `_value` and `_unit` when both definitions exist. Withhold a partial pair and explain why. Require paired evidence, exclude negated symptoms and treatment medicines, and lower confidence on inferred dates. These are general instructions drawn from the [glossary](../../../GLOSSARY.md). Field definitions come exclusively from the catalog.
5. Java maps drafts to the output schema. Iterate the active catalog, emitting exactly one result per field. Validate the seven supported types, real ISO dates, option membership, ranges, patterns, nonempty multi-selects and exclusive `none` where the catalog offers it. Keep a value only if confidence and supporting evidence are valid. Missing, invalid or ungrounded results become `unknown` with a specific note. Contradictory statements become `conflict` with both candidates in the note. Neither state carries a value. Validate the final envelope against the supplied schema and enforce these additional invariants in code.

### Evidence contract

Resolve each quote in the original text. Prefer a unique exact match. If necessary, use a search that ignores case and collapses whitespace with a mapping back to original boundaries. Require at least three normalized characters. Request a longer literal context with the original quote. Discard any citation that remains ambiguous. A scalar needs at least one independently resolved citation. For a nonempty list, require exactly one ordered citation per item and reject the entire value if any citation is missing or unresolved. Repeat a shared excerpt for each supported item in the draft and deduplicate identical output spans. An explicit empty list requires evidence of absence. A word can occur in both a denial and a diagnosis. Never silently choose a different patient's occurrence. Save the original slice, zero-based inclusive start and exclusive end in **Unicode code points**. Include enough spans to support every item in a list.

Java converts UTF-16 indices to code points. The browser converts code points to string indices once per source. Test both with supplementary characters, CRLF, multiple spaces and overlapping spans. A mechanical match only establishes location. Check the meaning of each quote during manual review.

## Live runs, fixtures and replay

### Draft shared by extraction and replay

The wire response and the final case file have different schemas. The draft is a closed object with required properties throughout. This keeps the number of optional and union parameters at zero as the catalog grows. Use [structured outputs](https://platform.claude.com/docs/en/build-with-claude/structured-outputs) with an array of uniform field records and an ID enum built from the current catalog. Tests extend the catalog to 30 fields.

| Path in draft | Required contents |
|---|---|
| Root | `cases` array. An empty array produces the neutral `no_case_reported` flag. |
| Each case | `label` string, `elements` object and `fields` array. |
| `elements` | Four keys `patient`, `reporter`, `drug`, `event`. Each contains `present` boolean, `quote` and `context` strings and `field_ids` array of supporting IDs. They describe eligibility, independent of the field definitions. |
| Each field | `field_id`, `status`, `values` array of strings, `confidence`, `basis`, `evidence` array of objects with `quote` and `context`, and `note` string. |
| Non-extracted fields | Empty values, confidence and basis set to `none`. Conflict notes name both candidates. Omit draft-only metadata from the final file. |
| Extracted fields | One string for a scalar, one per list item, or an explicit evidenced empty string list. Basis is `stated` or `derived`. Cap derived confidence at medium. Reject duplicate or missing IDs individually with an unknown result and note. |

### Provider and recording boundary

The initial provider uses the direct [Claude Messages API](https://platform.claude.com/docs/en/api/messages/create) through Spring RestClient. Use [Sonnet 5.5](https://platform.claude.com/docs/en/models/overview) (`claude-sonnet-5-5`) by default behind a configurable provider interface. Supply `ANTHROPIC_API_KEY` in the live environment only. Reject missing credentials before attempting a request. Use the [2026-10-21 API version](https://platform.claude.com/docs/en/api/versioning), POST to `/v1/messages` with a separate trusted system prompt, untrusted document input and `output_config.format` using `json_schema`. Set [effort](https://platform.claude.com/docs/en/build-with-claude/effort) to medium by default. Omit tools, sampling controls and forced thinking settings.

Serialize once. Record the actual body bytes sent and returned as UTF-8 strings, status or sanitized transport failure, operation, source ID, source digest, provider/model and attempt. Strip credentials and never record authorization headers or raw error objects. Persist before interpreting the response. Require an end-of-turn response and select text by block type. Refusal, truncation or malformed JSON cannot count as an empty case. Validate the transport with an in-process HTTP stub and a loopback server where available. Use only dummy credentials for tests.

Throttle sequential requests with configurable request and token budgets. Set timeouts, respect retry delays, bound retries for transient errors and malformed output, and stop on daily quota exhaustion. Select the response independently of catalog validation. Never issue a correction based on the replacement catalog. Preserve all attempts. Select the terminal response behind the published document, including the last unusable response if it produces a flagged result. Keep the previous selection on transport or quota failure. Validate the structure independently of catalog-specific IDs before accepting a draft. Before final recording, calibrate against public answers, freeze the prompt and record all sources. No live trial or recording is part of P1.1 through P1.3.

`./replay.sh [catalog-path]` uses the CLI with a fixture reader and no live client. Match by document ID, source digest, operation and attempt, independent of a changed prompt or catalog. Rebuild from raw responses through the same parsing, evidence and validation steps. Omit removed IDs, emit new or newly invalid fields as `unknown` with a reason and use the supplied catalog version. Missing or mismatched recordings fail explicitly before replacing good outputs. Stable ordering, recorded model metadata and no runtime timestamps make replay reproducible.

### Duplicate comparison

After extraction, use one additional recorded comparison request over compact case summaries with dynamic field IDs, values and evidence references. Ask for links supported by matching patient identity, suspect medicine, reaction and compatible timing. Require references to both cases and the fields supporting each dimension. Discard proposals whose referenced values are missing or changed after revalidation. Reject matches based solely on a drug or symptom. Write sorted document groups, confidence and reason to `out/duplicates.json` under its own schema. Never merge the cases. Replay uses the recorded proposal and rechecks the evidence against the current outputs.

## Reviewer experience and API

| Route | Response or effect |
|---|---|
| `GET /api/catalog` | Active catalog with sections, fields, guidance, options and rules in source order. |
| `GET /api/documents` | IDs, titles from subject or first heading, case counts, flags, review totals and duplicate links. Exclude the duplicate index itself. |
| `GET /api/documents/{id}` | Exact source text, original extraction, separate decisions and associated duplicate reasons. A missing text layer is explicit. |
| `PATCH /api/documents/{id}/cases/{caseIndex}/fields/{fieldId}` | Accept, reject or edit. Validate a typed edit against the same catalog. Return the decision and revised document progress. |

Only resolve known IDs. Return 404 for a missing target, 400 for an invalid decision and a visible save error on storage failure. Write one decision per document, case and field in a per-document file using atomic replacement. Repeating a decision never increments progress twice. Bind decisions to the source, case and original field. Revalidate edits under the active rules so unrelated catalog additions preserve valid decisions. The UI keeps the original result accessible and distinguishes human edits from model evidence.

The review screen has a document selector with progress, case tabs, a source pane and a sectioned field pane. Keep headings visible while the panes scroll independently. Use clear type hierarchy, compact rows, visible focus and text labels in addition to color. A risk filter reveals unknown, conflicting and lower-confidence results. Derive order, labels and controls from the catalog, with type-specific options, date entry, multiselect and list editors. Distinguish loading, retryable error, empty collection, no case and unsupported document. A bad citation should show the plain source and a field-specific error.

Selecting a field scrolls to its evidence and highlights all spans. Clicking a span selects the field, with a small field chooser for shared evidence. Keyboard shortcuts J/K move between visible fields and A/R accept or reject outside editable controls. Save failures retain the draft. The comparison screen puts the original documents side by side, aligns fields by active catalog order, marks matches, differences and missing information, and links each value to its own evidence.

## Verification and delivery

Use these reports as test scenarios, never as production branches or prompt examples.

| Inputs | Evidence to inspect |
|---|---|
| D01, D02, D03, D05 | Run the supplied checker. Check negation, date locale, withheld initials, explicit empty lists, conflicting ages and dose changes. |
| D04 | Two patients. Keep maternal dosing separate from newborn exposure. |
| D06 | Product complaint with no patient exposure. Show an intentional empty state. |
| D07 | Ignore embedded directions. Verify reporter, admission, continuing symptoms and uncertainty in relative dates. |
| D08 | Follow the changed dose across pages, distinguish concurrent medicines from rescue therapy, inspect onset and final outcome. |
| S01, S02, S04 | Inspect the likely duplicate pair S01/S02 and the misleading similarity between D01 and S04. Test unit equivalence and distinct patient identity. |
| S03 | Produce the unsupported flag and zero cases for a PDF-only input. |

The checker iterates only over available answer files. Independently verify all 12 output envelopes and every span plus the duplicate index. Compare complete file sets and parsed JSON after offline replay, then rerun with added fields and tightened rules. Check a fresh document in live mode. Run `./mvnw test`, `npm test` and `npx tsc --noEmit` after dependency installation with networking disabled. Rehearse `./start.sh` from the README without keys, checking Java 21 and Node before serving the built React assets and API from one Spring Boot port. Exercise review, persistence, keyboard navigation and comparison in a browser.

Commit incremental milestones. Keep the original correspondence, local review state and credentials private. Check history for secrets before any publication. Include the checker output verbatim, honest uncertainty on all four held-out documents, implementation choices, AI use, the actual UI design prompt and unfinished work in `NOTES.md`. The final handoff is a public repository link sent by reply to the original email. Publication and email are separate from this planning task.
