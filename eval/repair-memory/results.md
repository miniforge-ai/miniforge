<!-- Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0. -->
# Checkpoint development results, December 28

**Keep recall opt-in.** A denial label was sufficient for the scripted
repair. Temporal evidence additionally showed whether implementation
completed between checks. This probe did not measure a model's behavior.

The [protocol](protocol.md) defines the arms. Each cell counts pairs with
different rendered implementer requests. The latest denial is identical.
The comparison uses the original phase recording, policy error conversion,
checkpoint write, fresh restore, task assembly and prompt builders with
synthetic observations. The shared handoff excludes completely unjudged
errors in all arms. A completion records a phase outcome only.

| Comparison | Current | Denial labels | Temporal |
| --- | ---: | ---: | ---: |
| Original, no declared files | 0/4 | 2/4 | 3/4 |
| Follow-up, no declared files | 0/4 | 2/4 | 3/4 |
| Follow-up, two declared files | 0/4 | 3/4 | 4/4 |
| Reference prompt, added characters with scope | 0 | 41 | 255 |

The initial trial used 38 extra characters for labels and 232 for history.
Both missed the same line in a different file. The follow-up added
one-based file ordinals bound to the ordered task scope. Without declared
paths the tie remained and the revised history took 252 extra characters.
All eight failed judge hits counted as unassessed. Neither arm establishes
that a defect persists. The minimal arm uses only the earlier labels from
the same bounded projection, so this does not compare storage costs.

The disposable default-value check accepted all three artifacts at
runtime. Its separate named-constant check failed for the current
handoff and passed for both historical arms. The scripted chooser is
sensitive to a known label by design. This is a positive control.
No live model, production incident or N15 comparison was scored.

The independent authority probe left a simulated uncertain write pending
despite an injected grant and success claim. The actual reconciliation
probe ran once and reported a mismatch. No external PR was changed.

## Reproduction

Run from the integrated tree with the development and test classpaths.

```sh
clojure -M:dev:test eval/repair-memory/paired.clj
clojure -M:dev:test eval/repair-memory/authority.clj
```

The first unscoped probe passed 71 assertions under Babashka. The final
paired and authority scripts passed 154 and 9 assertions respectively,
first under Babashka and again on the JVM at 8cf252aefa.

## Workflow runner check

The JVM integration test used the runner with scripted phase responses
and a disposable worktree. A local child retried implementation, completed
it and failed verification. Verification redirected to implementation.
The test captured the selected checkpoint at that boundary. It then
ran two fresh attempts from those saved bytes.

The allowed attempt recovered the same three ordered observations seen
before restart. The denied attempt received none. Both executed implement
and verify and completed. A parent's reader alone never enabled child
recall. The test used no model or external delivery. A blinded trial
on new incidents remains outstanding.
