<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(effect-transaction): sign allowing envelopes at mint; refuse unsigned envelopes at commit

PR #2275.

## Overview

The decision envelope that allows an effect is signed by the runtime key when it is minted for that effect, kept on the
durable proposal, and verified at commit. Stacked on #2270 (signed grants) and #2269 (runtime-signing); retarget as
those merge.

## Motivation

An effect record held only the envelope id. A record written outside the runtime could name any envelope id, and commit
never looked at the envelope, so the record did not show that the runtime ever decided to allow the effect.

## Changes in Detail

1. `DecisionEnvelope` gains optional `:envelope/signature` (64 hex). Envelopes that do not authorize an effect (phase
  gates) stay unsigned and valid.
2. effect-transaction `sign-envelope` signs an envelope with the runtime key; when the key cannot load, or a field
  holds a value the signer cannot encode (a lone surrogate in an obligation detail), the envelope stays unsigned and
  commit refuses it. `envelope-signed?` verifies one. The signature covers `:envelope/at` as an Instant truncated to
  the millisecond, so the OPSV PR receipt's copy of the envelope, whose `:envelope/at` is a millisecond
  `java.util.Date`, still verifies when phase-opsv publishes it as `:opsv/decision-envelope`.
3. `propose!` takes `:envelope` and keeps it on the record as `:effect/envelope`. The codec writes its `:envelope/at` as
  ISO text, like the record's own timestamps; a nested `Instant` was written as `#object[...]` and the record did not
  read back.
4. `propose!` also signs the record's binding (`:effect/signature` over effect id, class, grant id, envelope id,
  envelope and proposal), so a signed envelope copied into another record, or a proposal changed in the store after it
  was recorded (a swapped deploy YAML), does not commit.
5. Commit refuses with `:failed`, outcome `:envelope-unsigned`, when the proposal's envelope is missing, names another
  id than `:effect/envelope-id`, does not allow, or does not verify, or when the binding does not verify. The check is
  in `authorization/evaluate`, right after the grant signature check, so every commit path runs it: `commit!` and both
  arities of `commit-current!`. Release effects committed with `:authority/unenforced` are not checked, as before.
6. Mint sites, each signing the envelope it returns: merge (`pr-lifecycle/merge_authority`) and deploy
  (`phase-deployment/deploy_authority`) sign what `gate/decide` returns in `prepare`; OPSV signs in
  `phase-opsv/governance_evaluation/decision`, the one OPSV mint site on main, from which PR actuation
  (`governance/evaluate`), experiment preflight, recovery-plan admission and recovery-effect admission all take their
  envelope. Proposal sites pass that envelope to `propose!`: `merge_transaction/propose!`,
  `deploy_transaction/propose!`, `opsv-actuation/execution/propose!` (OPSV PR creation), and
  `phase-opsv/boundary/kubernetes_forward_transaction/execute!` (the OPSV Kubernetes effects main commits: load
  creation, load start, replica trial and baseline restoration).
7. `propose!` returns an `:invalid-input` anomaly, recording nothing, when the binding cannot be encoded losslessly (a
  char, a path, a lone surrogate, nesting past 64 levels), instead of throwing; merge and deploy then take their anomaly
  path and revoke the grant they issued.
8. `docs/architecture/rfc-ariadne-adoption.md` gains an implementation-status section: what "runtime-signed" means as
  built (one HMAC key, not public-key signatures), what is signed and where it is verified, which "attested" items
  remain targets, and the known limits, including that `:effect/state` and `:effect/observed` are outside the binding
  signature.
9. Review fix: `propose!` stores the envelope with `:envelope/at` as an Instant truncated to the millisecond and binds
  it in that form. `bind` applies `normalize-at`, the function the envelope signature already used, so the stored
  record, the binding and the envelope signature hold one value. Before, a `java.util.Date` `:envelope/at` was bound as
  a Date (`#date` in the canonical encoding) while the store reads the field back as an Instant (`#inst`), so the
  unchanged proposal failed commit as `envelope-unsigned`. `propose!` now returns the record the store reads back. A
  sub-millisecond Instant is stored truncated; the envelope signature never covered those digits.
10. Review fix: the store refuses a new record whose bytes would not read back unchanged, returning `:invalid-input`
  (subtype `:anomalies.effect-transaction/unstorable`) before writing anything. The new `stored_bytes` namespace holds
  the store's encoder and decoder; `create!` writes the bytes `lossless` returns, which prints the record's wire form
  and returns the bytes only when they read back equal. This covers each value whose printed form reads back as
  another value (the symbols `nil`, `true` and `1`, a Float, a lone surrogate, a symbol or keyword holding a space).
  Before, such a proposal was recorded; commit then refused it as `envelope-unsigned`. A non-`inst?` instant field in a
  new record is now `:invalid-input` instead of a write `:fault`. Item 17 applies the same check to lifecycle changes
  (`replace!`).
11. Merge with main after #2753: the store's text now comes from `wire-text`, which prints every instant as `#inst`,
  reads it back as an Instant and fixes the printer bindings. `stored_bytes` prints and reads through it, and
  `persist!` normalizes a record's instants before encoding and returns the normalized record, as main does. An
  Instant outside an instant field now reads back as written, so a proposal holding one is recorded, not refused.
  Because the store now reads every nested java.util.Date back as an Instant, `bind` signs the record with its
  instants normalized the same way. Without that, the OPSV PR proposal, which holds a copy of its envelope whose
  `:envelope/at` is a Date, failed commit as `envelope-unsigned` (26 assertions in `phase-opsv/pr_boundary_test`).
  A new test proposes and commits such a proposal; the mutant without the normalization fails it.
12. Review fix: `bind` checks the record against the store's bounds before it normalizes the record's instants, so a
  proposal nested past the depth bound returns `:invalid-input` and records nothing, instead of overflowing the stack
  in the walk (item 13 gives the check). The four rebound integration checks now sign the changed record's binding
  again, as `propose!` would, so they reach the provider's own proposal check and assert its refusal
  (`:unknown-outcome`, no mutation).
13. Merge with main after #2772: `persist!` first refuses a record nested past `wire-text/max-depth` or holding more
  than `wire-text/max-parts` parts, before anything walks it, then normalizes and encodes it as item 11 says. The
  round-trip check in `stored-bytes/lossless` reads the bytes back through an EDN reader with no depth bound, so it
  runs after that check. Main's `write-record!`, which printed the record itself, is gone: `stored_bytes` makes the
  bytes. `bind` now uses the same check, `wire-text/past-bound`, and the same refusal, `wire-text/bound-refusal`
  (`too-deep` or `too-large`), so a proposal past a bound is refused by `bind` exactly as the store would refuse it.
  The depth check item 12 first added to runtime-signing, `within-depth?`, walked an infinite sequence nested under
  the bound forever, and is removed: runtime-signing is unchanged from main.
14. Review fix: `wire-text/past-bound` also returns `:name` for a symbol or keyword whose printed text does not read
  back as itself. The printer writes a name's text unescaped. A symbol spelled as 100,000 brackets passed the depth
  bound as one part, but printed as 100,000 nested vectors. The round-trip read in `lossless` then overflowed the
  stack, and `propose!` threw StackOverflowError. A lifecycle write stored such a name, and each later read of the
  record overflowed. Text that starts with whitespace or an EDN reader macro character is refused unread. Any other
  text reads as one token without recursing, so a name holding more than one token reads back as another value.
  `bound-refusal` returns `:invalid-input` with subtype `:anomalies.effect-transaction/unreadable-name` and the catalog
  message `:store/unreadable-name`. `persist!` and `bind` run this check first, so creates, lifecycle writes and
  binding all refuse such a name. A string prints quoted, so the same brackets in a string are still stored. The
  helpers `proposal-holding` and `propose-in-new-store!` move from `depth_bound_test` to the shared `fixtures`.
15. Review fix: `past-bound` also returns `:plain` for a part that is not plain EDN data. Plain data is nil, a boolean,
  string, character, symbol, keyword, UUID, `inst?` value or number. It also covers the maps and collections the walk
  descends into, Java ones included. The walk counted an atom, an exception or a tagged literal as one part, but the
  printer writes each as nested forms. A bracket symbol inside one overflowed the reader, as in item 14. Numbers are
  limited to the classes the reader also makes, since any other Number prints its own `toString`. A record is refused
  too: it prints as `#name{...}`, which the store never reads back. The refusal is `:invalid-input` with subtype
  `:anomalies.effect-transaction/not-plain-data` and catalog message `:store/not-plain-data`. No proposal or
  observation built in the calling components holds such a value; their suites pass unchanged (Testing item 8).
16. Review fix: `read-file` catches StackOverflowError and returns the existing `read-failed` anomaly. The store bounds
  what it writes, but a foreign or tampered file can nest deep enough to overflow the EDN reader. Before, the error
  escaped `read-record`, `list-records` and every transition that reads the current record. This is the component's
  one StackOverflowError catch, at the parser boundary for bytes from disk. `lossless` reads back only bytes the store
  just printed from checked data, so it has no such catch. It catches Throwable and matches the class by name,
  rethrowing anything else unchanged. Babashka 1.12.215, the declared minimum, cannot resolve the class symbol.
17. Review fix: lifecycle writes get the round-trip check too. `replace!` refuses, as `create!` does, a record whose
  bytes would read back as another record. The refusal is the `:invalid-input` `unstorable` anomaly, and nothing is
  written. Before, a Float such as 0.1 was stored as a Double of another value, and a lone surrogate as `?`. A fired
  effect whose outcome is refused stays `:committing`, which `reconcile!` can settle. `persist!` now always uses
  `lossless`, so `stored-bytes/encode` is removed.
18. Review fix: `past-bound` also returns `:surrogate` for a string, character, symbol or keyword holding an unpaired
  UTF-16 surrogate. UTF-8 cannot encode one. The refusal has subtype `:anomalies.effect-transaction/unpaired-surrogate`
  and catalog message `:store/unpaired-surrogate`. It comes before anything prints the record, on create, lifecycle
  write and `bind`.

## Testing Plan

1. `signed_envelope_test`: a proposal with no envelope, an unsigned one, one naming another id, a signed refusing one,
  and one altered from deny to allow after signing all record `:failed` with outcome `envelope-unsigned` without running
  the effect; a record whose proposal is swapped, or whose envelope is replaced by another signed one, in the store
  after propose is refused the same way; a signed allowing envelope commits (positive control); a signed envelope with
  an `Instant` survives the store and still verifies; a proposal whose title is a char or a lone surrogate returns
  `:invalid-input` and records nothing; an envelope whose obligation detail is a char or a lone surrogate is returned
  unsigned instead of throwing, and `propose!` with it returns `:invalid-input`; an envelope signed with a
  sub-millisecond `Instant` still verifies after `:envelope/at` becomes a millisecond `Date`.
2. Updated fixtures to propose with a signed allowing envelope: effect-transaction `fixtures/propose-merge!`,
  opsv-actuation `execution_fixtures/allowing-envelope`, the `opsv-provider-test` fixture CI runs explicitly, and in the
  miniforge project's integration tests `opsv_commit_fixtures/proposal` (shared by the load and replica provider
  fixtures) and `kubernetes_effect_record_fixtures/propose!`, which takes the audit fixture's actual decision.
  opsv-actuation `execution_fixtures/propose-altered!` passes that envelope too, so each case in
  `malformed-durable-payload-never-reaches-provider-test` and `governance-corruption-is-refused-test` reaches, and
  asserts, the check it names: the stored-payload check, or the grant scope recheck (`scope-mismatch`) for
  `:pr/head-sha` and `:pr/governance-hash`, which the grant binds. `phase-opsv/governance_test` asserts the minted
  envelope is signed; `phase-opsv/pr_audit_test` asserts the published `:opsv/decision-envelope` verifies;
  `kubernetes_baseline_restoration_execution_integration_test` asserts the committed record carries the signed
  decision (74 failures in that namespace without the `kubernetes_forward_transaction` change).
3. Ran locally: every test namespace in execution-grant, effect-transaction, opsv-actuation, phase-opsv,
  phase-deployment, decision-envelope, runtime-signing, and pr-lifecycle's merge tests: 814 tests, 0 failures. Before
  the review fixes above (signing failures, fixture envelope, receipt timestamp), the miniforge project's
  execution-grant and phase-opsv integration tests: 390 tests, 0 failures. `opsv-provider-test` with the
  agent-environment and agent-worker component tests: 206 tests, 0 failures.
4. `signed_envelope_test/the-stored-envelope-instant-is-the-one-the-binding-signs-test`: an envelope whose
  `:envelope/at` is a millisecond `Date`, and one with a sub-millisecond `Instant`. `propose!` returns the record the
  store reads back, the stored `:envelope/at` is the millisecond Instant, and the unchanged proposal commits. With
  `bind` reverted: 4 failures (3 for the Date, 1 for the truncation).
5. `store_test/a-proposal-that-reads-back-as-another-value-is-refused-test`: eight values (the symbols `nil`, `true`
  and `1`, a symbol and a keyword holding a space, an `Instant`, a Float, a lone surrogate), each with and without a
  signed envelope, return `:invalid-input` and record nothing. With the store check reverted: 28 failures (the binding
  already refuses the Float and the lone surrogate when there is an envelope).
  `a-proposal-that-reads-back-unchanged-is-recorded-test` is the positive control: a char, a `Date`, a Double, a string
  with a newline and quotes, a symbol and a namespaced keyword are recorded and read back equal.
6. Ran locally after the review fixes: effect-transaction 92 tests, 0 failures (32 failures with the new tests on the
  previous head); the component namespaces listed in item 3 plus release-executor: 1134 tests, 0 failures; the miniforge
  project integration namespaces that use effect-transaction: 174 tests, 0 failures. A propose and read-back under
  Babashka with the `bb miniforge` classpath behaves the same.
7. `unreadable_name_test`: `past-bound` returns `:name` for five names, each as a map value and as a key. They are a
  symbol of 100,000 nested brackets, the keyword `k` followed by those brackets, and a symbol of 100,000 chained `#_`
  discards. The last two are a symbol led by a control character Java counts as whitespace, and the symbol `nil`. Each
  one proposed returns `:invalid-input` with subtype `unreadable-name` and records nothing. A lifecycle write of the
  bracket symbol or keyword gets the same refusal, and the stored record is unchanged. A namespaced symbol, a
  namespaced keyword and a string of the same brackets are recorded and read back equal. On the previous head the new
  tests gave 12 failures and 3 errors, each error a StackOverflowError. With the new `past-bound` clause removed: the
  same 12 failures and 3 errors, all in this namespace. Ran locally after the fix: effect-transaction 118 tests, 495
  assertions, 0 failures. Every test namespace in opsv-actuation, opsv-provider-github, phase-deployment, phase-opsv,
  pr-lifecycle and release-executor: 1462 tests, 0 failures. event-stream reads only `effect/states`; its component
  classpath lacks `phase`, which its tests load, so CI's run covers it.
8. `plain_data_test`: `past-bound` refuses five values as `:plain`. They are an atom and an ex-info holding the bracket
  symbol, a tagged literal with a bracket tag, a record and an `AtomicLong`. Each, proposed with and without an
  envelope, returns `:invalid-input` with subtype `not-plain-data` and records nothing. Each, in a lifecycle write,
  gets the same refusal and leaves the stored record unchanged. One of each plain scalar, every number class included,
  passes inside a Java map and a sorted map. `depth_bound_test/store-file-nested-far-past-the-bound-reads-as-corrupt-test`
  writes a file of 100,000 nested vectors; `read-record` and `list-records` return `read-failed`. With the plain-data
  clause removed: 13 failures and 4 errors, each error a StackOverflowError, all in `plain_data_test`. With the read
  catch removed: 2 errors, both StackOverflowError, in the file test. Ran locally after the fix: effect-transaction
  123 tests, 543 assertions, 0 failures. The six component suites in item 7: the same 1462 tests, 0 failures. The 36
  miniforge project integration namespaces that use effect-transaction, directly or through a fixture: 236 tests, 0
  failures.
9. `lifecycle_round_trip_test`: a lifecycle write holding `(float 0.1)` returns `:invalid-input` with subtype
  `unstorable`. One holding a string with `\uD800` returns subtype `unpaired-surrogate`. In both, the stored record is
  unchanged. A commit whose effect reports the Float leaves the record `:committing` with no observation, and
  `reconcile!` then settles it. `past-bound` returns `:surrogate` for six texts with an unpaired half, each as a map
  value and as a key. A surrogate pair passes, and a lifecycle write of a pair, a Float of 1.5 or a Double 0.1 reads
  back equal. A proposal holding the lone surrogate is refused with the new subtype. With lifecycle writes printed
  unchecked again: 8 failures, all in this namespace. With the `:surrogate` clause removed: 14 failures, all in this
  namespace; the lifecycle write is then refused as `unstorable`. Ran locally after the fix: effect-transaction 128
  tests, 579 assertions, 0 failures. The six component suites in item 7: the same 1462 tests, 0 failures. The 36
  miniforge project integration namespaces in item 8: 236 tests, 0 failures.
10. `unreadable_name_test/a-proposal-holding-an-unreadable-name-is-refused-test` now proposes each name with and without
  an envelope. Both paths return `unreadable-name` and record nothing. With the `:name` clause removed and only the
  unsigned path run, `propose!` throws StackOverflowError. `propose-without-envelope!` moves from `plain_data_test` to
  the shared `fixtures`. Ran locally: effect-transaction 128 tests, 594 assertions, 0 failures.
11. Babashka minimum: CI's job on b0e96f691 failed loading `persistence.clj` with `Unable to resolve classname:
  StackOverflowError`. Babashka's class list at v1.12.215 has no StackOverflowError; v1.12.217 adds it. Every class
  this PR's src files import or name is in the v1.12.215 list. No 1.12.215 binary was available locally. Under bb
  1.12.196, which also lacks the class, the store loads and a 100,000-deep file reads as `read-failed`. 1.12.196 cannot
  load the whole `miniforge` task: runtime-signing needs `CodingErrorAction`, which 1.12.215 has. Under bb 1.12.217,
  `bb check:bb-classpaths` passes and the same probe gives `read-failed`. On the JVM: effect-transaction 128 tests,
  594 assertions, 0 failures. With the catch removed, the deep-file test gives 2 errors, both StackOverflowError.

Note for review: four integration checks edit a stored record's grant id and proposal after propose (the `rebind!`
fixture with a changed payload): `check-rebound-cascade` (load cleanup), `check-rebound-payload` (load start and load
stop) and `check-rebound-count` (baseline restoration) provider tests. `rebind!` signs the changed binding again, so
the provider's canonical-intent check runs in them, and each asserts its refusal. Skipping the owned-load provider's
`reconstruct!` or the restoration provider's `same-proposal?` fails them. The `check-independent-pin` cases still stop
at the issued-grant pin, as before.

Note for review: the owner decided the store never silently changes stored data, so lifecycle writes are round-trip
checked (item 17). Every caller of `commit!`, `commit-current!` and `reconcile!` already handles an anomaly from the
outcome write, since a disk failure returns one there. None throws, and the claim written before the effect runs stays
`:committing`, a state `reconcile!` can leave.

1. release-executor returns `:unresolved` and reconciles the record on its next pass.
2. phase-deployment fails the `:apply` stage and revokes the grant. A later run takes the next free attempt id.
3. pr-lifecycle returns `:merge-commit-refused` and revokes the grant. A later run takes the next free attempt id.
4. phase-opsv's PR path revokes the grant, attaches the stored record to its anomaly and audits it. A rerun returns
   `:conflict` for the existing effect, and nothing settles the record (Known Limits, item 4).
5. phase-opsv's Kubernetes path attaches the stored record, fences further mutations and revokes the grant.

## Copilot Overview Items

Copilot's overview on 642d78237 listed four items for owner risk acceptance. Each is answered here.

1. Reader overflow from opaque values: closed by 2f98565fb (item 15). `past-bound` refuses any value that is not plain
   EDN data before anything prints it.
2. Unsigned proposals: also closed by 2f98565fb. `persist!` runs `past-bound` before any write, whether or not `bind`
   ran. `plain_data_test/a-proposal-holding-a-carrier-is-refused-test` proposes each carrier with and without an
   envelope. Both return `not-plain-data` and record nothing. `unreadable_name_test` does the same for names.
3. Lifecycle writes skipping the round-trip check: closed by 9202445fc (item 17).
4. Rollback or state-reset replay: a known limit, stated below.

## Known Limits

1. The store does not detect rollback or state-reset replay. Anyone who can write the store directory can put back an
   older record file, and the store reads it as current.
2. Detecting that needs a monotonic counter or a signed log head kept outside the directory. That is a follow-up, not
   this PR.
3. The threat model assumes only the store's owner can write the store directory.
4. phase-opsv has no reconcile path, an existing gap this PR does not add. A refused or failed outcome write leaves the
   record `:committing`. Nothing settles it, and a rerun only returns `:conflict`, so it waits forever.
5. Follow-up: give phase-opsv a reconcile pass for `:committing` records, as release-executor has. It is not built
   here.

## Deployment Plan

Proposals written before this change carry no envelope and are refused at commit; their grants expire within 30 minutes.

## Related Issues/PRs

Stacked on #2270 and #2269.

## Checklist

- [x] Regression tests for each refusal case
- [x] Commits under 200 reportable lines; PR under 600
- [x] PR doc: `docs/pull-requests/2026-10-30-feat-signed-envelopes.md` (rule 721)
