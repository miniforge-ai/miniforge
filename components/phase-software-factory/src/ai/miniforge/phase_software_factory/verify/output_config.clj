;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-software-factory.verify.output-config
  "Test-output formats and evidence display bounds.")

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} verify-error-preview-limit
  "Maximum test-runner output included in the verify phase error message."
  2000)

(def ^{:stratum 0} truncated-output-suffix
  "Suffix appended when test-runner output is truncated for display."
  "\n...")

(def ^{:stratum 0} ran-tests-pattern
  "clojure.test's per-namespace count line. A Polylith run prints one per
   namespace; the run's totals are the SUM over every match, never the
   first match alone (series 8, 2026-09-04: the first namespace's
   `Ran 3 tests` stood in for a 911-namespace run)."
  ;; It counts only right before a whole failures line, so that prose about
  ;; another run does not count. Namespaces that finish at once on other threads
  ;; can print their count lines in between.
  #"(?m)^Ran (\d+) tests? containing (\d+) assertions?\.\s+(?=(?:Ran \d+ tests? containing \d+ assertions?\.\s+){0,50}\d+ failures?, \d+ errors?\.[ \t]*$)")

(def ^{:stratum 0} namespace-summary-pattern
  "clojure.test's per-namespace `F failures, E errors.` line, anchored to
   the start of a line so the runner's per-project roll-up
   (`Test results: N passes, F failures, E errors.`), which repeats the
   same numbers, is not counted a second time."
  ;; A clean line with text after it is prose. A failing one still counts, as
  ;; another thread can print on its line.
  #"(?m)^(?!0 failures?, 0 errors?\.[ \t]*\S)(\d+) failures?,\s*(\d+) errors?")

(def ^{:stratum 0} cargo-summary-pattern
  "Cargo's summary of one test binary, matched whole, so that a line quoting
   one does not count. Only the first two counts are required."
  #"(?m)^test result: \w+\. \d+ passed; \d+ failed(?:; \d+ [a-z]+(?: [a-z]+)?){0,6}(?:; finished in [\d.]+s)?[ \t]*$")

(def ^{:stratum 0} no-work-pattern
  "A change-aware runner's claim that the change has nothing to test, at the
   start of a line without its color codes, after at most symbols such as `✓` and
   tags such as `[info]`. A skipped test's reason can hold the same words, further
   into its line."
  #"(?im)^(?:\[\w+\]|[\h\p{So}ℹ\uFE0F]){0,20}(?:No changed bricks|No changed or affected projects|nothing to test)")

(def ^{:stratum 0} failure-header-pattern
  "One clojure.test failure header: `FAIL in (test-name) (file:line)` or
   `ERROR in (test-name) (file:line)`. The location group is optional —
   a fixture that throws before any test runs prints none."
  #"^(FAIL|ERROR) in \(([^)]*)\)(?: \(([^)]*)\))?")

(def ^{:stratum 0} max-failure-blocks
  "Failure blocks kept per run. A compile error can fail every test in a
   namespace; twenty shows the pattern without flooding the implementer
   prompt."
  20)

(def ^{:stratum 0} max-failure-block-lines
  "Detail lines kept under one failure header — the `expected:`/`actual:`
   pair plus a short stack is enough to act on."
  12)

(def ^{:stratum 0} signal-exit-base
  "A shell, and the JVM's Process, report a process that signal N killed as
   exit code 128 + N: the OOM killer's SIGKILL (9) exits 137."
  128)

(def ^{:stratum 0} max-signal
  "The highest Linux signal number (SIGRTMAX). An exit code above
   `signal-exit-base` plus this is not a signal's."
  64)

(def ^{:stratum 0} max-named-failures
  "Failing test names spelled out in the verify summary; any beyond this
   are counted, not listed."
  5)

(def ^{:stratum 0} compile-error-pattern
  "Clojure's compile error, `Syntax error compiling at (f.clj:3:1).`, as
   group 1, and as group 2 the rest of its line up to a color code, where a
   runner such as `poly test` prints the cause. The text before the
   location (200 characters) and the location (1,000) are bounded, so a
   long line that repeats `Syntax error` with no location costs linear
   work."
  #"(?m)(Syntax error [^\n]{0,200}? at \([^()\n]{1,1000}:\d+(?::\d+)?\)\.)(?:;? ?([^\n\u001b]+))?")

(def ^{:stratum 0} form-trailer-pattern
  "The ` {:form (do ...)}` map `poly test` ends its error line with: the
   statement it ran, not part of the cause. Only a trailing map with no
   other such map inside it matches, so a `:form` map within a cause stays."
  #"(?:^| )\{:form \(do (?:(?! \{:form ).)*\}$")

(def ^{:stratum 0} poly-form-error-marker
  "The message of the exception `poly test` throws for a test statement it
   could not run, `Error while evaluating form (do ...)`. That exception's
   data is the trailing `{:form (do ...)}` map, so only a line holding this
   message has poly's trailer to strip. Poly prints the exception twice:
   after its `Couldn't run test statement` prefix, and again as the head
   of its stack trace, a line that starts with the exception."
  "Error while evaluating form")

(def ^{:stratum 0} max-compile-errors
  "Distinct compile errors named when a run fails outside any test. A
   broken shared namespace fails every test namespace that requires it;
   five shows the pattern without flooding the implementer prompt."
  5)

(def ^{:stratum 0} workspace-error-pattern
  "A workspace error `poly test` prints, its colors removed, when it refuses
   to run any test: `  Error 107: Missing components in the core project for
   these interfaces: parser`. Group 1 is the error from its number on. Poly
   numbers its errors from 101 and its warnings, which stop no test, from 201."
  #"^\s*(Error 1\d\d: \S.*)$")

(def ^{:stratum 0} max-workspace-errors
  "Workspace errors named when a run fails outside any test. Poly reports a
   missing brick once for each project that lacks it; five shows which brick
   and where without flooding the implementer prompt."
  5)

(def ^{:stratum 0} uncounted-error-listings
  "The error lists a run that failed outside any test names in its summary,
   each under its message heading. Workspace errors come first: while they
   stand, poly runs no test, so they are the cause."
  [[:workspace-errors :verify/workspace-errors]
   [:compile-errors :verify/compile-errors]])

(def ^{:stratum 0} clojure-summary-pattern
  "The whole summary of a clojure.test namespace, or of several printed at once."
  #"(?m)^(?:Ran \d+ tests? containing \d+ assertions?\.\s+){1,51}(?:\d+ failures?, \d+ errors?\.\s+){0,50}\d+ failures?, \d+ errors?\.[ \t]*$")

(def ^{:stratum 0} split-clojure-summary-pattern
  "A clojure.test summary with other threads' lines, at most 500, between its two."
  #"(?m)^(Ran \d+ tests? containing \d+ assertions?\.)[ \t]*\R((?>(?!Ran \d+ tests? |\d+ failures?,).*\R){1,500}?)(\d+ failures?, \d+ errors?\.)[ \t]*$")

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} own-summary-pattern
  "A whole clojure.test or Cargo summary that counts a test."
  (re-pattern (str "(?m)^(?!Ran 0 tests|test result: \\w+\\. 0 passed; 0 failed)(?:" clojure-summary-pattern "|" cargo-summary-pattern ")")))

(comment ::test-output-contract)
