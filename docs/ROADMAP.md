# Open Learning roadmap

## 1. Current PR and verified baseline

As of October 18, 2026, [PR #1: Add native Android learning foundation and private
article loop](https://github.com/bearyjd/open-learning/pull/1) is merged into
`main` at `6ed9d6c`. Its backend and Android CI jobs passed. This is the bootstrap
baseline for subsequent focused PRs.

The baseline includes native Android screens, article ingestion, local inference,
source-linked cards, saving, tutoring, review scheduling, and lexical search.
Evidence includes 68 PostgreSQL tests, six physical-device tests against controlled
HTTP responses, four Android JVM tests, and a seven-stage real backend/model
workflow with Qwen 2.5 7B on an 8 GB GPU. See the pinned
[verification record](https://github.com/bearyjd/open-learning/blob/ec5b5ca60296964b57cb1ca5a5b40df24e966a9d/docs/verification.md).

[PR #3](https://github.com/bearyjd/open-learning/pull/3) adds the complete
Android-to-live-model acceptance test. The live test passed on a physical phone,
with independent database verification, and its backend and Android CI jobs
passed. PR #3 is merged into `main`. See its pinned
[verification record](https://github.com/bearyjd/open-learning/blob/e6ed60683b5806124f97dbaf6505700290cebf63/docs/verification.md#android-ui-against-the-live-stack).

General factual accuracy, reliable Socratic tutoring, and process-death, reboot,
and fold-transition recovery remain unverified. A valid source ID proves
provenance; it does not prove the generated explanation follows from the passage.
PR-B establishes evaluation before further quality improvements and model selection.

## 2. Delivery rules

Preserve GPLv3 licensing, a maintainable single-user installation, native Android
with offline storage and no core Google Play Services dependency, and local
inference by default. Cloud inference remains optional. Keep the canonical store
in PostgreSQL, deployment Podman-compatible, and access private and authenticated.

The labels below are planning labels, not assigned GitHub numbers. Each item is
one focused PR with a user-visible outcome. Create new branches from current
`main`; dependent work waits for its prerequisite or uses an explicitly documented
stack. Keep unrelated changes in separate PRs.

For every implementation PR: write a failing behavior test, implement the
smallest passing change, refactor while green, run relevant regression checks,
then obtain a separate reviewer/verifier pass. Record the red/green evidence,
acceptance result, limitations, and rollback implications in the PR. Documentation
changes use link/content checks and separate review. Never describe fixture
tests as live acceptance or a proposed feature as shipped.

## 3. First deployment: discover worthwhile articles

When you open the Android app, it should show a short list of articles worth
your time. Pick a few topics and regions during setup, then let the app find
articles for you. Start with technology, international politics, world affairs,
economics, science, and society, with regions selectable alongside topics.

1. **Curate the starter sources.** Ship a catalog of RSS/Atom feeds mapped to
   topics and regions. Favor explanatory reporting, primary sources where
   useful, and publications based in the regions they cover. Check live feeds
   and sample recent articles before including them. Users can start with the
   catalog without entering feed URLs.
2. **Schedule and rank discovery.** Reuse the existing feed polling, deduplication,
   and topic ranking. Check scheduled polling against real feeds and after a
   service restart. Favor articles that explain an important development or
   teach something reusable. Keep the shortlist varied across sources and
   make room for an occasional strong pick outside selected interests.
3. **Show the shortlist on Android.** Present a few fresh picks with the
   headline, publisher, date when available, and the topic or region that
   matched. Open the original article directly. Add a simple way to mark a
   recommendation worthwhile or irrelevant so the pilot can guide ranking.

For the first phone pilot, verify that picks arrive automatically from the
starter sources after interests are selected. Use the shortlist for seven days.
An initial target is at least two articles worth opening on five of those days,
without manually adding feeds or searching for articles. Review missed days for
source coverage, ranking, and polling problems.

Extracting key points and building a digest come after the discovery pilot.
The first deployment can operate with publisher metadata, topic matches, and
article links, without model inference in the discovery path. See the
[feature sequence](#feature-sequence) for what follows.

See [discovery verification](verification-discovery.md) for the backend work
already tested and the remaining live-feed checks.

### Feature sequence

Based on [competitive research](competitive-research.md) from December 2026. The
goal is one loop: open the phone, find something worth reading, and remember what
mattered. Stages 1 and 2 need no language model, so failed model quality gates do
not block them. Sizes are relative (S, M). Everything in this section is proposed
unless its row says otherwise.

**Stage 0: land the pilot.** Review and merge the starter sources, picks endpoint
and Android shortlist. [PR #29](https://github.com/bearyjd/open-learning/pull/29)
builds a second discovery interface over the same Android files. Keep the shortlist
as the home screen, then bring over PR #29's feed and topic management as a
secondary screen instead of merging it unchanged.

**Stage 1: picks worth opening.** The first part of PR-P is required before the seven-day pilot
starts, because the pilot cannot be scored without it.

| Proposed PR | Deliverable | Acceptance | Size | Depends on |
| --- | --- | --- | --- | --- |
| PR-P: Pick feedback (first part implemented; device run pending) | Before the pilot: "Worth reading" and "Not for me", both undoable, stored in their own table with the title, snippet, publisher and matched interests, because discovery rows are pruned. After the pilot: "Already saw it", "Hide publisher", and selected interests stored on the server instead of the phone | Feedback survives pruning, reinstall and restart. A hidden publisher never appears. Skipped picks stay unlabeled. A pick shows when a preference affected it. Feedback can be deleted | M | Stage 0 |
| PR-Q: Daily edition | Freeze up to six picks per day, group repeat coverage of one story, show fewer when candidates are weak, and end with a clear "done for today" | Same picks all day across refresh and restart. Tests cover day boundaries, time zones, concurrent requests and an empty catalog | S | PR-P |

**Stage 1 exit:** the section 3 target, at least two articles worth opening on five
of seven days. If it fails, fix sources and ranking before starting Stage 2.

**Stage 2: read it, keep it, recall it.**

| Proposed PR | Deliverable | Acceptance | Size | Depends on |
| --- | --- | --- | --- | --- |
| PR-R: Store articles before generating cards | Commit extracted text first and run card generation as a separate, retryable step. Today a model failure discards the article | With no model running, an imported article is stored and readable. Retry adds cards without duplicating the document. Lease, deduplication and forget behavior still pass | M | Stage 0 |
| PR-S: Reader | "Read here" on a pick, clean text, offline copy, resume position, and a link to the original. Fall back to the browser when extraction is poor | Device test of offline reading and resume after process death. Truncated text is labeled. Articles can be forgotten, including the offline copy | M | PR-R |
| PR-T: Highlight to card | Select a passage, then write or edit a question and answer with the quote attached. Generated cards become drafts that need approval before review | A card can be created with no model. Its quote matches the stored text exactly. Drafts never enter review. Existing saved cards migrate unchanged | M | PR-S |
| PR-U: Offline review | Keep due reviews on the phone and send ratings later. Use the card's own question in place of "Explain in your own words" | Airplane-mode review syncs once with no repeated ratings. Forgotten sources disappear from cached reviews | M | PR-T |
| PR-V: One daily reminder | Opt-in local notification at a chosen time, linking to today's picks or due reviews. No push service | Off by default, at most one per day, no article or note text on the lock screen, works without Google Play Services | S | PR-Q, PR-U |

**Stage 2 exit:** over two weeks, at least one card made from a picked article in
each week, and due reviews completed on most days they appear. These are starting
targets. If cards are made but reviews are ignored, fix review before adding formats.

**Stage 3: earn the automation.** These may be explored during Stage 2.

| Proposed PR | Deliverable | Acceptance | Size | Depends on |
| --- | --- | --- | --- | --- |
| PR-W: Claim support gate | Check each generated claim against its quoted passage with a small verifier, and show the passage alone when support is weak. First candidate: MiniCheck-Flan-T5-Large (770M, MIT) | Pre-register thresholds. Report false accepts and usable yield on held-out cases. The verifier never replaces PR-B's independent review. Must fit beside the local model or run on CPU | M | PR-B |
| PR-X: Learned ranking | Rank picks with TF-IDF and a linear model trained on PR-P feedback, keeping exploratory picks | Start only with enough labels to hold some out; about 100 is a first guess. Ship only if it beats the current rules on held-out feedback. Deleting feedback removes its influence | M | PR-P |

**Stage 4: portability and scheduling.**

| Proposed PR | Deliverable | Acceptance | Size | Depends on |
| --- | --- | --- | --- | --- |
| PR-Y: Export and OPML | Markdown export with quotes and source links, Anki-importable text, and OPML import and export | Round-trip OPML with another reader. Import the card file into Anki. Exports exclude forgotten content | M | PR-T |
| PR-Z: FSRS trial | Replay stored review history through FSRS and compare its recall predictions with the current schedule | Adopt only if it predicts this user's history better. Existing due dates migrate reversibly | M | PR-U and several hundred reviews |

**Not now:** infinite feeds, breaking-news alerts, streaks and points, audio, widgets,
generated quiz variants, two-way Anki or Obsidian sync, and feed-reader server APIs.
They add surface before the core loop is proven. Cross-document questions (PR-L),
PDF (PR-G) and EPUB (PR-H) wait for the Stage 2 exit. Kobo and Libby (PR-I, PR-J)
can follow PR-T, since exported highlights fit its card flow. Libby
[documents per-title export](https://help.libbyapp.com/en-us/6151.htm).

### Learning loop and follow-on work

### PR-A — Verify the complete Android article workflow

**Status:** Implemented and verified in [PR #3](https://github.com/bearyjd/open-learning/pull/3),
which is merged. Its test covers same-process Activity/ViewModel relaunch;
process-death and reboot recovery remain PR-D work.

**Deliver:** Run import → processing → feed → save → two tutor turns → due review
through the Android UI against the actual API, worker, database, and local model.
Fix only blockers in that path and document reproducible acceptance steps.

**Accept:** An isolated acceptance package and owned test data complete the loop;
saved cards and review dates persist after relaunch. Add regression tests for
observed failures. Retain sanitized evidence and record timings/errors without
publishing private reading material. **Depends on:** #1.

### PR-B — Establish model and tutoring quality gates

**Status:** Evaluation tooling and the first local baseline are in
[PR #4](https://github.com/bearyjd/open-learning/pull/4). The baseline fails the
semantic gate: eight contract-valid outputs, three meeting the rubric, and two
critical failures under independent AI-assisted review. See
[model evaluation](model-evaluation.md). Improving the failing behavior takes
priority over expanding ingestion; broad model quality remains unverified.
The held-out evaluation in [PR #5](https://github.com/bearyjd/open-learning/pull/5)
records a prompt candidate that failed to improve these samples; the candidate
was reverted. A compact local model was compared next.
The text-only Qwen3-VL 4B comparison also failed the fixed semantic gate on
both primary and holdout samples; see the [bound results](model-evaluation.md#compact-local-model-comparison).
No model change has been selected. Source-grounded claims, explicit learner
assessment, and useful follow-up questions remain the next quality work.
A later assessment-grounding attempt also failed the gate (primary 2/8, holdout 2/8,
one critical failure each) and its prompt wording was reverted; see the
[archived experiment](model-evaluation.md#rejected-assessment-grounding-experiment).
Follow-up grounding remains open.
A pre-registered baseline of current `main` also failed the gate (primary 0/8 with one critical failure, holdout 0/8); see the
[main baseline](model-evaluation.md#main-baseline-pre-registered). No quality improvement is claimed.

**Deliver:** A small, versioned corpus of legally reusable passages and questions,
including misleading premises, partial excerpts, unsupported questions, and
deliberate misconceptions. Score card support, citation relevance, correct answer
assessment, useful follow-up questions, and appropriate uncertainty. Define
explicit release thresholds before comparing candidates.

**Accept:** Deterministic tests reject invalid contracts; independently reviewed
sample outputs measure semantic support and tutoring quality. Valid references
paired with false prose must appear in the evaluation. Publish failures as well
as successes; narrow prompts or abstain when evidence is insufficient.
**Depends on:** #1; incorporates PR-A failures.

### PR-C — Add optional OpenRouter with spending and privacy controls

**Deliver:** Validate OpenRouter through the existing OpenAI-compatible backend
adapter. Keep keys outside Git and phone storage. Add explicit cloud opt-in,
model/provider selection, schema-capability checks, request/output limits, usage
reporting, a spend ledger, and an upstream key-limit backstop.
Explain which excerpts and tutor messages leave the machine. Never silently
switch local requests to a cloud service.

**Accept:** Mocked provider tests cover authentication errors, throttling,
timeouts, unsupported schemas, malformed output, provider selection, and budget
exhaustion. Reserve estimated maximum cost before dispatch and reconcile usage;
require `require_parameters: true` when routing structured-output requests;
fail closed when pricing or budget is unknown. Retries consume the same budget;
local estimates cannot guarantee the provider's final bill.
Run paid acceptance only with an explicit spending allowance. Benchmark a small
set of currently available low-cost models against PR-B, comparing total task
cost, latency, and quality. Free offerings are optional candidates, not an
availability or privacy guarantee. Verify current [model metadata](https://openrouter.ai/docs/api/api-reference/models/list-all-models-and-their-properties),
require [schema-compatible routes](https://openrouter.ai/docs/guides/features/structured-outputs),
and configure [provider/privacy restrictions](https://openrouter.ai/docs/guides/routing/provider-selection)
using the [data policy](https://openrouter.ai/docs/guides/privacy/data-collection).
**Depends on:** PR-B for selection; #1 for adapter compatibility.

### PR-D — Make recovery and fold behavior dependable

**Deliver:** Recover pending ingestion, cached reading state, tutor history, and
review state across process death, backend/worker restart, and device reboot;
verify compact, expanded, and folded/unfolded transitions. Opening a card refetches
its saved tutor turns from `GET /history?insight_id=` (oldest first) into memory only;
the app persists no chat text, and a stale or hidden card never receives lines.

**Accept:** Physical-device and service-restart scenarios show no duplicate
publication, lost saved cards, or repeated review ratings. Check disconnected
recovery and reauthentication. Use isolated app data and avoid global device
setting changes. **Depends on:** PR-A; may proceed alongside PR-B/C.

## 4. Source ingestion: one format or adapter per PR

All imports preserve source identity, original text, excerpt boundaries, and
import failures. Extracted partial content must never imply whole-book coverage.

| Proposed PR | Deliverable | Acceptance | Dependency |
| --- | --- | --- | --- |
| PR-E1: Text/Markdown ingest (backend) | `POST /api/v1/ingest/text` for user-provided plain text/Markdown through the source pipeline | Encoding, control characters, size limits, request body cap, duplicate imports, retry, lease safety, and migrations on SQLite and PostgreSQL tested | PR-A/D |
| PR-E1b: Note forgetting and caps | `GET /api/v1/notes` and `GET /api/v1/jobs?kind=note` (paginated), hard `DELETE` of a note and its derived data, `DELETE` of note jobs, pending-job cap and bounded retention of failed-job text | Full-graph deletion, job cancellation, delete-during-generation, caps, retention purge, and PostgreSQL races tested | PR-E1 |
| PR-E2a: Android note ingestion | Android note editor with live code-point counter, Room-backed draft, `.txt`/`.md` file import, offline queueing through WorkManager, note attribution without source links, confirmed online forget, and Room schema v2 with a tested migration | JVM tests for validation, file reading, attribution, error mapping and tombstones; migration test; device acceptance cases and `scripts/android_notes.py` (device run still pending, see verification) | PR-E1b |
| PR-E2b-1: Note job-document link, metadata edit and limits (implemented) | Migration 0004 (`jobs.document_id`, reserved `jobs.replaces_document_id`), `document_id` on job responses, `char_count` on notes, `GET /api/v1/limits`, `PATCH /api/v1/notes/{id}` for title and label, forget also deletes linked completed jobs | Link on fresh and deduplicated completion, forget scoping, `char_count` with non-BMP text, limits and auth, PATCH validation and no-echo, migration round trip on SQLite and PostgreSQL, concurrent PATCH versus forget | PR-E2a |
| PR-E2b-2: Android notes list (merged; device re-verification pending) | Room v3 with the note `document_id` link, notes list screen (memory only, `FLAG_SECURE`) with confirmed targeted forget, server limits, share-as-note, 30 s `Retry-After` backoff floor | JVM tests for list state, formatting, share routing, limits, purge predicate and backoff; instrumented list/forget/share tests and `scripts/android_notes.py` scenario written, not run on a device | PR-E2b-1 |
| PR-E2b-3: Android offline forget (merged; device re-verification pending) | Offline forget through the `PendingForget` table: hidden on the device at once, server DELETE replayed by a unique worker, waiting/failed rows with Retry in the notes list. Note sync (`jobs?kind=note`) and the title/label edit UI are NOT part of this slice | JVM tests for replay decisions, read-time filter, copy and list state; Room and replay instrumented tests and the `scripts/android_notes.py` offline scenario written, not run on a device | PR-E2b-2 |
| PR-E2b-4: Note resubmit and versioned citations (backend implemented; Android not started) | Migration 0005 (`documents.version`, `replaces_document_id`, `superseded`), resubmit through `POST /ingest/text` with `replaces_document_id`, superseded versions hidden from feed/library/search/reviews/notes list and never resurrected by forgetting the latest, whole-note forget across all versions (`?version_only=true` for one superseded or only version; 409 for the current version while earlier versions exist), `GET /notes/{id}/text` (no-store), `source_version` on insights and citations | Edits, conflicts, hiding, forget semantics, note text, citations and migration round trip tested on SQLite and PostgreSQL; Android edit UI is a separate slice | PR-E2b-3 |
| PR-E2b-4 Android: note edit UI (not started) | **REQUIRED first task, before the edit UI ships: lineage-aware forget.** The backend's `DELETE /notes/{id}` now forgets every version of the note, but Android purges and tombstones only the id it sent, so a cached older version would stay readable offline. Android must purge and tombstone every id in the `X-Forgotten-Document-Ids` response header (comma-separated, sorted, at most `MAX_NOTE_VERSIONS` = 100 ids because a note cannot have more versions; the status stays 204), and for a forget replayed after a 404 or without the header fall back to the versions it knows from `GET /notes?include_superseded=true`. Then: send `replaces_document_id` on edit, show `version`/`source_version`, handle 409 on editing a superseded version | JVM tests for header parsing and multi-id purge/tombstone; device run of edit then forget with a cached older version offline | PR-E2b-4 |
| PR-F: RSS subscriptions, topics and relevance (backend; Android out of scope) | Migrations 0006–0007, authenticated feeds and discovery queue, bounded RSS/Atom polling, current-library topics and explicit pins, deterministic bounded relevance ranking, user-requested article handoff; no AI calls or auto-ingest | Final backend tests and migrations passed; self-adversarial fixes and independent review completed. Evidence is recorded in [discovery verification](verification-discovery.md); live providers and production scheduling remain unverified | PR-E source contract |
| PR-G: PDF import | Extract text with page attribution and explicit extraction limits | Text PDFs, malformed files, page mapping, size limits, and scanned-document errors tested; OCR separate | PR-E |
| PR-H: DRM-free EPUB import | Parse chapters with stable attribution | Legal fixtures cover archive traversal, oversized expansion, duplicate imports, and chapter order | PR-E |
| PR-I: Kobo exports | Import supported user-provided annotation/export files | Sanitized fixtures preserve book references and distinguish annotations from unavailable full text | PR-H/source contract |
| PR-J: Libby exports | Import supported user-provided exports with documented limitations | Validate currently supported formats and terms, fail clearly for unsupported inputs | PR-E/source contract |

Kobo and Libby work uses lawful user exports. DRM bypass and private service API
integration are outside scope.

## 5. Retrieval and personalized learning

| Proposed PR | Deliverable | Acceptance | Dependency |
| --- | --- | --- | --- |
| PR-K: Embeddings and semantic search | Versioned embedding jobs, indexing, deletion/rebuild, lexical fallback | A judged retrieval set measures relevance; document changes/deletions cannot leave stale visible results; provider privacy/budget controls apply | PR-B/E |
| PR-L: Cross-document Explore | Retrieval-grounded answers with inspectable citations and abstention | Answerable and unsupported questions exercise relevance, conflicting sources, injection attempts, and deleted sources; assess entailment separately from valid IDs | PR-B/K |
| PR-M: Personalized finite feed (article picks are covered by PR-P and PR-Q; this row covers idea cards) | At most ten daily cards with topic diversity and explainable preferences | Deterministic tests cover sparse libraries, duplicates, muted topics, day boundaries, concurrent requests, and a clear end state | PR-B/E; K if semantic ranking used |
| PR-N: Learning organization | Collections, editable preferences, and understandable progress | Test ownership, offline reconciliation, accessibility, and transparent metric definitions; avoid unsupported learning claims | PR-D/M |

## 6. MVP exit and release operations

The first personal-use deployment is the discovery pilot in section 3. Apply the
release checks below to that deployment. The learning-loop MVP follows with
PR-A, PR-B, PR-D, and PR-E, passing model quality gates, and local inference
support. OpenRouter remains optional. Additional formats and semantic retrieval
are staged expansions.

**PR-O — Upgrade, backup, and security release readiness:** Validate migrations
from the previous release, encrypted/private backup handling, restore into a fresh
installation, credential rotation, dependency/license checks, and installation
instructions. Exercise failure and recovery using owned data. Release after the
chosen MVP dependencies pass independent review; repeat upgrade/restore checks
for later schema changes.

## 7. Research sources and later learning tools

Add OpenAlex, Crossref, arXiv, and public-domain book adapters in separate PRs
after the ingestion contract is stable. Each adapter must verify its current
official API/terms, preserve DOI or other stable identifiers and attribution,
and distinguish metadata, abstracts, excerpts, and legally accessible full text.
Accept using distributable fixtures, rate-limit/retry tests, duplicate detection,
and evidence that abstracts cannot produce purported full-paper or full-book
summaries. Catalog metadata and lawful borrowing links can follow Kobo/Libby
imports without assuming a private library API.

Later PRs may add legitimately available YouTube or podcast transcripts and
Android TextToSpeech or Piper playback. Define transcript rights, provenance,
offline behavior, and acceptance criteria before implementation. Improved review
scheduling and cross-discipline synthesis should follow measured retrieval and
learning-quality results. Validate untested workflows before assigning dates or
GitHub PR numbers.

Defer OCR, audio/video/transcripts, social features, hosted multi-user
operations, and analytics infrastructure until a concrete user need justifies
their own scoped PRs. FSRS waits for the PR-Z conditions. Revisit this sequence after each accepted milestone using
measured failures, quality, latency, and operating cost.
