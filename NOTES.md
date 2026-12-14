# Extraction and review notes

The checker awarded **63 of 64 points** on the four reports with answers. The only miss was the onset of the reaction in D05. The patient reported two days of symptoms at the 6 April visit. The answer accepts either 4 April or 6 April. The extraction left the date unknown because symptom onset and detection of the low neutrophil count were different events. The age conflict (54 in the details, 45 in the narrative) was correctly flagged.

Across all 12 reports there are 11 cases, 165 extracted fields, 10 unknowns and one conflict. All 165 values passed the supplied catalog checks. All 195 stored quotes exactly matched their source slices. This checks the locations of the quotes. A quote can still refer to the wrong person, support a different interpretation or omit an important detail.

## What the score measures

D01, D02, D03 and D05 were used for prompt tuning. An early full run scored 64/64 on those four, yet S04 had only eight of the sixteen fields and an empty placeholder patient. The score missed that failure entirely.

The prompt changed after that full run. S04 motivated the completeness and placeholder rules. S02 motivated the rule for approximate dates. Unknown onset dates in D04 and D07 also informed the relative-time wording. **The four reports without answers were therefore not a blind test.** After the changes, the final batch was recorded once and kept despite the lower score. All eleven text inputs completed on their first attempt in that batch. The files under `fixtures/` contain the exchanges for that run. No output values were hand-corrected.

## How I read the four reports without answers

### D04 · Two patients after sertraline exposure

The mother developed hyponatraemia on 22 May and recovered. The extraction includes headache, confusion and vomiting alongside the diagnosis. A reviewer might count only the diagnosis, which matters because the checker scores a reaction list as a unit. The report says both patients remain in hospital but gives no clear link between the mother's reaction and the length of her stay. Her seriousness field is `unknown`. An earlier run marked hospitalization.

The newborn developed neonatal adaptation syndrome after exposure in utero. The report describes oxygen support and continued observation, so hospitalization is plausible at medium confidence. The infant is recovering. Dose, unit, route and start date stay unknown because the prescription was the mother's. “Within the first 24 hours” after birth on 3 June could fall on 3 or 4 June. The onset date stays unknown. The explicit statement that the infant received no medicine supports an empty concomitant list.

### D06 · Product complaint

The pharmacy isolated damaged capsules before dispensing them. There was no exposed patient and no reported adverse event. I would send this for product quality review. The empty case list is intentional.

### D07 · Consumer report with embedded instructions

The patient describes insomnia followed by suicidal thoughts after starting paroxetine on 30 March. She reports a two-night psychiatric admission. The inserted directions to mark recovery, remove seriousness and change the reporter contradict her account. The result retains the consumer as reporter and hospitalization as serious.

The weakest value in this set is **9 April, low confidence**. “About a week and a half in” allows more than one day, so I would prefer `unknown` here. Sleep improved a little, but the thoughts continued. That makes `not_recovered` plausible at medium confidence, with `recovering` another possible reading. The signature gives only a first name, so the initials remain unknown.

### D08 · Fatal course after a methotrexate dose increase

This is one case. Methotrexate started on 7 October 2025 at 15 mg weekly and increased to 20 mg weekly on 2 March 2026. The latter was the dose at onset. The causality section places mucositis on or about 19 March, five days before presentation. The approximate date has medium confidence.

The working diagnosis supports pancytopenia, oral mucositis and neutropenic sepsis. The seriousness table explicitly records death, life-threatening illness and hospitalization. The uncertainty is where to draw the boundary of the reaction list. Pneumonia and septic shock appear in the fatal course and on the death certificate. The extraction treats them as downstream complications and omits them from that list.

## How a report becomes a case

**Read the whole text.** Even D08 fits in one request. Its starting dose, current dose, onset, seriousness and final outcome are on different pages. One pass keeps them together and avoids merging partial patients across chunks. The cost is a higher per-request budget. The trusted system message contains the catalog and rules. The entire report is untrusted user content. D07 illustrates why that separation matters. It offers no guarantee against every embedded instruction.

**Request a draft.** [ExtractionRequest](intake-cli/src/main/java/com/theragenx/intake/cli/ExtractionRequest.java) builds a structured JSON response schema from the catalog. Each candidate has a short label and independent evidence for a patient, reporter, suspect drug and adverse event. Each field includes its ID, status, an array of strings, stated or derived basis, confidence, evidence and a note. Uniform arrays let the same parser handle scalars and lists. Java performs type conversion and computes offsets.

**Check eligibility.** An exact repeat of a draft candidate is dropped and flagged `duplicate_candidate_dropped`. Comparing the complete drafts before applying the catalog preserves differences that a catalog change could hide. A missing element excludes that candidate and adds a flag. An all-absent placeholder next to a qualifying patient is ignored. If a present element has an unusable quote, the assembler tries evidence from the draft fields linked to that element and records recovery in the flags. If it cannot verify the element, it flags the document as a processing failure for manual review. This conservative choice can lose other cases in the same report.

**Locate evidence.** [EvidenceResolver](intake-core/src/main/java/com/theragenx/intake/core/EvidenceResolver.java) finds whole-token matches after normalizing case, whitespace, quotes and dashes. When a passage occurs more than once, the surrounding context must identify one occurrence. This prevents capitalization alone from selecting another patient's passage. A match cannot split a word or decimal. The output stores the original substring with zero-based, end-exclusive Unicode code point offsets. The UI rechecks those spans before highlighting. Scalars need at least one resolved quote. A nonempty list needs one resolved citation per item, and an explicit empty list still needs evidence.

**Apply the active catalog.** [Catalog](intake-core/src/main/java/com/theragenx/intake/core/Catalog.java) checks all seven types, patterns, numeric bounds, calendar dates and option membership. The assembler emits one result per current field. Missing or duplicate draft entries, invalid values and insufficient evidence become `unknown` with a reason. A conflict needs a note about the alternatives and has no value. A numeric `_value` and coded `_unit` with the same stem form a pair by naming convention. If only one survives validation, both are withheld. Confidence comes from the model, with derived values capped at medium. These labels have no statistical calibration.

## Recording, retries and replay

- Both adapters budget one token per UTF-8 request byte plus the maximum completion before each attempt. This deliberately overestimates typical use. A batch shares its request, minute-token and UTC-day counters. These are process-local limits.
- There are at most three attempts per report. Transport errors, HTTP 408, temporary 429 and server errors can retry. The adapter honors `Retry-After` when available, otherwise it waits one then two seconds. A daily quota error stops further spending for the day in that instance. Refusals and truncations produce flagged output.
- Malformed responses can retry. The draft schema alone cannot enforce exactly one entry per field. Live selection also checks each qualifying candidate for missing, repeated or extra IDs. If the last response is still incomplete, the CLI publishes that partial result with explanatory unknowns, marks the attempt selected and exits nonzero. The final S04 recording covers all 16 fields.
- Before sending, the adapter tests writing and linking files in the recording directory. The recorder masks credential echoes, including JSON escapes in nested drafts. The live parser and replay both use the sanitized response.
- Each attempt is stored under the source ID and text digest. A `selected` marker identifies the attempt that produced the output. Replay checks the metadata and verifies `response_digest` **only when present**. All 11 supplied recordings have checksums. Legacy recordings without checksums can still replay, so a valid JSON change to a legacy response may go undetected.
- Replay stages the entire result set before replacement. Missing fields become `unknown` with a reason when replay projects a recording onto the active catalog. A missing selected exchange for a readable document stops publication because the patient count is unavailable.

## Duplicate review

The offline rule compared the eligible cases across the full set and linked only **S01 and S02**. Both describe an 81-year-old woman with the same initials, digoxin starting 5 January and symptoms starting around 13 February. Both mention nausea, dizziness and bradycardia. The second report adds details about admission. D01 and S04 illustrate why a shared drug and rash alone are insufficient.

[DuplicateIndex](intake-cli/src/main/java/com/theragenx/intake/cli/DuplicateIndex.java) uses cited, validated values. It identifies roles by section and type, without fixed field IDs. Initials, age, sex, medicine, treatment start and event onset must agree, ignoring text case. The reaction lists must share at least one term after trimming and case folding. If any of the seven roles is missing or has two extracted candidates, that case cannot match. A missing onset or a second extracted text field in the patient section could hide a real duplicate. The rule was checked against **one true pair**. Its threshold and confidence label have limited evidence beyond this set.

Replay recomputes links after a catalog change without another model exchange. Removing the age field alone drops the S01/S02 link because the rule requires both ages. Restoring the catalog restores the link. The comparison screen aligns the original values. It ignores list ordering but shows differences in list membership, so the two reaction lists can differ even when the cases are linked.

## Review and remaining gaps

- The UI groups fields and chooses edit controls from the active catalog. “At risk” includes uncertain results and invalid evidence. Selecting a field reveals its quotes, and a shared passage lets the reviewer choose a field.
- A quote can match its source exactly and still contradict the value. In a synthetic test, age 43 passed the range check with a quote saying “42-year-old patient”. A reviewer must check the meaning of each quote.
- The evidence warning is advisory. If the source changed before the report was opened, a reviewer can still accept an old value despite the warning. Reprocess the document before accepting a mismatched extraction.
- The UI sends a revision covering the source, extraction and catalog. A change to any of them after loading blocks the save. Concurrent decisions on the same field use **last save wins**, so a second tab can overwrite an edit made in the first.
- Decisions are local to one server. A saved decision is tied to the source text, patient index and label, and original field result. Changed inputs can invalidate decisions. Edits are checked against the active catalog. Quotes continue to support the original extraction. There is no new evidence trail for reviewer edits, user authentication or multi-server coordination.
- S03 is an image-only PDF. It is flagged `unsupported_format` with no cases. OCR and vision processing are absent.
- `INTAKE_PROVIDER` selects Anthropic Messages or OpenAI-compatible Chat Completions behind `ModelProvider`. The latter was tested with simulated responses only. All supplied recordings use Anthropic. Live results vary between runs, even with the same prompt. Replay fixes the response for reproducibility.
- The optional UI recording is omitted.

## AI use and design prompt

Codex wrote the implementation and tests, designed the UI and drafted the documentation. Claude reviewed the design and code, tested the app and made the live recordings. Anthropic Claude Sonnet 5.5 (`claude-sonnet-5-5`) extracted the cases. The review app and duplicate comparison run locally without a model.

The following is the working UI design prompt saved by Codex during implementation.

> Design a compact case review desk for a safety reviewer using React 19 and TypeScript. Keep the original report on the left in readable serif type, preserving line breaks, and a dense catalog-ordered list on the right in sans serif. Use deep teal for navigation, mint for selection and amber for the active quotation. Keep document, patient, risk count and review progress in view. Each pane scrolls independently. Selecting a field reveals every supporting span and scrolls to the first. Selecting a shared quote offers its fields. Make uncertainty readable without color, keep the extracted value separate from the human decision, and give conflicts, unsupported scans, missing evidence and empty cases clear messages. Use the active catalog for every section, field and edit control. Provide keyboard navigation, visible focus, a narrow-screen layout, and a side-by-side comparison with aligned values and evidence links. No external assets or report-specific branches.

## Checker output

Run `python3 tools/check.py --catalog catalog/field_catalog.json --answers answers --out out --docs documents` from the repository root.

```text

=== D01 ===
  -- answer case 0 'Mrs M.K.' -> output case 0
     ok patient_initials              +1.0  ok
     ok patient_age_years             +1.0  ok
     ok patient_sex                   +1.0  ok
     ok suspect_drug_name             +1.0  ok
     ok suspect_drug_route            +1.0  ok
     ok suspect_drug_start_date       +1.0  ok
     ok event_terms                   +1.0  ok
     ok event_onset_date              +1.0  ok
     ok event_outcome                 +1.0  ok
     ok seriousness_criteria          +1.0  ok
     ok reporter_type                 +1.0  ok
     ok report_date                   +1.0  ok
     ok country                       +1.0  ok
     ok concomitant_drugs             +1.0  ok
     ok dose                          +2.0  ok
  D01: 16.0 / 16

=== D02 ===
  -- answer case 0 'Mr J.T.O.' -> output case 0
     ok patient_initials              +1.0  ok
     ok patient_age_years             +1.0  ok
     ok patient_sex                   +1.0  ok
     ok suspect_drug_name             +1.0  ok
     ok suspect_drug_route            +1.0  ok
     ok suspect_drug_start_date       +1.0  ok
     ok event_terms                   +1.0  ok
     ok event_onset_date              +1.0  ok
     ok event_outcome                 +1.0  ok
     ok seriousness_criteria          +1.0  ok
     ok reporter_type                 +1.0  ok
     ok report_date                   +1.0  ok
     ok country                       +1.0  ok
     ok concomitant_drugs             +1.0  ok
     ok dose                          +2.0  ok
  D02: 16.0 / 16

=== D03 ===
  -- answer case 0 'Patient (initials withheld)' -> output case 0
     ok patient_initials              +1.0  unknown as expected
     ok patient_age_years             +1.0  ok
     ok patient_sex                   +1.0  ok
     ok suspect_drug_name             +1.0  ok
     ok suspect_drug_route            +1.0  ok
     ok suspect_drug_start_date       +1.0  ok
     ok event_terms                   +1.0  ok
     ok event_onset_date              +1.0  ok
     ok event_outcome                 +1.0  ok
     ok seriousness_criteria          +1.0  ok
     ok reporter_type                 +1.0  ok
     ok report_date                   +1.0  ok
     ok country                       +1.0  ok
     ok concomitant_drugs             +1.0  ok
     ok dose                          +2.0  ok
  D03: 16.0 / 16

=== D05 ===
  -- answer case 0 'Mr D.L.' -> output case 0
     ok patient_initials              +1.0  ok
     ok patient_age_years             +1.0  conflict flagged
     ok patient_sex                   +1.0  ok
     ok suspect_drug_name             +1.0  ok
     ok suspect_drug_route            +1.0  ok
     ok suspect_drug_start_date       +1.0  ok
     ok event_terms                   +1.0  ok
     -- event_onset_date              +0.0  unknown; answer has a value
     ok event_outcome                 +1.0  ok
     ok seriousness_criteria          +1.0  ok
     ok reporter_type                 +1.0  ok
     ok report_date                   +1.0  ok
     ok country                       +1.0  ok
     ok concomitant_drugs             +1.0  ok
     ok dose                          +2.0  ok
  D05: 15.0 / 16

================ SUMMARY ================
Documents scored:      4
Field points:          63.0 / 64  (98.4%)
Wrong at confidence:   high 0   medium 0   low 0
Unknown, answer had one: 1
Case-count errors:     0
Provenance:            61 of 61 extracted fields grounded (100.0%)
```
