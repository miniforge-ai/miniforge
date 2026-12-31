<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# N13-delta — Rule Graph Query for Policy Delivery

**Version:** 0.1.0-draft
**Date:** 2026-12-09
**Status:** Draft
**Conformance:** MUST / SHOULD
**Amends:** N13 §4, §5.4, §6.2, §7.2, §9–§11
**Related:** N1, N3, N4, N12

---

## 0. Decision Record

> **Agents SHALL receive standards rules as the result of a deterministic query over a compiled rule graph. The
> query key is the phase, the task type and the changeset. The `.mdc` frontmatter flag `alwaysApply` SHALL NOT
> decide what miniforge injects, and SHALL NOT change how a rule is enforced.**

File globs stay. They are scope data, and the query matches them against the changeset.

This delta is a proposal and is not yet approved. Today miniforge picks injected rules from `alwaysApply`,
Dewey-derived phases and a hard-coded id list. The same `alwaysApply` flag also sets a rule's default enforcement
action and severity. A delivery edit can therefore change a gate. The rules already cite each other, and nothing
reads those references.

Source: the project owner's review of miniforge-standards#110 on 2026-10-18. That review asked why rule delivery is
context injection rather than a query for related compiled rulesets. The design builds on the N13 two-tier model and
the N12 §6 query surface.

---

## 1. Purpose and Scope

This delta defines:

1. The rule graph: what it holds and how it is built (§4).
2. The named queries a phase runs against it (§5).
3. What an agent receives, and how it fetches more (§6).
4. The invariants that keep delivery from weakening enforcement (§7).
5. How the IDE path and the standards format relate to the graph (§8).

§2 records the current delivery paths with measurements. §2 is informative.

### 1.1 Non-Goals

1. No change to which rules the policy gates select. D8 records a gate pack-set gap that N4 owns.
2. No change to how Claude Code or Cursor load rules (§2.1 item 7). Those paths stay frontmatter-driven.
3. No change to the standards pin. §7.7 adds the diff that makes a re-pin reviewable.
4. No dependency on thesium-workflows. Cross-cutting infrastructure stays in miniforge.
5. No free-form Datalog for agents. Agents call named queries with bounded results.

---

## 2. Current Delivery Paths (informative)

Measured on `main` at `a16f06778` on 2026-10-19 by calling the shipped functions in a REPL. Tokens are characters
divided by 4. The run loaded 62 rules: 59 from the standards pack and 3 built-ins. No user or repo packs existed.
§2.1–§2.4 report that run. §2.5 records what main has changed since, re-checked at `21deea8fe` on 2026-12-09.

### 2.1 Paths

1. **Guidance (plan, implement).** `phase/load-guidance-addendum` keeps the 16 ids in `bootstrap-seed-rule-order`.
   It filters by phase, keeps `:rule/agent-behavior` only, and caps output at 12,000 characters. It ignores its
   context argument, so file globs and the changeset play no part.
2. **Full addendum (review, release).** `phase/load-and-filter-behaviors` injects every `:rule/always-inject?` rule
   whose phase matches. Other rules pass through `policy-pack/filter-applicable-rules`. Callers pass no `:artifact`,
   so the matched path is the empty string, and every pinned file glob fails. The addendum includes
   `:rule/knowledge-content`, the full rule body.
3. **Task type.** Callers pass the spec intent, shaped `{:type ...}`, where the filter reads `:intent/type`. Task-type
   filtering therefore never fires. No compiled rule declares task types today.
4. **Knowledge store.** `knowledge-helpers/inject-with-manifest` selects Zettelkasten notes by role tags. Rule notes
   load with empty links. `knowledge/lookup-policy-rules` searches rule notes by text, tag and Dewey prefix, but no
   agent tool exposes it. This read found no CLI run path that sets `:knowledge-store`.
5. **Enforcement.** The `:policy-verify` and `:policy-review` gates check rules per changed file. They emit one
   `gate/rule-applied` event per rule. The LLM judge runs only for semantic rules whose action is `:hard-halt` or
   `:require-approval`. Other semantic rules get status `:guidance`, and no check runs. The gates load only the
   shipped standards pack, unless the context carries `:policy-packs`.
6. **Compiler.** `mdc->rule` maps `alwaysApply: true` to `:rule/always-inject? true`. The same flag sets the default
   action (`:warn`, else `:audit`) and severity (`:high`, else `:low`). An explicit `enforcement.action` overrides
   the action. Phases come from the Dewey range, not from frontmatter.
7. **IDE.** Neither IDE reads the submodule. At `21deea8fe`, Cursor reads `.cursor/rules/**/*.mdc`, a checked-in
   copy of 17 rules, 13 of which differ from the pinned standards. Claude Code reads `.claude/CLAUDE.md`, which
   imports `agents.md`, and `.claude/rules/ui.md`, which carries its own `paths:` globs.

### 2.2 Size per Phase

| Phase | Path | Rules | Characters | ≈ Tokens | Of which rule bodies |
|---|---|---|---|---|---|
| plan | guidance | 14 | 4,977 | 1,244 | 0 |
| implement | guidance | 16 | 5,573 | 1,393 | 0 |
| verify | none | 0 | 0 | 0 | 0 |
| review | full | 28 | 177,471 | 44,367 | 168,957 |
| release | full | 24 | 146,568 | 36,642 | 139,503 |

Passing one `.clj` path as `:artifact` grows the review addendum to 209,827 characters (≈ 52,456 tokens). The
difference is the glob-scoped rules that the empty path hides.

### 2.3 Enforcement Coverage

Of 59 standards rules, 10 have an acting check: 9 semantic `:hard-halt` and 1 content-scan `:hard-halt`. Three have
a deterministic content scan that does not block. The other 46 are semantic rules with `:warn` or `:audit`, which the
gate never checks.

31 rules are enforced nowhere: no gate checks them, and no reviewer receives them.

1. 28 glob-scoped standards rules that apply at review and are not always-inject. Examples: `:std/polylith`,
   `:std/python`, `:std/rust`. `:std/rule-format` is one of them: its empty phase set matches every phase.
2. `:std/standards`, whose phases exclude review and which is not in the seed.
3. The built-ins `:400-check-existing-work` and `:420-structural-validity`. They apply at implement only, and the
   gate does not load the built-in pack.

### 2.4 Defects

1. **D1.** The 31-rule hole in §2.3.
2. **D2.** Guidance ignores the changeset. `:std/clojure` reaches implement in a Rust-only change. `:std/rust` never
   reaches implement, even in a Rust change.
3. **D3.** Delivered text carries no rule ids. A reviewer cannot cite the rule it applied, so N13 §5.2 attribution
   has no input. An agent cannot ask for more detail by id.
4. **D4.** `alwaysApply` changes enforcement. Standards#110 moved rules 210 and 211 from `alwaysApply` to globs. At
   the next re-pin, `:std/clojure` drops from `:warn`/`:high` to `:audit`/`:low`, and both rules leave the reviewer
   addendum. Rule 211 keeps its gate through an explicit `hard-halt`. Rule 210's content scan covers one pattern.
   The rest of its body loses its only enforcement.
5. **D5.** Release receives 36.6k tokens, of which 34.9k are rule bodies. The release agent writes a branch, commits
   and a PR description. It does not edit code.
6. **D6.** The corpus already cross-references itself. At standards `main`, a body scan finds 97 references between
   rules, and 31 of 59 rules cite at least one other. `foundations/self-documenting-code` cites 002, 006, 008 and
   810, among others. Nothing reads these references.
7. **D7.** Pin lag. The submodule is pinned at `72f451d`, 60 commits behind standards `main` at `b899758`. Compiling
   both and diffing shows enforcement-field changes in 4 rules: `bb-over-shell`, `clojure`,
   `clojure-exception-handling` and `header-copyright`.
8. **D8.** No single rule resolution. Delivery concatenates packs without override-by-id, so a duplicate id yields
   two entries. The always-inject branch skips `:rule/enabled?`. Delivery honors `:disabled-pack-ids` and the gate
   does not. The gate compiles each pack's checks on its own and never resolves rules across packs. The standards
   pack id is a string, while N4 §2.2 and the documented config use keywords. Applicability has two
   predicates: `filter-applicable-rules`, used by the gate and delivery, ignores `:repo-types`. The registry's
   `rule-applies?` checks it. No compiled standards rule declares repo types today.
9. **D9.** The semantic judge skips files. The batched judge drops any changed file of 50,000 bytes or more without
   a call. The gate still reports the rule `:passed`, because it counts glob applicability, not judged files.
   Fixing that report belongs to the gate (open question 8).

### 2.5 Re-check at `21deea8fe`

The standards pack now holds 63 rules. The four new ones are `ui-restraint` (060), `ruby-rails` (280),
`ruby-stratified-files` (281) and `pr-merge-gate` (723).

1. **D7.** Closed. The submodule moved to `ab861d1`, standards `main`, on 2026-12-08. The four predicted
   enforcement changes shipped with it.
2. **D1, glob part.** Closed. Review passes the changed paths as `:artifact/paths`, and release passes its file
   paths. Glob-scoped rules reach the reviewer and the releaser, and exclude globs apply. Test Obligation 1
   already passes. §2.3 items 2 and 3 still hold.
3. **D4.** It happened. `:std/clojure` is now `:audit`/`:low`. Rule 211 kept `:hard-halt` but lost always-inject.
   Both still reach review through their globs, and both stay in the seed.
4. **D5.** Release now also receives the glob-matched rules for its files, so §2.2's release size is a floor.
5. **Coverage.** 11 rules have an acting check: 9 semantic `:hard-halt` (003–009, 050, 211) and 2 content scans
   (212, 740). Three content scans do not block (210, 730, 810). The other 49 are semantic, 18 `:warn` and 31
   `:audit`. 26 rules are always-inject.
6. **Gate demotion.** The gate blocks on a judge finding only inside the forms a change edits
   (`gate.policy-pack.scope`). The governance setting `[:policy-judge :policy-judge/finding-scope]` decides how far
   that reaches inside them. Under `:edited-lines`, the default, a finding whose quoted code sits only on lines the
   change left alone does not block. Under `:edited-forms` every finding inside an edited form blocks. Under
   `:changed-files` every finding in a changed file keeps its rule's enforcement; no finding is demoted for its
   place in the file. A mistyped value fails the gate. A finding the judge grades minor does not block
   (`gate.policy-pack.demotion`).
7. **D10, new.** The semantic judge matches globs with `java.nio` PathMatcher, whose `**/*` needs a directory. A
   rule with no file globs, such as 003–009 and 050, is never judged on a root-level file like `deps.edn`. The
   gate still reports the rule `:passed`, as in D9.

---

## 3. Terms

1. **Rule graph.** A derived, read-only index over the resolved packs and the per-repo ledger.
2. **Delivery set.** What one agent session receives for one phase, task and changeset.
3. **Enforcement class.** For a rule, phase and changeset: `:gated`, `:checked`, `:judged` or `:unenforced` (§7.2).
4. **Always-on set.** Rules delivered with behavior text at plan and implement, declared as data (§7.8).
5. **Manifest entry.** Rule id, Dewey code, title and enforcement class, without behavior text.
6. **Unfold.** Fetching a rule's behavior or body by id (N12 §6.2).

The rule graph is a derived index of N1 §2.7 policy packs. A delivery set is a new part of an N1 §2.28 context pack:
ids and behavior first, bodies only on demand. It is not `:context/policy`, which carries the policy envelope.

---

## 4. Rule Graph

### 4.1 Nodes

| Node | Key | Attributes |
|---|---|---|
| rule | `:rule/id` | Dewey code, text digests and sizes, detector, action, severity, static check kind, enabled, pack, source path |
| category | taxonomy id, taxonomy version, category id | Dewey range, label |
| scope | glob, phase or task type | none |
| detector | detector kind | deterministic or semantic |

Every attribute is a projection of pack or ledger data. Whether a check acts depends on each rule's action, not on
its detector. So the static check kind (§7.7) is a rule attribute, and the shared detector node records only its
kind. Rule text, meaning title, behavior and body, resolves from
the pack by id (§4.4). The graph reads `:rule/applies-to` as the compiled map of
`:phases`, `:file-globs`, `:exclude-globs` and `:task-types`, not as the N4 §2.3 vector. `:repo-types` and
`:resource-patterns` add no edges and no filter in this delta. The gates' predicate tests neither:
`:resource-patterns` scopes a check inside `detection`, and `:repo-types` is ignored (D8). No compiled standards
rule declares either, and §5.1 carries no repository-type or resource input. Adding them to the gates and to
delivery together is for N4 (open question 7).

### 4.2 Edges

| Edge | From → To | Source |
|---|---|---|
| `:in-category` | rule → category | Dewey code |
| `:governs` | rule → glob scope | `:rule/applies-to :file-globs` |
| `:excludes` | rule → glob scope | `:rule/applies-to :exclude-globs` |
| `:applies-in` | rule → phase scope | `:rule/applies-to :phases` |
| `:applies-to-task` | rule → task-type scope | `:rule/applies-to :task-types` |
| `:checked-by` | rule → detector | `:rule/detection` |
| `:related`, `:extends` | rule → rule | declared `related` key, else body scan |
| `:supersedes` | rule → rule | N4 `:rule/deprecated-by`, when present; no compiled rule carries it today |
| `:violated-in` | rule → repo | ledger (N13 §5): counts, last timestamp |
| `:co-violated` | rule → rule | derived from the ledger (Stage 3) |

Rule-to-rule edge types reuse the knowledge component's `LinkType` values `:related`, `:extends` and `:supersedes`.

### 4.3 Edge Provenance

Each rule-to-rule edge MUST carry `:edge/source`, one of `:declared`, `:inferred` or `:derived`. Declared edges come
from frontmatter, inferred edges from a body scan, and derived edges from the ledger. Ranking MAY weight sources
differently. An inferred edge MUST record a digest of the matched text, so a scan change shows in the graph diff.

### 4.4 Build and Load

1. The step that compiles a pack (`bb standards:pack`) MUST also compile that pack's graph from the same input.
2. At load, the runtime MUST build the graph of each pack in the resolved set (§4.6) from the verified pack, then
   merge them. The function is the same one the compile step uses.
3. The build MUST be deterministic. Graph digests MUST be computed over canonical rule content and exclude
   timestamps such as `:pack/created-at`, so a recompile of unchanged rules keeps the digest.
4. Each graph MUST record the id, version and content digest of its pack, and the standards commit.
5. A shipped graph is a reviewable build output, never an authority. A matching recorded digest does not
   authenticate the graph content. The runtime MUST NOT use a shipped graph unless it is byte-identical to the
   load-time rebuild. When the two differ, the runtime MUST use the rebuild and emit `policy/graph-rebuilt`
   (§6.4). Trust comes from the signed pack (N4 §8) through the rebuild, so the graph needs no signature of its
   own. The shipped standards pack is unsigned today, and no load path verifies a signature. Until one does, the
   rebuild is only as trusted as the pack file.
6. The graph MUST NOT store rule text: no title, behavior or body. Rule text resolves from the pack by id.
7. The graph MUST NOT be edited by hand. Corrections go to the standards source or the compiler.
8. The graph SHOULD ship as a separate artifact beside its pack, `packs/<pack>.graph.edn`. Pack bytes then stay
   unchanged, and the §7.7 diff can show graph changes.

### 4.5 Storage and Runtime

Queries MUST be pure functions over in-memory data in the `policy-pack` component. They MUST run under both
Babashka and the JVM, because the CLI project runs on Babashka without the Datalevin pod. The standards graph is
small: 63 rules and about 100 rule-to-rule edges. The ledger is per-repo runtime state (N13 §5.3), kept under a
gitignored path. A store built on the existing `datalevin` component MAY serve the cross-repo stage (N13 §6) in Fleet.

### 4.6 One Resolver

Delivery and classification MUST consume one resolved rule set from one `policy-pack` function. That function
applies the pack set, `:disabled-pack-ids` with one normalized id type, N4 §5.3.2 conflict resolution and
`:rule/enabled?`. Today's `resolve-rules` differs from N4 §5.3.2. It keeps the later pack's fields, where N4 keeps
the owning pack's, and it escalates the action as well as the severity. Applicability MUST use one predicate for
the `:rule/applies-to` fields of §4.1, the one the gates use. Delivery then never filters on a field the gates
ignore, or the reverse. This fixes D8 for delivery. Whether the gates adopt the same pack set, or filter on
`:repo-types` or `:resource-patterns`, is for N4 (open question 7).

---

## 5. Queries

Every query takes and returns data. The same inputs, graph digest and ledger snapshot MUST give the same output.

### 5.1 `delivery-set`

```clojure
{:phase        keyword                          ; :plan :implement :review :release
 :task-type    keyword                          ; one defined field of the task intent
 :repo         string                           ; ledger key
 :changeset    [{:path string :action keyword}] ; empty at plan
 :scope-paths  [string]                         ; intent scope, files-in-scope, explore results
 :repo-paths   [string]                         ; tracked files, passed in by the caller
 :failed-rules [keyword]                        ; ids failed by the prior attempt's gate or review
 :always-on    [keyword]                        ; resolved always-on ids: defaults plus repo edits (§7.8)
 :enforcement  {:gate-checks {keyword {:check keyword :rule/digest string :paths [string]}}
                :reviewer?   boolean}           ; an LLM reviewer runs for this changeset
 :budget       {:behavior-tokens int :manifest-tokens int}}
```

`:enforcement` is a snapshot of the enforcement context. The caller builds `:gate-checks` from the pack set the
policy gates load, with the §7.2 predicates. Each entry gives the check kind, `:acting` or `:non-acting`. It also
gives the content digest of the rule definition the gates evaluate, and the changed paths the check covered.
Classification MUST credit a check only when that digest equals the digest of the resolved rule (§4.6). A missing
entry or a digest mismatch means no check. A repo override under the same id therefore never inherits the shipped
rule's gate. The snapshot keeps both queries pure while their output depends on gate coverage and reviewer
availability.

At review and release, `:changeset` MUST come from the artifact resolution the policy gates use. It MUST NOT come
from `:files-in-scope`, which describes intended scope rather than the change. An empty resolved changeset stays
empty at those phases. Today review (`resolve-implement-artifact`), release (`release-file-paths`) and the gates
(`policy-artifact`) each resolve the artifact their own way.

The query runs these steps in order:

1. **Candidates.** Keep resolved rules whose phase and task type match. Keep a file-scoped rule only when a glob
   matches a path. At review and release, paths are the changeset only. At plan and implement, paths are the
   changeset; when it is empty, the scope paths; when those are empty, the repo paths. A scope path naming a
   directory MUST expand to the repo paths under it before matching. A file glob never matches a bare directory.
   Every applicability test, globs included, MUST use the gate's predicate (§4.6). At plan and implement, always-on
   rules bypass phase, task and file filtering. At review they are filtered like any rule. At release they are not
   delivered (§6.3).
2. **Classify.** Compute each candidate's enforcement class (§7.2).
3. **Rank.** Always-on rules come first, then failed rules, then rules one edge from a failed rule. Next comes ledger
   rank (N13 §5.4), once the ledger is confident. Ties break on the number of matching paths, then on citations from
   other candidates. Then come the bootstrap prior and rule id. The prior is the order of
   `bootstrap-seed-rule-order`, which maps N13 Appendix A to rule ids, held as data (§9 item 2).
4. **Fit.** Emit behavior text in rank order up to the behavior budget. Emit the remaining candidates as manifest
   entries up to the manifest budget. Put the rest in `:overflow`, which the push block shows as a count (§6.1).
   The behavior budget defaults to N13 §4.5's `:guidance/max-tokens`. No code reads that key yet; today's cap is
   the private `guidance-max-chars`, 12,000 characters.

Edges shape rank and serve the `related` query. The push block lists candidates only, so an edge never pulls an
out-of-scope rule into a prompt.

The output map has the keys `:always`, `:selected`, `:manifest`, `:overflow`, `:graph/digest` and `:packs`. Each
entry carries its id, Dewey code and class. It also carries the reason it matched: a glob, phase, failure or edge.
`:overflow` holds entries of the same shape, so `policy/guidance-delivered` (§6.4) can record each overflowed
rule's placement and class. Only the push block reduces overflow to a count.

Budget rules:

1. Every candidate MUST appear in the output as behavior text, a manifest entry or an overflow entry. The push
   block shows the overflow entries as a count (§6.1).
2. Always-on rules MUST NOT be cut. If they alone exceed the behavior budget, loading MUST fail with a configuration
   error.
3. Failed rules MUST NOT be cut. When they push past the budget, the block exceeds it, and the delivery fact records
   the excess.
4. At review, the fit step MUST NOT cut. §7.3 requires every applicable rule. Overflow uses the reviewer's
   multi-session split (§7.4).

### 5.2 Other Queries

The classification context is `{:phase :task-type :changeset :enforcement}`, with the meanings of §5.1. A class
depends on all four: the same rule can be `:gated` for one changeset and `:judged` for another (§7.2 item 4).

| Query | Input | Output |
|---|---|---|
| `rule` | `:id`, `:detail` (`:behavior` or `:body`) | text at the pinned pack version; explicit not-found |
| `related` | `:id`, `:hops` (1–2), `:edge-types` | entries with edge type and source |
| `rules-for-paths` | `:paths`, classification context | manifest entries; for a new file type met mid-task |
| `search` | `:text`, `:dewey-prefix`, classification context | manifest entries; lexical match |
| `enforcement-classes` | classification context | class for every applicable rule (§7) |

Every query that returns manifest entries MUST take the full classification context, because each entry carries a
class. The pull tools (§6.2) MUST bind that context from the session's delivery, never from the agent. The agent
supplies only the lookup terms. `rules-for-paths` classifies against the session's changeset, not against
`:paths`. `search` matches its text against title, behavior and body.

---

## 6. Delivery

### 6.1 Push Block

Example for implement on a Clojure change:

```text
## Policy rules (miniforge/standards@2026.08, graph 3f2a91)
Cite rule ids in findings. Fetch detail with rules_get(id).

Always on (8 rules; 1 shown):
- [std/localization 050, gated] <behavior>
For this changeset (3 files under components/**/src):
- [std/clojure-exception-handling 211, gated] <behavior>
- [std/clojure 210, checked] <behavior>
Also applicable (ids only):
- std/polylith-tool 312, judged: Polylith tool usage
+4 more: rules_for_paths(paths)
```

1. Every delivered rule MUST show its id. This fixes D3.
2. The block MUST name each rule's pack and version, the phase's tier, and the graph digest. This is the
   N13.PI.1 provenance record: origin, tier and version per rule.
3. The always-on part SHOULD be byte-stable across sessions, so it can sit in a cached system-prompt prefix.

### 6.2 Pull Tools

The MCP context server adds four tools to the six in `tool-registry.edn`: `rules_get` (`rule`), `rules_related`
(`related`), `rules_for_paths` (`rules-for-paths`) and `rules_search` (`search`). Each result MUST be bounded in
size. The push block MUST be complete without the tools, since every candidate is listed or counted. An agent CLI
without MCP loses detail, not coverage. The tools supersede the `lookup_policy` plan in
`work/knowledge-mcp-query.spec.edn`. That plan backs its tool with a new `policy-pack/query-rules`, and neither
exists. The separate `knowledge/lookup-policy-rules` searches rule notes, and no tool exposes it.

### 6.3 Per Phase

| Phase | Tier | Delivery |
|---|---|---|
| plan | guidance | always-on behavior; ranked candidates over the scope paths |
| implement | guidance | always-on; changeset candidates; failed rules with behavior |
| verify | none | gates only; no agent addendum |
| review | enforcement | every rule applicable to the changeset, matched per file, with behavior; bodies per §7.4 |
| release | guidance | rules about the branch, commit or PR (Dewey 7xx with `:release`), behavior only |

Main already passes the changed paths to review, which closed the glob part of D1 (§2.5 item 2). Per-file
matching adds which file each rule matched, for attribution. The release narrowing
fixes D5. The releaser writes the branch, commits and PR text after review has run. Rules about those artifacts
(710, 715, 721, 722) therefore have no reviewer. They are `:unenforced` for release artifacts until a release-phase
check exists (open question 6).

### 6.4 Facts

This delta defines no payload. It needs four facts, whose payload contracts MUST be registered in N3 before Stage 1
code:

1. `policy/guidance-delivered`: delivered ids, each one's placement (behavior, manifest or overflow) and class.
2. `policy/rules-queried`: each pull-tool call, with the query and the returned ids.
3. `policy/rule-unenforced`: each applicable rule classed `:unenforced` (§7.3).
4. `policy/graph-rebuilt`: a shipped graph that differs from its load-time rebuild (§4.4 item 5), with the pack id
   and version and both digests.

---

## 7. Composition with Enforcement

### 7.1 Separation

The rule selection of `:policy-verify` and `:policy-review` MUST NOT read the graph, the delivery set or the ledger.
Those gates evaluate the complete applicable set (N13 §2.1). Coverage checks run in a separate gate (§7.3).

### 7.2 Enforcement Classes

| Class | Meaning |
|---|---|
| `:gated` | The gates load the rule and run a check with `:hard-halt` or `:require-approval` |
| `:checked` | The gates load the rule and run a deterministic check whose findings do not block |
| `:judged` | No check runs: the gate reports `:guidance` (N3 `gate/rule-applied`), or the gates do not load the rule |
| `:unenforced` | A rule that needs review (item 5) and that no reviewer receives for this changeset |

Classification covers every resolved rule (§4.6), not only the rules the gates load. It reads gate coverage and
reviewer availability from the `:enforcement` snapshot (§5.1).

1. The gate's predicates for whether a check runs MUST move into the `policy-pack` interface. Today they live in
   `gate.policy-pack.rules`, some public and some private, and none is in that interface. Gate and graph then
   call one definition.
2. A rule from a pack the gates do not load is `:judged` at best. The built-ins `:400-check-existing-work` and
   `:420-structural-validity` are examples. Both apply at implement only, so both are `:unenforced`. A rule whose
   resolved definition differs from the one the gates check is also `:judged` at best (§5.1).
3. A rule is applicable when it applies to the changeset at any phase of the run. A rule that needs review (item
   5) and whose phases exclude `:review` has no reviewer, so it is `:unenforced`. `:std/standards` is an example.
4. A rule is `:gated` or `:checked` only for the paths its check covered. If the check skipped an applicable changed
   path, as the judge does for large files (D9), the rule is `:judged` for that changeset.
5. A rule needs review unless one check covers all of it. A deterministic detector covers only its pattern, and
   the rest of the rule reaches only the reviewer. So every `:checked` and `:judged` rule needs review, and so
   does a `:gated` rule whose blocking check is deterministic. `:std/clojure` (210) and `:std/bb-over-shell` (740)
   are examples: 740's scan blocks one shebang pattern and leaves shims and bootstraps to review. A `:gated` rule
   checked by the semantic judge against its full text needs no review. The detector kind comes from the rule
   (§4.1), so the need is tracked apart from the action, and a blocking check never hides it.
6. `:gated` means the check can block, not that every finding does. The gate demotes some judge findings (§2.5
   item 6).

The classes describe what the gate does today, including semantic rules gated by an LLM judge. N13 §8 describes
which rules should gate. This delta changes neither.

### 7.3 Pruning and Coverage

Authoring phases MAY show a rule as a manifest entry or count it in the overflow, without behavior text. That is safe
only because review and the gates still hold the rule.

1. Review delivery MUST include, with behavior text, every applicable rule that needs review (§7.2 item 5).
2. Each applicable `:unenforced` rule MUST produce a `policy/rule-unenforced` fact. It MUST NOT be reported as passed.
3. A review without an LLM backend makes every applicable rule that needs review `:unenforced`.
4. A separate `:policy-coverage` gate reads the classes and the facts. In Stage 1 it reports only.
5. From Stage 2, `:policy-coverage` MUST fail closed on an `:unenforced` rule unless a recorded waiver names it. The
   switch waits until a reference workload shows zero `:unenforced` rules.

### 7.4 Reviewer Inputs Are Enforcement Inputs

Moving reviewer rule bodies behind `rules_get` MUST wait for a calibration result from the `policy-calibration`
component. Judge recall with on-demand bodies MUST be non-inferior to recall with full bodies on a fixed review set.
Until then, the bodies of rules that need review stay in the reviewer prompt. Overflow keeps the existing
multi-session split in `review-session-systems`. That split MUST cut on rule boundaries, so each rule's id stays with
its text. Today it cuts on blank-line paragraphs (`agent/reviewer/addendum.clj`), so a rule can span two sessions.

### 7.5 Correction to N13 §9

N13 §9 says a pruned rule can never escape enforcement. That holds only for rules that need no review (§7.2 item 5).
For the others, the safety net is review delivery (§7.3). Ledger demotion (N13 §5.4) and cross-repo demotion (N13
§6.2) MUST NOT remove such a rule from review delivery.

### 7.6 Frontmatter Decoupling

The end state: the compiler takes enforcement action and severity only from explicit fields, and a change to
`alwaysApply` alone changes no gate outcome. The migration runs in two steps, so no rule weakens on the way.

1. Stage 1. The compiler MUST read an explicit `severity` frontmatter field; today it reads none. Action and
   severity are decided separately, each from its explicit field when present. Without one, today's derivation
   stays. Action is `:warn` under `alwaysApply: true`, else `:audit`. Severity is `:high` for a `:hard-halt` action
   or under `alwaysApply: true`, else `:low`. The compiler warns for each derived value, and the §7.7 diff shows any
   change those values cause.
2. Stage 2. After standards declares `enforcement.action` and `severity` on every rule, and miniforge re-pins, the
   compiler MUST NOT derive either value from `alwaysApply`.

An explicit action alone does not hold severity. With `enforcement.action: warn` and `alwaysApply: false`, today's
compiler yields `:warn`/`:low`. D4's downgrade of `:std/clojure` shipped in the December re-pin with no such diff
(§2.5 item 3). Restoring `:warn`/`:high` takes explicit `enforcement.action: warn` and `severity: high` upstream,
after Stage 1 compiler support.

### 7.7 Pack Diff

Any change to a compiled pack MUST attach a rule-by-rule diff, whether from a pin bump or a compiler change. The
diff covers action, severity, detector, applies-to, always-on membership and static check kind. The static check
kind is the check the gates would run if they load the rule: `:acting`, `:non-acting` or none. It depends on pack
data only. The diff MUST NOT report per-run enforcement classes, which also depend on the changeset and the
enforcement snapshot. The October 2026 pin
analysis produced this diff by hand. It becomes a build output.

### 7.8 Always-On Set

The always-on set MUST be declared as data in miniforge, with a reason per entry. It MUST NOT be inferred from
`alwaysApply`. At plan and implement, always-on rules reach the agent whatever the phase, task or file scope. A
repo MAY add entries in `.miniforge/config.edn`; removing one MUST record a reason there. The caller resolves the
defaults and the repo's edits and passes the result to `delivery-set` as `:always-on`, so the query reads no
configuration. The v0 proposal follows. Its behavior text totals 3,054 characters, about 764 tokens.

| Rule | Dewey | Reason |
|---|---|---|
| `:std/localization` | 050 | `:hard-halt` on user-facing text; in today's seed |
| `:std/result-handling` | 003 | `:hard-halt` on any source change; a miss costs a repair cycle |
| `:std/validation-boundaries` | 004 | same |
| `:std/exceptions-as-data` | 005 | same |
| `:std/named-constants` | 006 | same |
| `:std/config-as-data` | 007 | same |
| `:std/no-dead-code` | 008 | same |
| `:std/self-documenting-code` | 009 | same |

---

## 8. IDE Path and Standards Format

The `.mdc` frontmatter stays the IDE contract. Miniforge reads `globs` as file scope, with the IDE's meaning.
Miniforge reads `alwaysApply` only for enforcement defaults during migration (§7.6) and for a drift note. The
compiler prints that note when the IDE's always-apply set and miniforge's always-on set differ.

A separate standards PR SHOULD add two things to the rule format. First, a `related:` list of rule paths with an
optional edge type. Second, an explicit `enforcement.action` and severity on every rule. Neither reaches miniforge
until the re-pin. Stage 1 works on the pinned content, using inferred edges.

On main, the gates and delivery match globs with `registry.support/glob-matches?`. The semantic judge and the
compliance scanner use `java.nio` PathMatcher. Both differ from IDE matchers at edges. With the regex function,
`**/*` matches the empty path, and a brace glob such as `**/*.{clj,cljc}` matches nothing. PathMatcher supports
braces, but its `**/*` needs a directory (D10). The graph, the gates, the judge and the scanner MUST share one
function. The compiler MUST reject a glob that this function cannot match as written.

---

## 9. Relationship to Existing Work

1. **N13 §4.1 and §4.3.** `delivery-set` covers static scope and changeset relevance. Changeset relevance moves from
   N13 Stage 4 (MAY) into this delta: review and release in Stage 1, authoring phases in Stage 2.
2. **N13 §7.2.** `bootstrap-seed-rule-order` moves from code to data. It becomes the rank prior, not the filter.
3. **N12 §6.** The pull tools are the query surface for policy content. The unfold target is the pack rule at the
   pinned version.
4. **Knowledge component.** Rule notes loaded by `load-rules-from-directory` are a second copy of rule text. The
   graph adds no third copy. See open question 3.
5. **thesium-workflows.** Its `kg-mcp-tools` lookup by id and full-text search map to `rules_get` and
   `rules_search`. Miniforge takes no dependency. `kg.datalog_query` has no counterpart (§1.1).

---

## 10. Conformance Staging

1. **Stage 0 (this delta).** Spec and index entry. Register the §6.4 facts in N3 before Stage 1 code.
2. **Stage 1 (MUST).** Build the resolver, the graph, `delivery-set` and `enforcement-classes`. Match per file at
   review and release, and show ids in every block. Declare always-on as data. Emit `:unenforced` facts through a
   reporting coverage gate. Add §7.6 step 1 (explicit `severity`, warnings) and the §7.7 diff. Delivery is push
   only. Plan and implement filter candidates by the seed list plus the always-on set.
3. **Stage 2 (SHOULD).** Pull tools. Plan and implement switch to `delivery-set` with the seed as prior. Manifest
   and overflow output, release narrowing, fail-closed coverage (§7.3), and §7.6 step 2.
4. **Stage 3 (SHOULD).** Ledger rank (N13 Stage 2), `:co-violated` edges, and reviewer bodies on demand after §7.4
   calibration passes.
5. **Stage 4 (MAY).** A cross-repo graph store for N13 §6 promotion.

Stage 1 grows the review prompt for code changes (§2.2: about 52k tokens for one `.clj` file). The existing
multi-session review split absorbs that until Stage 3.

---

## 11. Metrics

These extend N13 §10:

1. `policy/rules-by-class`, per run and phase.
2. `policy/unenforced-count`, with a target of zero.
3. `guidance/injected-tokens`, per phase, split into always-on, selected and manifest.
4. `policy/query-count`, per rule id.
5. `review/attributed-findings-rate`, the share of reviewer findings that cite a rule id.

---

## 12. Open Questions

1. Membership of the v0 always-on set (§7.8).
2. The field that carries task type into `delivery-set` (§2.1 item 3).
3. Whether to retire knowledge-store rule notes or make them views over the graph.
4. The non-inferiority margin and review set for §7.4.
5. Plan-phase scope when the intent names no paths. All tracked files may be too broad.
6. A release-phase check for branch, commit and PR rules (§6.3).
7. Whether the gates should load the same pack set as delivery (D8, §4.6). That change belongs to N4.
8. What the gate reports when the judge skipped some applicable files (D9, D10). N3 defines `:passed` as evaluated
   and clean, so a rule with no judged file already may not report it.

---

## 13. Conformance Requirements

| ID | Level | Stage | Requirement |
|----|-------|-------|-------------|
| N13D.RG.1 | MUST | 1 | Build graphs deterministically from verified packs at load; use no unverified shipped graph (§4.4). |
| N13D.RG.2 | MUST NOT | 1 | Store rule text in the graph, or edit the graph by hand (§4.4). |
| N13D.RG.3 | MUST | 1 | Resolve rules for delivery and classification with one `policy-pack` function (§4.6). |
| N13D.RG.4 | MUST | 1, 2 | Select delivered rules with `delivery-set`: review and release in Stage 1, plan and implement in Stage 2 (§5.1, §10). |
| N13D.RG.5 | MUST | 1, 2 | Account for every candidate as behavior, manifest entry or overflow entry, on the RG.4 schedule (§5.1). |
| N13D.RG.6 | MUST | 1 | Show the id of every delivered rule, plus pack versions, tier and the graph digest (§6.1). |
| N13D.RG.7 | MUST | 1 | Match review and release rules per changed file, with the gate's glob function (§5.1, §8). |
| N13D.RG.8 | MUST NOT | 1 | Let `:policy-verify` or `:policy-review` rule selection read graph, delivery set or ledger (§7.1). |
| N13D.RG.9 | MUST | 1 | Deliver every applicable rule that needs review to review, with behavior text (§7.2, §7.3). |
| N13D.RG.10 | MUST | 1 | Emit `policy/rule-unenforced` for each applicable `:unenforced` rule; never report it passed (§7.3). |
| N13D.RG.11 | MUST | 2 | Fail `:policy-coverage` closed on an unwaived `:unenforced` rule (§7.3). |
| N13D.RG.12 | MUST NOT | 3 | Move reviewer rule bodies on demand before calibration shows non-inferior recall (§7.4). |
| N13D.RG.13 | MUST NOT | 2 | Derive enforcement action or severity from `alwaysApply` (§7.6). |
| N13D.RG.14 | MUST | 1 | Attach a rule-by-rule diff to every change of a compiled pack (§7.7). |
| N13D.RG.15 | MUST | 1 | Declare the always-on set as data with a reason per entry, and never trim it to fit (§5.1, §7.8). |

### 13.1 Test Obligations

Each obligation names the stage from which it applies.

1. Stage 1. A one-file `.py` changeset puts `:std/python` in review delivery. A Clojure-only changeset does not.
2. Stage 2. At implement, with an empty always-on set, a one-token budget and no pull tools, every candidate
   appears as a manifest entry or an overflow entry. `policy/guidance-delivered` records each overflowed id with
   its class.
3. Stage 2. At implement, with a non-empty always-on set and a one-token budget, loading fails with a configuration
   error.
4. Stage 1. A fixture rule with explicit `enforcement.action: warn` and `severity: high` keeps `:warn`/`:high`
   when `alwaysApply` flips. A fixture rule without explicit values gets a compiler warning and a §7.7 diff entry.
5. Stage 2. Both fixtures in item 4 keep their action and severity when `alwaysApply` flips.
6. Stage 1. A review without an LLM backend emits `policy/rule-unenforced` for each applicable rule that needs
   review, `:std/bb-over-shell` included when a changed script mentions `bb`. It reports none of them as passed.
7. Stage 1. The same inputs, graph digest, enforcement snapshot and ledger snapshot give byte-identical output.
   Inputs include the resolved always-on set.
8. Stage 1. `:policy-verify` and `:policy-review` verdicts are identical with the graph present and absent.
9. Stage 1. A recompile of unchanged rules keeps every graph digest.
10. Stage 1. A shipped graph edited to drop a rule is not used; the load-time rebuild is, and
    `policy/graph-rebuilt` is emitted.
11. Stage 1. A repo override of a gated rule id with a non-acting detector is not classed `:gated`.
12. Stage 1. An empty review changeset selects no file-scoped rule and reports no file-scoped rule `:unenforced`.
13. Stage 1. A semantic `:hard-halt` rule whose only changed file exceeds the judge's size limit is `:judged` and
    reaches review delivery.
14. Stage 2. At plan, with an empty changeset, the scope path `components/knowledge/src` selects `:std/polylith`.
    Its glob `components/**/*.clj` matches the `.clj` files under that directory, not the directory itself.

---

## Annex A — Measurement Method (informative)

The §2.2 sizes come from `agent-behavior/load-all-rules`, `load-guidance-addendum` and `load-and-filter-behaviors`.
Each phase was called with `{:task {:task/intent {:intent/type :implement}}}`. Production callers pass a different
shape (§2.1 item 3). No rule declares task types, so the sizes match either way. The §2.3 classes come from
`policy-pack/resolve-detector` and each rule's enforcement action.

The D6 count is a regex scan of `.mdc` bodies at standards `b899758`. It matches backticked `category/slug` paths and
three-digit Dewey references, and drops self-references. A parenthesized three-digit number that is not a rule
reference also matches, so 97 is an upper bound.

The D7 diff compiled both standards commits with `mdc-compiler/compile-standards-pack`. It compared severity,
action, always-inject, detector and globs per rule.

---

**Version History:** 0.1.0-draft (2026-12-09), initial proposal. §2 was measured on 2026-10-19, and §2.5 re-checks
it against main.
