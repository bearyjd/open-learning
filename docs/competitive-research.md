# Competitive research, December 2026

This note backs the feature sequence in the [roadmap](ROADMAP.md#feature-sequence).
Three separate Codex web-research runs on 2026-12-23 covered learning apps, reading
and discovery apps, and open-source alternatives. Rows marked **checked** were then
opened and confirmed separately. Everything else is as Codex reported it. No
competitor was installed or tested. User sentiment comes from a few forum threads
and store reviews, so treat it as anecdotal.

## What competitors do

| Need | Precedent | What it means here |
| --- | --- | --- |
| Finite daily edition | [Kagi News](https://help.kagi.com/kagi/news/index.html) refreshes once a day (**checked**). [Snipd](https://apps.apple.com/us/app/snipd-ai-podcast-player/id1557206126) picks about five moments overnight and says why | Freeze the day's picks and show an end |
| Steering the picks | [Feedly](https://docs.feedly.com/docs/mute-filters) mutes by keyword, author, topic or site (**checked**). [NewsBlur](https://blog.newsblur.com/2025/11/03/text-based-intelligence-classifiers/) trains on story attributes. Some [Particle](https://apps.apple.com/us/app/particle-personalized-news/id6683283775) reviewers say feedback barely changes anything | Add feedback, and make its effect visible |
| Ranking from one person's feedback | [arxiv-sanity-lite](https://github.com/karpathy/arxiv-sanity-lite) uses SVMs over TF-IDF features (**checked**) | No LLM or embeddings needed for a first version |
| Read, highlight, review | [Readwise](https://docs.readwise.io/highlights/guides/mastery), [Matter](https://apps.apple.com/us/app/matter-reading-app/id1501592184), [Readeck](https://f-droid.org/en/packages/it.pviotti.readeck/) and [Incremento](https://github.com/BaskovicP/Incremento) each cover part of this | Our largest gap: picks open in the browser and nothing comes back |
| Editable cards | [ChatGPT flashcards](https://help.openai.com/en/articles/20001533-flashcards-in-chatgpt), [Mochi](https://mochi.cards/changelog), Anki | Generated cards should be drafts |
| Reminder without Google | [ntfy](https://docs.ntfy.sh/subscribe/phone/) has a Firebase-free F-Droid build (**checked**) | A local notification is enough at first |
| Leaving with your data | [Pocket](https://support.mozilla.org/en-US/kb/future-of-pocket) closed its export after shutdown. OPML is common to [Feeder](https://f-droid.org/en/packages/com.nononsenseapps.feeder/), Read You and Capy Reader | Provide OPML, Markdown and Anki export |

No reviewed product was found to combine explained picks, passage-backed recall,
offline Android review and self-hosting. That is a hypothesis about positioning,
not proof of demand.

## Evidence that shapes the plan

- **Let the reader choose what to remember.** [Memory Machines](https://memory-machines.com/report)
  (**checked**) found readers' selected interests overlapped by only 39% on average.
  Models judging whether a flashcard was good scored 52–67% across the models
  tested, including frontier models. Highlight-first cards avoid asking a model
  to guess, and an LLM judge is not a sufficient quality gate.
- **Recall beats rereading.** [Karpicke and Roediger](https://pubmed.ncbi.nlm.nih.gov/18276894/)
  (**checked**) found a large delayed-recall benefit from repeated testing. The
  material was foreign vocabulary, so transfer to articles is an assumption.
- **An unguarded tutor can do harm.** In a [math field experiment](https://pmc.ncbi.nlm.nih.gov/articles/PMC12232635/)
  (**checked**), students with plain GPT-4 access scored 17% lower than the control
  group once access was removed. A guarded tutor largely removed the harm but
  showed no gain.
- **Small claim checkers exist.** [MiniCheck-Flan-T5-Large](https://huggingface.co/lytang/MiniCheck-Flan-T5-Large)
  is a 770M model with an MIT licence (**checked**). It scores whether a passage
  supports a claim. Nothing shows it would pass our own evaluation.
- **FSRS predicts recall better than SM-2** in its authors'
  [benchmark](https://github.com/ankitects/fsrs-benchmark). No comparison with our
  scheduler exists.

## Where the code changed the recommendations

- Codex suggested question-first review and logging of ratings. Both exist:
  `ReviewScreen` hides the answer and `review_history` stores each rating.
  Offline review and good questions are missing. Saving a card schedules only
  "Explain in your own words: *title*".
- An in-app reader is blocked by the import path. `process_job` stores the article
  only after card generation succeeds, so a model failure leaves nothing to read.
- Pick feedback cannot live on `discovered_items`. Dismissed and ingested rows are
  pruned after 30 days, and each feed keeps only 200 rows.

## Gaps in the evidence

No source establishes that six is the right number of picks, that feedback controls
improve satisfaction over time, or that any competitor improves retention of
articles. The pilot has to answer those for this app.
