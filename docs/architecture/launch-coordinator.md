<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->
# Who gets to send the next request?

**Approved design for [#3085](https://github.com/miniforge-ai/miniforge/pull/3085); implementation and verification
  tracked separately.**
[Ownership](diagrams/launch-coordinator.svg) · [Race outcomes](diagrams/launch-stop-order.svg) ·
[The Last Paper Star (ELI9)](explainers/the-last-paper-star.html)

**A place in line is not permission.** The sender checks the real job card and keeps the key
until it hands over one request. A recorded stop closes that job for good. A request that
may already be outside the door belongs in the notebook, never back in the line.

## One owner for each decision

| Question | Owner | What it cannot do |
|---|---|---|
| Whose turn is it here? | One Clojure launch agent per host process, shared across roots and run IDs | Grant permission, replay work or delay the stop path |
| Can this exact attempt act now? | Execution-grant and the trusted dispatch adapter | Rely on the ticket or yesterday’s grant |
| Can another process change this run? | File-durability, using one exclusive whole-file Java lock per run | Interpret a grant or start a workload |
| Must the run stop? | Authorized host control plane, independent of the agent | Clear a stop, recall a sent request or claim unverified containment |

![Ownership and control paths](diagrams/launch-coordinator.svg)

The host shares a stop flag with execution-grant and supplies the trusted adapter.
Execution-grant uses the guarded record operation from file-durability. Its process-local
coordinator orders access to the file; it never interprets policy, grants or provider data.

## The short turn

1. **Offer.** Give the agent a ticket with the run ID, monotonic deadline and a one-shot reply
   promise. The trusted adapter captures immutable identity, attempt and exact effect references.
   A permit covers queued and active work. Saturation returns busy. Reject nested entry
   before enqueueing or opening a file. Never wait for the promise from an agent action or inside
   a transaction. A trusted adapter supplies the handoff, never a function from a ticket.
2. **Prepare.** One `send-off` action at a time. Discard withdrawn or expired work before opening
   anything. Start the fixed, pinned read worker and verify readiness **before** taking the lock.
   Do not ask for the record yet. Keep the root live until cleanup, even if the caller leaves.
3. **Hold.** In the sending process, open the protected run lock once and call `FileChannel.tryLock()`.
   A busy lock means no handoff. Verify the original device and inode against the protected receipt
   and check the actual kernel owner. Only now request a fresh snapshot from the worker.
4. **Decide.** Verify the bounded reply, worker exit, root, binding and owner again. Check active
   state, identity, attempt and fence generation; recheck the exact grant, policy and revocation.
   Recheck the root and lock after preparation. If any proof is missing or stale, refuse dispatch.
5. **Hand over once.** Immediately before submission, atomically claim a still-pending, unexpired
   ticket against the local stop flag. Start at most one request synchronously while still holding
   the lock. No deferred submit, response wait, retry or arbitrary provider work inside this turn.
   Release the lock in cleanup. Deliver the handoff result; the caller handles the response outside.

### What happens if the caller leaves?

The host owns one stop flag per run shared by all local callers, not a second copy in the agent.
That flag and each ticket’s phase are Clojure refs. One short `dosync` orders
**claim** against **withdraw** and **local stop**. Read both refs and protect the stop read with
`ensure`; retry only the decision, never I/O. Re-evaluate the deadline on each attempt.
A timeout or interrupt that wins withdrawal guarantees no send. If claim won, report a possible
submission until evidence settles it. Timeout alone never releases a live owner’s lock.

On action failure, settle the promise and release capacity in cleanup. Reject new work on an
unhealthy coordinator; do not replay its mailbox or replace an owner still capable of sending.
A restart discards tickets. Reconcile uncertain effects before considering fresh work.

**Tradeoff:** A slow startup can delay another local job. The queue is deliberately process-wide:
two names can lead to the same file. Independent jobs can queue, but local handoffs do not overlap.

## One lock, not a second lock protocol

Replace the global admission boolean and two byte ranges. The parent **that actually submits**
holds the whole-file lock. Normal worker reads, reservations, ownership changes and stop writes
keep taking that same exclusive lock in their own processes. A separate process cannot commit
on this run between the protected read and handoff.

There is one private exception to taking a second lock: a **read-only snapshot** from the
already pinned worker under the parent’s lock. The worker checks the original file binding
independently and returns bytes, never permission. It cannot create a file or choose a write.
Keep the public record protocol closed: no caller-supplied PID or “skip lock” switch.
The sender invokes the ownership observer directly before and after the snapshot. This keeps
the observed parent unambiguous. Only the sender can consume the result for a guarded handoff.
If the worker dies, no valid reply means no callback; its death cannot drop the parent’s lock.

**Retain the identity proof.** A pathname check cannot prove which file was opened. Keep the
read-only native observer behind file-durability; it witnesses ownership, never grants it.
The Perl probe checks the immediate parent and the exclusive whole-file lock. Qualify the
whole-file representation on Darwin and Linux, including ARM64. Unknown layouts
refuse. Do not treat another process merely seeing a busy lock as proof of *which* process owns it.
No second local opener, even via an alias: closing it can drop the first lock. Only the coordinator
may open launch locks in the host; storage operations use isolated workers.

A protected, non-rollbackable receipt and authority history are prerequisites, not guarantees of
an agent or file permissions. Legacy records without proof remain inspectable and stoppable,
never launchable. Do not rebind online or mix writers.
Follow the [offline upgrade rules](../../CHANGELOG.md#durable-run-fence-upgrades).

## Stop never takes a number

![Three orderings of stop and launch](diagrams/launch-stop-order.svg)

After authorization, close local admission immediately. Independently attempt the irreversible
stop using the same per-run lock and checksum comparison. Busy is **not** a durable stop.
On contention, use bounded fresh observations; reconcile an uncertain write before retrying.
If persistence fails, keep the local fence, attempt authorized containment of the verified
run-owned boundary anyway and report incomplete protection. Never wait for the provider’s reply.
Only a durable stop plus confirmed containment and termination counts as success.
A new run needs fresh authority; an old checkpoint cannot reopen the stopped run.
See [N8 §3.5](../../specs/normative/N8-observability-control-interface.md).

## What must be proved before adoption

Keep every existing regression and assertion. Change test seams only where the old byte-range
implementation disappears. Drive races with barriers and independent processes, not sleeps.

| Challenge | Required observation |
|---|---|
| Substitute the lock at open, restore its name; swap during read and publication | No stale callback or successful competing publication |
| Move the held file to another UUID; attempt nested entry | No second local open; writer busy until release, then succeeds |
| Missing binding, unsafe file, released root, dead worker, lost proof | No launch; legacy stop remains possible without creating trust |
| Two real runs and roots; queue full; expired, interrupted or reentrant caller | Valid second ticket gets its turn; overload is busy; withdrawn work never runs |
| Wrong owner, parent exit, unrelated holder, failed agent or stuck callback | No false ownership, leaked turn or replacement sender; stop remains independent |
| Stop or ownership change before dispatch; stop during stalled response | Stale ticket rejected; later stop proceeds without waiting for the response |
| Stop races claim; timeout after claim; crash at handoff | No duplicate send, false non-submission or automatic replay |
| Startup, operation and cleanup deadlines; pinned worker protocol | Existing budgets, no premature request, verified teardown and no write via snapshot |
| Controller restart, unavailable store, unverified target | Durable stop survives; outage is reported; no destructive action on an unproven target |

The diagrams and story are a design review, not test evidence. Prove the changed boundary on
Java 21 and Babashka before adoption. Keep the signed-commit and size limits, serial local JVM
runs, standards review, lint, CI, both current-head Copilot reviews, thread resolution and
conflict checks. Design approval does not approve a merge or a live experiment.

**Simplicity test:** Can a child point to the line, the key, the stop stamp and the star
that already flew? If a new rule needs another keeper of permission, revisit the design.

Sources: [Clojure agents](https://clojure.org/reference/agents),
[refs and transactions](https://clojure.org/reference/refs),
[Java file-lock lifetime](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/nio/channels/FileLock.html)
and [whole-file locking](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/nio/channels/FileChannel.html#tryLock()).
