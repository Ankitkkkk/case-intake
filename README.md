# Case intake

The CLI handles single reports, live batches and offline replay. You can try it with a hand-written draft and no API key. See the [foundation plan](docs/superpowers/plans/2026-12-13-intake-foundation.md) and [full design](docs/superpowers/specs/2026-12-13-case-intake-design.md).

## Start the review app

Use JDK 21, Node.js 20 or later and npm. From the repository root, run **`./start.sh`** for an offline start with cached dependencies. On a fresh machine, use **`./start.sh --install`** once to download the npm and Maven packages and start the app. If you only need to prepare for replay, run `./mvnw package` once instead. Set `INTAKE_OFFLINE=1` to disallow the install option.

Open [http://127.0.0.1:8080](http://127.0.0.1:8080). Set `SERVER_PORT` to choose another port. Spring Boot serves the bundled React app and the read-only API. Neither needs a model key. Stop the server with Ctrl+C.

| Endpoint | Contents |
|---|---|
| `GET /api/catalog` | Active field definitions, sections, options and rules |
| `GET /api/documents` | Published reports in ID order with titles, case counts and flags |
| `GET /api/documents/{id}` | Source text, text availability, extraction and any duplicate groups |

The app pairs inputs under `documents/` with matching files under `out/`. The list is empty until outputs are present. Refresh after replay. Set `INTAKE_CATALOG` when using a replacement catalog. Decisions and review progress start empty. Editing and comparison are future work.

## Run the offline example

Use JDK 21 and set `JAVA_HOME` to that installation. Run the commands from the repository root. The Maven wrapper needs network access on the first build to install Maven and any missing dependencies. With a populated cache, add `-o` to the Maven commands.

```sh
./mvnw -pl intake-cli -am package
"$JAVA_HOME/bin/java" -jar intake-cli/target/intake-cli-0.1.0-SNAPSHOT.jar \
  --documents=intake-cli/src/test/resources/trial \
  --id=demo \
  --draft=intake-cli/src/test/resources/trial/draft.json \
  --out=intake-cli/target/demo
```

Open `intake-cli/target/demo/demo.json`. The example has one synthetic patient, four extracted fields and twelve unknown fields under the supplied catalog. The initial emoji lets you check that the saved offsets count Unicode code points. The draft contains model-shaped data, so this example tests validation and evidence placement without measuring model accuracy.

To inspect this example in the browser, stop any running instance and use the following command.

```sh
INTAKE_DOCUMENTS=intake-cli/src/test/resources/trial INTAKE_OUT=intake-cli/target/demo ./start.sh
```

The ID is the filename stem. Input discovery walks `documents/` by default, uses UTF-8 text when a matching PDF exists and flags a PDF alone as `unsupported_format`. The CLI accepts `--catalog=PATH` and `--out=DIR`, defaulting to `catalog/field_catalog.json` and `out/`. It validates the completed document against [the supplied schema](schema/extraction.schema.json) before atomically replacing the output.

## Replay a recorded batch offline

Run `./replay.sh` or `./replay.sh path/to/another-catalog.json` with a populated Maven cache. A recording is required for each text document. No live fixtures ship with this milestone, so until you supply them, use the offline example above. You can set `INTAKE_FIXTURES` to an alternative fixture directory.

Replay reads the selected attempt for each source ID and SHA-256 digest. It uses the recorded model and raw response, applies the current catalog, and handles PDFs without a text layer locally. It never constructs a live provider. It reproduces recorded refusals and truncations as flagged documents. A missing selection, mismatched record or validation error stops the run before publication. Reserve `out/` for generated JSON files. A successful replay replaces that entire directory.

## Run the tests

```sh
./mvnw test
npm ci
npm test
npm run typecheck
python3 -B -m unittest discover -s tools
```

The frontend tests use Node.js 20 or newer and the TypeScript compiler installed by npm. The Java tests use dummy credentials and temporary files. One test runs an HTTP server on the loopback interface. It skips when the operating system denies permission to open a socket. The Python tests cover the local reviewer message listener.

## Live mode and recordings

Use exactly one of `--draft=FILE` and `--live`. **Live mode sends the selected report and catalog to the configured provider and can incur charges.** It requires `ANTHROPIC_API_KEY` in the environment for text reports. The model defaults to `claude-sonnet-5-5` and can be overridden with `--model=ID`. Only set `ANTHROPIC_BASE_URL` for a trusted endpoint because it receives the API key.

With credentials configured, use `--id=ID --live` to process one document. To process the full input tree in ID order with one shared provider and rate budget, run the following after packaging the CLI.

```sh
"$JAVA_HOME/bin/java" -jar intake-cli/target/intake-cli-0.1.0-SNAPSHOT.jar --batch --live
```

A batch continues after an individual read, provider or output failure. It lists the failed IDs and exits with status 1 after finishing the remaining documents. PDF-only inputs produce flagged files without a request and count as handled.

The Spring HTTP client calls the Claude Messages API. It makes up to three attempts per report. Request and token limits apply within a provider instance and reset on a fresh CLI invocation. They do not cap spending across processes. Transport or credential errors leave existing output intact. A refused, truncated or persistently malformed response produces a flagged result and a nonzero exit.

Each attempt is saved under `fixtures/extract/<id>/<sha256-of-text>/`, or under `INTAKE_FIXTURES` if set. The `selected` file names the attempt used to produce the result, including a terminal failure when it yields a flagged document. Records include the UTF-8 request and response bodies or a sanitized transport failure, without authentication headers. They contain the report text. Use a filesystem that supports hard links and atomic moves. No live fixtures ship with this milestone.

The following environment settings apply to live text extractions. The adapter reserves the request size in UTF-8 bytes plus the output allowance as a conservative token estimate before each attempt.

| Setting | Default | Purpose |
| --- | --- | --- |
| `INTAKE_PROVIDER` | `anthropic` | Select the installed adapter. Other names fail before a request. |
| `INTAKE_EFFORT` | `medium` | Set [Claude effort](https://platform.claude.com/docs/en/build-with-claude/effort). |
| `INTAKE_MAX_TOKENS` | 32000 | Limit the output for one attempt. |
| `INTAKE_READ_TIMEOUT_SECONDS` | 600 | Limit the wait for an answer. |
| `INTAKE_REQUESTS_PER_MINUTE` | 30 | Throttle requests, including retries. |
| `INTAKE_TOKENS_PER_MINUTE` | 200000 | Limit estimated tokens per minute. |
| `INTAKE_TOKENS_PER_DAY` | 2000000 | Stop at the instance budget for the UTC day. |

## Code map

- [intake-core](intake-core/src/main/java/com/theragenx/intake/core) discovers sources, reads the runtime catalog, resolves quotes and assembles cases.
- [intake-cli](intake-cli/src/main/java/com/theragenx/intake/cli) builds structured requests, records responses and publishes schema-checked output.
- [intake-api](intake-api/src/main/java/com/theragenx/intake/api) serves the review endpoints and static files without the CLI.
- [ui](ui/src/main.tsx) displays the field catalog, published reports, source text and case fields.
