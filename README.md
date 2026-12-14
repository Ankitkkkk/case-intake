# Case intake

Review the 12 supplied reports in a local React 19 app served by Spring Boot 3. The committed results come from 11 recorded Anthropic Claude Messages exchanges with `claude-sonnet-5-5` and one PDF-only report handled locally. The app, replay and tests need no API key.

## Start the app

Use JDK 21, Node.js 20 or later, npm and a POSIX shell. Set `JAVA_HOME` to the JDK directory. From the repository root on a fresh machine, run one command.

```sh
./start.sh --install
```

This downloads build dependencies, bundles the UI and starts the server. Open [the report list](http://127.0.0.1:8080). The API reads the published files in [out/](out/) directly. Stop with Ctrl+C.

For repeat starts, run **`./start.sh`**. It builds offline using the Maven and npm caches. `INTAKE_OFFLINE=1` disables the launcher's install option. Use `SERVER_PORT=8090 ./start.sh` if port 8080 is busy.

### Try a review

- Open [D04](http://127.0.0.1:8080/#report/D04) and switch between the mother and the infant. Choose a field to highlight its quotes. Select an underlined passage to go back to its field. A shared quote offers a choice.
- On [D05](http://127.0.0.1:8080/#report/D05), choose **At risk** to see the conflicting ages and the unknown onset date. The filter also includes medium or low confidence and evidence that fails the source check.
- Use **J** and **K** for next and previous, **A** to accept and **R** to reject. Shortcuts leave text and selection controls alone. **Edit** opens a control for that catalog type. **Save edit** keeps the original and its evidence visible. **Clear** removes a decision.
- Review progress counts each decided field once across all patients in the report. Decisions survive a reload in `.reviews/decisions/`. They stay separate from `out/`.
- [Compare S01 and S02](http://127.0.0.1:8080/#compare/S01/S02) and select a row to see both sources. The grid compares original extractions. **Compare with…** also works for unrelated reports.
- [D06](http://127.0.0.1:8080/#report/D06) has no qualifying case. [S03](http://127.0.0.1:8080/#report/S03) needs manual review of the original scan.

## Rebuild the results offline

After the initial setup, run the following from the root. For a CLI-only machine, `./mvnw package` once with dependency access is sufficient preparation.

```sh
./replay.sh
python3 tools/check.py --catalog catalog/field_catalog.json --answers answers --out out --docs documents
```

Replay reads the selected recorded response for each document ID and SHA-256 of its UTF-8 text. It rechecks the evidence and catalog, validates each extraction and rebuilds [duplicates.json](out/duplicates.json). It makes no model calls. [NOTES.md](NOTES.md) includes the checker output, uncertainties and design choices.

**Reserve `out/` for generated JSON.** Replay stages all 12 reports and the duplicate index, then replaces the directory. A missing selection, damaged response or schema failure stops publication. Replay preserves `.DS_Store` and regenerates empty or truncated JSON files when their replacements are ready. Other files must match the expected output names and schemas. If replay refuses a file, inspect the named file and move it out of the directory before retrying.

To try a modified catalog, stop the server and use the same path for both commands.

```sh
./replay.sh path/to/catalog.json
INTAKE_CATALOG=path/to/catalog.json ./start.sh
```

New fields and values that fail the new rules become `unknown` with a reason. Removed fields disappear. Run `./replay.sh` and restart with `./start.sh` to restore the supplied catalog and outputs. The API loads matching documents and outputs from `INTAKE_DOCUMENTS` (default `documents`) and `INTAKE_OUT` (default `out`). Set `INTAKE_REVIEWS` to isolate another review session.

## Run with a key

**Live mode sends report text and the catalog to the selected provider and can incur charges.** For the default Anthropic adapter, set `ANTHROPIC_API_KEY` in the process environment using your secret manager. Keep credentials out of the repository and the command line. The example writes to separate, ignored directories to preserve the supplied run.

```sh
./mvnw -pl intake-cli -am package
INTAKE_FIXTURES=.reviews/live/fixtures \
  "$JAVA_HOME/bin/java" -jar intake-cli/target/intake-cli-0.1.0-SNAPSHOT.jar \
  --batch --live --documents=documents --catalog=catalog/field_catalog.json \
  --out=.reviews/live/out
```

For a single report replace `--batch` with `--id=D01`. Only batch and replay rebuild the duplicate index. For another input directory, change `--documents`. The CLI walks subdirectories in document ID order, using the filename stem as ID. A `.txt` file takes precedence over its sibling PDF. A PDF alone or an unreadable text file gets `unsupported_format` and no cases without a request. The additional `unreadable_text` flag means you should check file permissions and UTF-8 encoding.

The default paths are `documents/`, `catalog/field_catalog.json`, `fixtures/` and `out/`. `INTAKE_FIXTURES` changes the recording directory for live runs and replay. To replay the isolated example, use the packaged CLI.

```sh
INTAKE_FIXTURES=.reviews/live/fixtures \
  "$JAVA_HOME/bin/java" -jar intake-cli/target/intake-cli-0.1.0-SNAPSHOT.jar \
  --replay --out=.reviews/live/out
```

Recordings include report text, request and response bodies or a sanitized transport error. Authentication headers are excluded. Each text has numbered attempts and a `selected` marker under `extract/<id>/<sha256>/`. Use a local filesystem supporting hard links and atomic moves. Before each request, including retries, the CLI tests writing and linking a temporary file in the recording directory. Storage failures after a request starts can still prevent recording.

The CLI tries at most three times per report. A persistent coverage failure saves the last partial output and reports failure. A refusal, truncation or unusable draft produces a flagged result. A transport or authentication failure leaves the previous report in place. A batch continues, lists failed IDs and exits nonzero if any failed. Check that status before using the results.

### Live settings

| `INTAKE_PROVIDER` | Credential | Model | Base URL override |
| --- | --- | --- | --- |
| `anthropic` (default) | `ANTHROPIC_API_KEY` | `claude-sonnet-5-5` or `--model=ID` | `ANTHROPIC_BASE_URL` |
| `openai` | `OPENAI_API_KEY` | Supply `--model=ID` | `OPENAI_BASE_URL` (include the API version path) |

To switch, set `INTAKE_PROVIDER=openai` and `OPENAI_API_KEY` in the environment and add `--model=ID` to the batch command. Choose a Chat Completions endpoint and model that accept strict JSON schema output and `max_completion_tokens`. The adapter posts to `/chat/completions` relative to the base URL, which defaults to `https://api.openai.com/v1`. Only use trusted endpoints because they receive the credential and report.

Replay chooses the response format from each recording independently of the current environment. Rate limits apply within one provider instance shared by the batch. Starting another process resets the counters.

| Environment variable | Default | Meaning |
| --- | --- | --- |
| `INTAKE_EFFORT` | `medium` | Anthropic model effort |
| `INTAKE_MAX_TOKENS` | 32000 | Maximum completion per attempt |
| `INTAKE_READ_TIMEOUT_SECONDS` | 600 | Response timeout |
| `INTAKE_REQUESTS_PER_MINUTE` | 30 | Includes retries |
| `INTAKE_TOKENS_PER_MINUTE` | 200000 | Estimated tokens per minute |
| `INTAKE_TOKENS_PER_DAY` | 2000000 | Estimated tokens per UTC day |

## Local API

| Request | Result |
| --- | --- |
| `GET /api/catalog` | Active sections, fields, guidance, options and rules |
| `GET /api/documents` | Published IDs, titles, case counts, flags, progress and possible duplicates |
| `GET /api/documents/{id}` | Source text, text availability, extraction, decisions, matching groups and `reviewRevision` |
| `PATCH /api/documents/{id}/cases/{caseIndex}/fields/{fieldId}` | Saved decision and report progress. Use the zero-based `case_index` in the extraction. |

Send one JSON object with `Content-Type: application/json`. Accepted bodies are `{"action":"accept"}`, `{"action":"reject"}`, `{"action":"clear"}` or an edit such as `{"action":"edit","value":54}` for an integer field. Supply actual numbers, ISO dates, catalog codes or arrays as appropriate. Duplicate keys, trailing content, invalid actions and invalid values return 400. Unknown reports, cases and fields return 404.

The UI includes the document's `reviewRevision` as the `X-Review-Revision` header on every PATCH. API clients can send the same optional header. When the source, extraction or catalog has changed, the server returns 409 and leaves the decisions untouched. Reload the report and check the new value before retrying.

## Tests and a synthetic example

With dependencies installed, run the following offline. Python 3 is only needed for the checker.

```sh
./mvnw -o test
npm test
npx --offline tsc --noEmit
```

For an optional browser check, run `npm run test:browser` with Chrome installed. Set `CHROME_BIN` to use a different Chromium executable. This test runs the production UI with synthetic reports and an in-memory API, without starting the backend.

Java tests use local files and simulated providers. A loopback HTTP test skips on systems that deny sockets. To exercise the CLI on a hand-written draft, use the packaged jar from setup.

```sh
"$JAVA_HOME/bin/java" -jar intake-cli/target/intake-cli-0.1.0-SNAPSHOT.jar \
  --documents=intake-cli/src/test/resources/trial --id=demo \
  --draft=intake-cli/src/test/resources/trial/draft.json --out=intake-cli/target/demo
```

Inspect `intake-cli/target/demo/demo.json`. An emoji in the input exercises Unicode offsets.

## Code map

- [intake-core](intake-core/src/main/java/com/theragenx/intake/core) reads sources, validates catalog values, resolves quotes and assembles cases.
- [intake-cli](intake-cli/src/main/java/com/theragenx/intake/cli) builds requests, records attempts, replays responses and publishes schema-checked JSON.
- [intake-api](intake-api/src/main/java/com/theragenx/intake/api) serves the app and saves local decisions.
- [ui](ui/src/main.tsx) renders the catalog, review desk and comparison in React and TypeScript.
