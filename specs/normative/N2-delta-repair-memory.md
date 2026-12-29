<!-- Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0. -->

# N2 amendment — Episodic repair memory

**Spec ID** N2D.RM · **Version** 0.1.0-draft · **Date** 2026-12-28

The [product decision](../../docs/pull-requests/2026-12-28-feat-episodic-evidence.md#product-decision)
sets the durability and authority requirements. This draft proposes the
local limits under the [N2 checkpoint contract](N2-delta-phase-checkpoint-and-resume.md).

Scope is the local Miniforge software factory's implement, verify and review
loop. This amendment specializes N1 evidence and N2 phase checkpoints. It
adds no N3 event, N4 policy, N5 interface or N6 export. Core workflows
without these phases, Data Foundry and N14 activations are out of scope.

## Why retain another view?

At the next implement call, the last phase result replaces its predecessor.
The v1 repair frame conveys current findings. Earlier gate errors are
deduplicated and omit intervening successes. Neither tells whether an
implementation completed between a denial and a failed assessment.
Restoring the raw denial vector (#3609) alone still loses that distinction.

## Requirements

1. **N2D.RM.1 — Source.** An opted-in runner MUST derive one observation per
   recorded repair phase result. A retry is a distinct occurrence. Its
   reference MUST include the source run attempt, phase and monotone
   lineage position. Phase start, when available, records occurrence time.
   Position records when the result became knowable. A read MUST use only
   the selected snapshot prefix, never later telemetry or the wall clock.
   A second read or restore MUST NOT append. Rewind without a snapshot
   starts empty. Uncommitted work after the last good write can be lost.
2. **N2D.RM.2 — Confinement.** Only the runner's local context may supply
   records. Bind to origin, workflow, version and task. A fresh attempt
   MAY inherit from its selected snapshot with that binding. Missing,
   invalid, conflicting or foreign history MUST yield no recall. The host
   MUST retain its existing restore checks. Governed recall is disabled
   pending a controller-authorized information-flow projection. Input,
   options, model text and workspace files MUST NOT seed history.
3. **N2D.RM.3 — Meaning.** Preserve distinct observations, even when
   a rule repeats. Record typed unfinished checks and failed judgements
   separately. Do not parse prose. A denial is a gate outcome. It MUST
   NOT imply defect persistence. Completion MUST NOT imply a repair.
   Keep an explicit artifact digest when supplied. A missing digest
   means unknown applicability. No inference of supersession, resolution
   or recurrence is permitted from position, rule, filename or line.
4. **N2D.RM.4 — Recovery.** Save a bounded, versioned value inside the
   existing N2 machine snapshot. Generation publication, locking, integrity
   checks, retention and recovery stay with the checkpoint store. Keep the
   latest 32 observations. Preserve original positions on eviction. This is
   a recent-history view, never a complete audit trail. Legacy snapshots
   MUST work without it. Restoring a terminal attempt MUST preserve the
   observations while resetting live execution state.
5. **N2D.RM.5 — Delivery.** A local implement retry or redirect MAY receive
   up to three recent observations in source order. Sample up to two
   standard rule labels per phase. A file ordinal MUST refer to the same
   ordered, deduplicated task paths as the prompt. Reject changed scope
   and never expose undeclared paths. Render only typed,
   bounded data as historical evidence. Include source positions. Explicitly
   label incomplete assessment and unknown current applicability. The
   projection MUST be optional, measured in the assembled prompt, and at
   most 512 ASCII characters. It MUST NOT replace or truncate current task
   evidence or invent an unfold handle. The snapshot retains the underlying
   records. N12 shedding of any existing content still requires a working
   query path. The local host MUST opt in with an ephemeral
   `:repair-memory/read?` function. It MUST check the current attempt,
   scope, purpose and destination before selection. A host that supplies
   no reader collects no new rows. A denied read conveys no history. Only literal true
   permits projection. Missing, revoked or failed authorization MUST
   disclose nothing. An unknown or insufficient model window excludes
   the optional section before dispatch. This approval never grants an
   action. There is no fetch surface.

   A DAG child MUST start with its own empty history. A local host MAY
   provide a distinct `:repair-memory/task-read?` policy for named local
   tasks. Only that callback may become the child reader. Recheck the
   child's actual scope, attempt, purpose and destination on every read.
   A parent reader, parent rows or prior allow decision MUST NOT cross
   this boundary. A resumed task requires a fresh reader from its host.
6. **N2D.RM.6 — Authority.** No memory field may feed a gate, redirect,
   retry count, verdict cache, approval, subject, grant, receipt, tool
   request or policy decision. N10 checks at action time, fencing and
   reconciliation remain mandatory. Past observations cannot resolve an
   uncertain effect. No raw message, code, instruction or capability may
   enter the projection. A malformed view MUST NOT change an outcome.

## Conformance and coordination

Exercise overwritten results, duplicate reads, late evidence, mixed and
unavailable checks, new attempts, cross-task rejection, injection and retention.
Test prompt limits and a real checkpoint write and restore. Compare the same
current handoff with recall off and on. Record ties and regressions.

This borrows N14's deterministic projection and separation of evidence
from permission. No private state enters N14 roles. Changes to a common
evidence schema or the workspace projection require joint review with
the blackboard work before adoption. Neither this amendment nor its
separate development experiments alter N15 conditions, gates or results.
