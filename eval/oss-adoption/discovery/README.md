<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# OSS improvement catalog

The worker discovers public OSS ideas, checks their source citations, and ranks
useful changes against a pinned public Miniforge snapshot. It publishes a
searchable site with at most five suggestions for direct review.

## Read and choose

Open <https://miniforge-ai.github.io/miniforge/>. Each card explains the mechanism,
conditions, baggage, source evidence, product fit, effort, and a proposed experiment.
Search all cards or filter the review queue, deferred ideas, and recorded choices.

To mark an idea for adoption or table it, copy its card key and open the
[discovery workflow](https://github.com/miniforge-ai/miniforge/actions/workflows/oss-discovery.yml).
Run the `decide` action with the key, choice, and a public reason or revisit condition.
Use `reopen` to return a choice to the assessment pool. These choices persist.
Changed model IDs are reconciled against up to eight prior mechanisms per source.
Known aliases reuse the same key. Uncertain matches stay separate.
Marking adoption records intent. It does not change product code.

## Continuous operation

The weekly job runs Tuesday at 09:23 UTC. A manual `refresh` uses the same loop.
Hosted assessments use the exact main commit that started the run. To revisit
one undecided card, supply its `card_key` with `refresh`. This reserves a place
in the batch of 16 and selects its lexical matches and connected definitions
first. They may use all six shared file slots, leaving less evidence for other
cards. The same ranking and citation requirements apply to every card.
Inspection leaves review decisions and implementation settings unchanged.
The first run inspects the eight validation sources. Later runs rotate up to two
new sources from GitHub metadata searches with previously admitted sources.
Search topics rotate across workflow engines, developer tools, ETL, and agents.
The current intake admits public, active, non-fork MIT and Apache-2.0 repositories.
License notices are retained. This is a bounded discovery funnel, not global coverage.

`oss-catalog-state` stores source captures, visit times, completed model responses,
card revisions, separate product assessments, decisions, and run history. The
worker executes trusted code from `main`. It never executes code from a source
repository or the state branch. Completed results deploy through GitHub Pages.
Failed runs retain checkpoints and leave the last completed site in place.
Unsupported citation anchors reject their card; the published rejection log records why.
Successful empty batches advance discovery and retain existing cards.
The site shows its last completed refresh and links to workflow health.

Generic cards are in `catalog.json`. Product judgments live separately in
`products/miniforge/assessment.json`. The first adapter admits only Miniforge's
public GitHub snapshot. It never reads a local checkout or private repository.
A private-product adapter must have private execution and output storage.

## Configuration

| Name | Setting |
|---|---|
| `OSS_DISCOVERY_OPENROUTER_API_KEY` or `OPENROUTER_API_KEY` | Actions secret available to this repository |
| `OSS_DISCOVERY_MODEL` | Actions variable, defaults to `openai/gpt-6.1-terra` |
| `OSS_DISCOVERY_ENABLED` | Actions variable set to `true` for scheduled refresh |

Organization settings work when their access policy includes this public repo.
Use a dedicated OpenRouter key with a credit cap. Request limits are not a
provider-enforced dollar cap. At most 20 new model calls, 1.5 MB of request input,
and 16,000 output tokens per call are allowed per refresh. Source requests are
serial, spaced by a second, with a 100-request and 32 MB response budget.
If a pinned repository tree exceeds 8 MB, discovery discards the partial
download, counts the received bytes and defers that tree for 24 hours.
Other repositories remain eligible subject to the same batch budget.
Metadata checks are reused for 24 hours. Pinned captures and model outputs are
reused when their inputs match.

An interrupted model call leaves a `.pending` receipt and blocks the identical
request. Investigate that receipt before permitting a retry. Persisting the state
at job end cannot guarantee exactly-once billing after abrupt runner loss.
Explicit API rejections are recorded separately and can be retried on a later
run after configuration is fixed. Rate-limit rejections have a cooldown.
Completed cards are hypotheses from bounded static inspection. Citation checks
prove anchor integrity. They do not prove benefit, global novelty, or complete
knowledge of the target. Product review searches a commit-pinned public archive for Clojure definitions,
keywords and namespace references in component and base source files. The compressed
archive counts against the shared collection budget and is discarded after reading.
Its download limit is the smaller of 18 MB and the bytes left in this run. If the
remaining allowance cuts the transfer short, discovery records the received bytes
and stops the run without pausing the host. The next run can reuse cached sources.
The assessment records the three strongest lexical matches per idea when available.
Matches guide inspection. They cannot establish a missing capability.
Each assessment records which matches were inspected, ruled out or unresolved.
To rule out an unselected match, the assessor must give a reason specific to
that idea and path. Any unresolved match keeps the idea out of the review queue.
The product adapter also uses `capability-traces.json` to locate related code.
Each trace requires a term from every group in the title or mechanism and
names the definitions to inspect together. A missing, renamed or uninspected
definition blocks a recommendation. Only complete, unique top-level functions
in the excerpt count. An unsupported reader prefix at the top level stops the
scan conservatively. Check `unresolved_definitions` and update
the paths and names when moving those definitions.
Selected Clojure files share a per-file character budget across matching
definitions and references. Complete connected functions get space first.
Each lexical hit requires its original source context, up to 64 characters
before and 192 after the name. A bare name elsewhere cannot resolve a hit.
Other supported files, including EDN registries,
remain available for inspection. Citation checks use each complete selected file.
The model inspects excerpts from at most six files and reassesses
at most 16 recent, undecided cards per run. Older cards remain in the catalog.
Earlier product judgments retain their source and target revisions. Only the
current batch contributes to the active review queue; earlier judgments are marked stale.

## Validation

```bash
python3 -m unittest discover -s eval/oss-adoption/discovery -p 'test_*.py'
```

The tests cover model requests, checkpoint reuse, source and product citations,
review limits, persistent choices, and escaping untrusted content in the site.

### Reading the evaluation

Each projection writes `products/miniforge/evaluation.json`. Reviewers record a
scoped capability judgment and supporting symbol in `capability-audits.json`
for each ranked card and revision pair. The model never sees these labels.
The December 8 retrospective includes a known retrieval regression and partial
gaps. It cannot estimate performance on unseen ideas. Uncertain cases reduce
coverage and stay outside the resolved denominator.

Lifetime rates count distinct attempts including failures and pending work.
A retry belongs to the same attempt. Improvement requires a recorded pass on
matched regression receipts. Adoption additionally requires a matching merged
head. These measure regression outcomes, not general productivity. An empty
denominator yields null.
