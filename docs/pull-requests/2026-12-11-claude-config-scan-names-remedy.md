<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# test(cli): the config-schema scan's failure names its two remedies

## Summary

- When `schema-covers-every-user-config-access-in-src-test` finds a literal
  path it does not know, its message now says what to do: list the file in
  `not-user-config` with what the map is, or, if the map is the user config,
  add the path to the config schema.
- The scan itself is unchanged.

## Motivation

The scan counts a `get-in` / `assoc-in` / `update-in` on any local named
`config`, `cfg`, `user-config` or `user-cfg` as a read of the user config.
A new file whose `cfg` is some other map fails it. The two remedies are in
the docstring of `not-user-config`, but the failure message named only the
path and the file, so the reader had to find them.

Linux dogfood runs 52 and 62 both hit this on the same spec. In each, an
agent's new `phase/transition_graph.clj` read a phase config held in a local
named `cfg` (`[:on :publication/fail]` in run 52, `[:budget :iterations]` in
run 62). In run 52 the agent rewrote the call from `assoc-in` to
`update ... assoc` so that the scan's pattern no longer matched it, instead
of using either remedy. The riskier wrong fix, adding a phase key to the
user config schema, is also open to a reader who sees only the path.

## Changes

| File/Area | Change |
|-----------|--------|
| `config_schema_source_scan_test.clj` | The assertion message in `schema-covers-every-user-config-access-in-src-test` adds the two remedies after the path and files. |

## Testing

- With a probe file under `components/phase/src` holding
  `(defn f [cfg] (get-in cfg [:budget :iterations]))`, the test fails with:
  `[:budget :iterations] read in components/phase/src/ai/miniforge/phase/zz_scan_probe.clj. If that map is not the user
  config, list the file in not-user-config with what the map is; if it is, add the path to the config schema.`
- With the probe removed: 1 test, 16 assertions, 0 failures.

## Checklist

### Required

- [x] Tests pass for the changed namespace (above); CI runs `bb test`
- [x] Pre-commit validation passes (no `--no-verify`)
- [x] No commented-out tests
- [x] No giant functions
- [x] Functions are small and composable
- [x] New behavior has tests (the probe run above; the message is test output)

### Best Practices

- [x] Code follows development guidelines
- [x] Linting passes on the changed file
- [x] README/docs updated if needed (none describe this message)
- [x] PR doc created in `docs/pull-requests/2026-12-11-claude-config-scan-names-remedy.md`
- [x] Focused PR

## Related

- Related to #2691 (poly runs the cli base's tests, so this scan runs in CI)
