<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# Pipeline Stages: Required Processing and Pass-Through

A Data Foundry pipeline is a list of stages. Each stage has a family
(`:stage/family`), and each family requires something the stage must name.
The runner checks every requirement before any connector opens. A pipeline that
names something missing is refused before it reads a source or writes a sink.

## Required processing by family

| Family | The stage must name | Where it resolves |
|--------|---------------------|-------------------|
| `:ingest` | `:stage/connector-ref` | A bound connector implementing `Connector` and `SourceConnector` |
| `:publish` | `:stage/connector-ref` | A bound connector implementing `Connector` and `SinkConnector` |
| `:validate` | `:stage/quality-pack` in `:stage/config` | At least one rule in `:pack/rules`, each with a `:rule/check-fn` |
| Any other family | `:stage/transform` with a `:transform/type` in `:stage/config` | A function under that type in the run context's `:transforms` |

A transform, spawn fn or rule check fn may be a function, a multimethod, or a
bound Var holding one.

Any stage may also name a `:stage/spawn-fn` in its config. It must resolve to a
function in the run context's `:spawn-fns`.

A `:validate` stage runs only its quality pack. A `:stage/transform` on a
validate stage does not count as its processing.

## Optional processing: declared pass-through

A non-connector stage that skips processing on purpose declares it:

```clojure
{:stage/name   "Normalize"
 :stage/family :normalize
 :stage/config {:stage/pass-through? true}}
```

The stage passes its input records through unchanged. Its stage run carries
`:pass-through? true`, which records that processing was skipped by
declaration rather than by a missing transform.

The rules:

1. A non-connector stage with no processing and no pass-through declaration is
   refused.
2. On a non-connector stage of any family, declaring `:stage/pass-through? true`
   together with a `:stage/transform` or a `:stage/quality-pack` is a conflict
   and is refused. Pass-through cannot stand in for a transform that failed to
   register.
3. Connector stages (`:ingest`, `:publish`) always need a connector;
   `:stage/pass-through?` has no effect on them.

The shipped `risk-data` pack's Normalize stage is an example
(`packs/data-foundry/risk-data/pipelines/fred-risk-data.edn`).

## Preflight problems

`execute-pipeline` runs preflight after structural validation. When anything
fails to resolve it returns a failure with `:preflight/problems` and no
pipeline run. Every problem is reported, not only the first. Each one names
the stage id and name, a `:preflight/problem` kind, the missing
`:preflight/ref` and a message.

| Kind | Meaning |
|------|---------|
| `:connector/missing` | No connector is bound to the stage's connector ref |
| `:connector/role` | The bound connector does not implement the family's protocols |
| `:processing/undeclared` | A non-connector stage names no processing and does not declare pass-through |
| `:pass-through/conflict` | Pass-through is declared beside a transform or quality pack |
| `:transform/unresolved` | The `:transform/type` names no registered function |
| `:quality-pack/empty` | The quality pack has no rules |
| `:quality-pack/malformed` | `:pack/rules` is present but is not a list |
| `:quality-rule/unresolved` | A rule descriptor did not resolve to an implementation |
| `:quality-rule/invalid` | A built-in rule's descriptor could not be built (for example `:required` with no `:rule/field`) |
| `:spawn-fn/unresolved` | The `:stage/spawn-fn` names no registered function |

To check a pack without running it:

```bash
mf etl validate <pipeline.edn> --env <env.edn>
```

`mf etl validate` and `mf etl run` supply the built-in transforms and the
built-in rule types (`:required`, `:type-check`, `:range`, `:pattern`).

## Stages spawned during a run

A spawn fn adds child stages after preflight has run, so the executor checks
them when they execute. A spawned non-connector child fails with
`:error-kind :configuration` when it has no processing and no declaration, a
pass-through conflict or an unregistered transform. So does one with an empty or
malformed quality pack, or a rule with no check fn. As with any failed stage, the run
halts and the stages still pending are skipped.

A stage that depends on the spawning stage also waits for its children. Each
stage run lists the stages it waited for, children included, under
`:stage/dependencies`.

## Publishing: one receipt per record

A publish stage gives its sink the records and, under `:publish/record-ids`
in the options, one id per record in the same order. The sink returns one
receipt for each id:

```clojure
{:publish/receipts
 [{:receipt/record-id "0" :receipt/status :acknowledged}
  {:receipt/record-id "1" :receipt/status :failed :receipt/error "quota exceeded"}
  {:receipt/record-id "2" :receipt/status :unknown}]}
```

| Status | Meaning |
|--------|---------|
| `:acknowledged` | The sink holds the record |
| `:failed` | The sink does not hold the record |
| `:unknown` | The sink cannot say, for example because its own call timed out |

`ai.miniforge.connector.interface` has `receipt` and `publish-result` to build
the answer, and `acknowledge-all` for a sink that writes every record or none.

The stage completes only when every record is acknowledged, unless the
pipeline allows partial publication. Otherwise it fails, and so does the run.
Its stage run lists every record under `:publish/deliveries` as `:delivered`,
`:failed` or `:unknown`:

1. With one receipt per record, each delivery follows its receipt, and the
   stage's `:error-kind` is `:delivery`.
2. A receipt that is missing, malformed, repeated, contradicted by another or
   for a record the sink was not given means the answer cannot be trusted.
   Every delivery is `:unknown`, and `:error-kind` is `:receipts`. A result
   holding only counts has every receipt missing. One that holds something
   other than a list under `:publish/receipts` is malformed, even with no
   records.
3. When the sink throws or returns an anomaly, every delivery is `:unknown`:
   it may have written some records first.
4. When the connector does not connect, no record was sent and there are no
   deliveries.

A failed publish stage whose records went to the sink is never
`:transient-failure`, because running it again could write records twice.

## Rules that fail to run

A quality rule's check fn must return a map with a boolean `:valid?`. If it
throws (including a failed `assert`), or returns anything else, the validate
stage fails with `:error-kind :execution` and lists the failures under
`:quality/rule-errors`. A rule that fails to run is never counted as a pass,
and never as a record the rule rejected. Records a rule ran on and rejected
are domain violations, reported in the stage's quality report.

## Naming records and accounting for them

A pipeline may declare how its records are named: one field, or a vector of
fields. The values, taken together, must differ from record to record:

```clojure
{:pipeline/name      "Risk Data Pipeline"
 :pipeline/record-id [:series :date]
 ...}
```

A record's id is the field's value as a string, or the fields' values joined
with `/`. A `/` inside a joined value is written `%2F`, and a `%` is written
`%25`, so two records with different values never get one id. Three rules
follow from the declaration:

1. A stage that produces a record without a value in a declared field fails
   with `:error-kind :record-identity`.
2. A validate or publish stage given two records with one id fails the same
   way, before its rules or its sink see any record. `:record/repeated-ids`
   on the stage run lists the ids.
3. A transform that changes a declared field has made a new record.

A validate stage's run lists the records it kept out under
`:quality/rejections`, each with its id and the rules that kept it out.

The finished run lists one outcome per record under
`:pipeline-run/record-outcomes`, with three separate answers:

| Key | Values |
|-----|--------|
| `:record/processing` | `:processed`; `:consumed` when a stage did not carry the record on, as an aggregate does not, and no publish stage was given it; `:pending` when a stage that was due the record did not start; `:failed` when a stage that had it failed |
| `:record/verdict` | `:accepted` or `:rejected` by a quality pack, with the rules that rejected it under `:rule/ids` and the same rules by the name of their validate stage under `:rule/stages`; `:unchecked` when none ran on it |
| `:record/deliveries` | By name, for each publish stage that was due the record: `:delivered`, `:failed`, `:unknown`, or `:not-attempted` when the stage gave its sink nothing |

Deliveries are listed by publish stage name and rejections by validate stage
name, so with a declaration each publish stage needs a name that no other
publish stage has, and each validate stage one that no other validate stage
has. A pipeline in which two share one is refused, and a stage that spawns a
stage with a taken name fails.

When a stage's spawn function fails, the records it read are `:failed`. So are
those that a stage produced beside a record without an id. The record without
one cannot be listed; the stage's error says how many there were.

`:delivery/errors` adds what a sink said of a record it did not take.

Without a declaration each stage names its records by position. A position does
not hold from one stage to the next, so the run lists no outcomes.

## Publishing while records are left out

`:pipeline/publication` says whether a run may publish while it leaves records
out:

| Policy | A rule rejected a record | Some records were not delivered |
|--------|--------------------------|---------------------------------|
| `:require-complete`, the default | The publish stages after that rule fail before they open their sink | The run fails |
| `:allow-partial` | The accepted records are published and the run ends `:partial`. With none left to publish, the stage fails and its sink is not opened | The run ends `:partial`, or fails when nothing was delivered |

`:allow-partial` needs a `:pipeline/record-id`. The run's record outcomes then
name each record that was left out, and why.

An incremental pipeline keeps its previous cursor when a delivery failed or is
unknown, so the next run reads those records again. A plain run also publishes
again the records that were delivered; to send only the others, recover the
run. A run that rejected some records and delivered the rest moves its cursor
on.

## What a run leaves on disk

When a pipeline declares a record id, `mf etl run` writes each run's record
outcomes to a file of its own:

```text
<pipeline-dir>/.outcomes/<pipeline-filename>/<run-id>.edn
```

The file holds:

1. The run's id, mode, status and times.
2. Every record outcome, under `:pipeline-run/record-outcomes`.
3. Their totals, under `:pipeline-run/record-counts`.
4. The stages that did not complete, with their errors, under
   `:pipeline-run/unfinished-stages`.

A failed run leaves the file too. When the file cannot be written the run
fails, and an incremental pipeline keeps its previous cursor. The command
never deletes these files, and they hold your record ids, so remove old ones
yourself. Git ignores them in this repository.

The command prints the totals and the file's path. Its exit code says how the
run ended:

| Code | Meaning |
|------|---------|
| 0 | The run completed |
| 1 | The run failed, or the command could not run it |
| 2 | The command printed its help |
| 3 | The run ended `:partial`: it published, and left records out |

## Recovering a run

When a run left deliveries open, its summary ends with the command's
`--recover` option and the run's id:

```bash
mf etl run <pipeline.edn> --env <env.edn> --recover <run-id>
```

The pipeline runs again from its sources. Each publish stage then looks at
what the earlier run's file says of each record it was given:

| Earlier delivery | What the stage does |
|------------------|---------------------|
| `:delivered` | Keeps it, and sends nothing |
| `:failed` or `:not-attempted` | Sends the record |
| `:unknown` | Keeps it, unless the stage's config has `:publish/repeatable? true`; then sends the record |
| None, because the record is new, or a rule rejected it then and accepts it now | Sends the record |

Set `:publish/repeatable? true` only when the sink overwrites by record id, so
that a record it already has does no harm. Otherwise look in the sink for the
records whose delivery is unknown.

1. A stage with nothing to send does not open its connector.
2. A stage that writes its whole target each time ignores the earlier run and
   sends all its records. That is a stage whose connector is
   `:pipeline-output`, or one with a `:publish-mode` other than `:append`. A
   stage that names no mode appends. One whose mode is written as `nil` does
   not: the file connector then replaces its file.
3. The new run has its own id and its own file, with the kept deliveries in
   it. Recover from that file next time, not from the first one.
4. A record that the source no longer returns keeps its earlier outcome. If
   its delivery was open, it stays open.
5. A record is recognized by its id alone. When the stage sends it, it sends
   the record as it is now. It does not send a delivered record again, even if
   the source has changed it since.
6. Under `:require-complete`, a record that a rule rejected still stops
   publication when the source no longer returns it. Return it corrected, or
   start a new run without `--recover`.
7. A publish stage that a spawn function asked for then, and not now, cannot
   send what it left open. The run fails and names the stage. Under
   `:allow-partial` it ends `:partial` when the stage had delivered some of
   its records. Under `:require-complete` the run also fails and names the
   stage when a rule's rejection still stands and may have kept its record
   from that stage.
8. Earlier deliveries are found by the stage's name. Do not rename a publish
   stage before you recover a run: it would send every record again.
9. A stage that writes its whole target replaces what the earlier run
   delivered there. If its sink fails, or answers without a list of receipts,
   nothing confirms what the target now holds. The earlier deliveries at that
   stage then read `:unknown`, and the run fails.

The command refuses to recover a run of another pipeline or of another
`:pipeline/version`, and one without a file. It also refuses a file whose
outcomes are damaged, a file that holds the outcomes of another run than
the one you name, and a pipeline that no longer declares a record id.
