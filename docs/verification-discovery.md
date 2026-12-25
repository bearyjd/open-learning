# Discovery verification

## Pick feedback (2026-12-25)

Backend: Ruff clean; 666 passed, 50 skipped on SQLite; 712 passed, 4 skipped on
PostgreSQL 16. Migration 0008 upgrade, check, downgrade and re-upgrade passed on
both databases. Tests cover undo, changed ratings, pruning, rediscovery, one article
in two feeds, authentication, cache headers and removed starter feeds.

Android: debug and acceptance builds, lint and 394 JVM tests passed, including the
rating and undo HTTP requests. The rating buttons have not been run on a device or
emulator, and no instrumented test covers them.

## Android discovery pilot (2026-11-29)

The first pilot bundles 12 feeds, including Global Voices for Latin America
and Euractiv for Europe. Al Jazeera replaced the trial's Middle East Eye
endpoint after that endpoint intermittently returned an unsupported encoding.
All 12 final sources completed automatic initial refreshes through the worker
in a temporary SQLite database. Restarting source registration kept the same
subscriptions, and the worker did not immediately refetch them. The
authenticated recommendations endpoint returned six picks for Technology
and Asia & the Pacific, with article links and matched interests.

The Android debug build, 388 JVM unit tests, lint, and APK signature verification
passed. The APK installed on an API 30 emulator, connected to the live local
API, saved Technology as an interest, displayed a matching recommendation, and
opened the original Ars Technica link in the emulator browser. The SQLite
backend suite passed 656 tests, and the scoped PostgreSQL discovery and topics
suite passed 57 tests. The broader PostgreSQL run stalled on a teardown lock.

Discovery uses topic and source signals, publication freshness, and publisher
diversity. It makes no inference calls. The remaining editorial check is the
seven-day pilot to see which articles are consistently worth opening.

## Live starter-source trial (2026-11-29)

Ten candidate feeds successfully subscribed through the authenticated
`POST /api/v1/feeds` endpoint using the production fetcher and parser, a
temporary SQLite database, and no model calls. These are proposed starter
sources for the first deployment. The coverage labels describe each
publisher's focus and can guide catalog selection.

| Source | Proposed coverage |
| --- | --- |
| [Ars Technica Features](https://feeds.arstechnica.com/arstechnica/features) | Technology, computing, science |
| [Carbon Brief](https://www.carbonbrief.org/feed) | Climate science, energy, international climate policy |
| [The Interpreter](https://www.lowyinstitute.org/the-interpreter/rss.xml) | Diplomacy and security across Asia and the Pacific |
| [The Diplomat](https://thediplomat.com/feed/) | East, Southeast and South Asian politics and security |
| [African Arguments](https://africanarguments.org/feed/) | African politics, development and regional affairs |
| [Middle East Eye](https://www.middleeasteye.net/rss) | Middle East and North Africa. Prefer standalone articles during ranking. |
| [Phenomenal World](https://phenomenalworld.org/feed/) | Political economy, industry, trade and development |
| [The Conversation](https://theconversation.com/global/articles.atom) | Research-led explanations across science, society and policy |
| [Quanta Magazine](https://www.quantamagazine.org/feed/) | Mathematics, computing and fundamental science |
| [JSTOR Daily](https://daily.jstor.org/feed/) | History, culture and society |

Dedicated regional feeds for Latin America and continental Europe are still
needed for wider coverage. The sampled Americas Quarterly RSS endpoint returned
403 during the initial fetch, and the Carnegie endpoint tested returned HTML.
Carbon Brief's sampled response was 1,015,958 bytes, close to the parser's
1,048,576-byte limit, so recheck it during sustained polling.

### What the current ranking surfaced

After loading the feeds, two sample profiles were tested with pinned topics and
`GET /api/v1/discover?sort=relevance&limit=10`.

- With broad world-affairs labels and regions, only three of the top ten had a
  positive match score. The first pick was an analysis of why Arctic shipping
  routes cannot replace Middle Eastern ones. The next was a live-blog entry
  titled “Morning update.” [Shipping analysis](https://www.lowyinstitute.org/the-interpreter/why-the-arctic-cannot-replace-the-middle-east-s-shipping-lanes)
- Specific terms such as `china`, `india`, `energy`, and `climate` yielded more
  matches, including an article on African electrification and an analysis of
  China–US AI talks. An airline schedule update also ranked fourth on its
  headline match for India. The pin API rejected `AI`, so the technology
  interest needs a mapping that can handle short terms. [African electrification](https://africanarguments.org/2026/11/electrification-in-africa-means-closing-the-energy-access-gap-and-reducing-energy-poverty/) · [China–US AI talks](https://thediplomat.com/2026/11/what-happened-to-the-china-us-ai-talks/)

For the next ranking pass, map broad interests to source coverage and specific
article signals, prefer standalone explanations over rolling updates, and
compare the resulting shortlists on relevance, freshness, and source variety.
This trial covers one live subscription and ranking pass. It leaves scheduled
polling, restart recovery, and the Android shortlist unverified.

## Feed discovery (PR-F, backend only)

Verified on 2026-10-23 with Python 3.13.13 and frozen dependencies: `uv run
--frozen ruff check .` passed; `uv run --frozen pytest -q` produced **470
passed, 48 skipped on SQLite** and **514 passed, 4 skipped on PostgreSQL**.
PostgreSQL 16.15 ran in a uniquely named disposable `pgvector/pgvector:pg16`
container with tmpfs storage, a random localhost port and a separate migration
database, matching CI's database separation. SQLite skips require PostgreSQL;
PostgreSQL skips the SQLite ingest regression and three vanished-row
simulations.

Migration 0006 upgrade/downgrade, constraints, cascade deletion and Alembic
metadata checks passed on both databases, as did the CI
downgrade-to-0002/upgrade cycle. New discovery tests mock all feed HTTP/DNS
operations and cover parsing, encoded DTDs, snippets, SSRF/redirects, limits,
conditional polling, deduplication, backoff, pause/recovery, auth, pagination
and concurrent admission/refresh/item decisions. TDD failures preceded
implementation; the SQLite double-ingest regression returned two 202s before its
fix and now returns 202/409 with one job. Independent security and integration
reviews found no unresolved issues after that fix. The full suite emits one
upstream Starlette TestClient deprecation warning; no dependency changed.

The review fixes were also test-first: retention regressions produced eight
failures before implementation, and the composite-index assertion failed before
the schema change. Regressions cover rotating URLs bounded to the newest 200,
configured caps, deterministic timestamp/ID ties, feed isolation, 30-day
terminal expiry on parsed/304/failed refreshes, retained deduplication/status,
ingestion continuing after metadata pruning, and rollback after insert/delete
failures. Migration 0006 checks `(status, created_at, id)` on upgrade and
re-upgrade after downgrade on both databases. Independent code review found no
blocking issues.

Still unverified: live RSS/Atom provider behavior and production polling timing,
jitter/backoff and recovery over sustained operation. Android subscription and
queue UI are outside this slice; no Android build or device result is claimed.

## Topics and relevance ranking (backend only)

Initial verification on 2026-10-23: frozen Ruff checks passed. The frozen full
suite produced **498 passed, 49 skipped on SQLite** (50.89 seconds) and **543
passed, 4 skipped on PostgreSQL** (97.78 seconds). PostgreSQL 16.15 ran in an
owned, uniquely named disposable `pgvector/pgvector:pg16` container with tmpfs
storage, random loopback port 33177 and a separate migration database. The owned
container was subsequently removed with `podman rm --force`; `podman container
exists` returned 1, confirming it was absent.

Migration 0007 upgrade/downgrade and Alembic metadata checks passed on both
databases. The manual CI migration sequence (head, check, downgrade to 0002,
upgrade, check) also passed. Topic tests initially produced 22 failures before
implementation; one initial fixture was corrected. The SQLite migration 0007
check failed once before implementation. Independent review added four failing
query-redaction tests before the fix. Independent code, security and
documentation reviews approved the resulting change.

New tests use fixtures without external network requests. Evidence covers topic
extraction, current-document visibility, bounded reads, pin validation and
admission, authentication, relevance pagination and default ordering. The
self-adversarial pass after initial commit `49b5a0f` found that private query
values leaked with `root_path='/ol'`, and topic/discovery error responses lacked
`no-store`. A mounted-path predicate fix and localized pure ASGI middleware
addressed both findings. Of 31 added privacy tests, 11 failed and 20 passed
before the fixes. A further immutability regression failed before the cache
middleware copied the ASGI response mapping and header list before adding
headers. The final privacy selection passed all 32 tests; the earlier combined
topics/privacy/discovery selection passed 74 tests before that last regression
was added. An independent verifier approved the final code with no remaining
issues. Final SQLite verification after these fixes produced **530 passed, 49
skipped** (50.40 seconds). Final PostgreSQL verification produced **575 passed,
4 skipped** (96.27 seconds). Frozen Ruff checks passed with both final runs.
SQLite skips are PostgreSQL-only checks, including migration parameters.
PostgreSQL skips comprise one SQLite ingest regression and three vanished-row
simulations that PostgreSQL foreign keys forbid. Migration 0007
upgrade/downgrade and metadata tests passed on both databases in the final
suites; the CI downgrade-to-0002/upgrade/check sequence passed in the initial
verification.

No Android build or device run, model call, live feed provider test, or
sustained production polling verification is claimed for this slice.
