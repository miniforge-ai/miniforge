;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-software-factory.verify.runner-tally
  "Count the tests in the summaries of runners other than clojure.test."
  (:require [ai.miniforge.phase-software-factory.verify.output-config :as config]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private color-code-pattern
  "A terminal color code, which a runner can print inside its summary."
  #"\u001b\[[0-9;]*m")

(def ^{:stratum 0} ^:private workspace-line-pattern
  "A line behind the prefix a workspace tool adds: `web:test: `,
   `packages/web test: ` or `[@acme/ui]: `. A tool that runs another adds a
   second one. A log label such as `Expected: ` or `[info]: ` is not one. The
   `++` takes all prefixes without backtracking, however many there are."
  #"(?m)^((?:(?:\[(?!(?:trace|debug|info|warn|warning|error)\])[a-z\d@./_-]+\]:|(?:[\w@./-]+:|(?=[^ \n]*[./])[\w@./-]+ )test(?:[:-][\w:-]+)?:) )++)(.*)$")

;; A format is a map of patterns. `:summary` matches the runner's own summary
;; lines, and the count patterns are read in those lines only. Summary and
;; failure lines are matched whole where the runner ends them the same way, so
;; that text quoting one does not count. A count pattern
;; with a group adds up the numbers it captures; one without counts its matches.
;; A runner that prints a total gives `:ran`, less `:skipped`, not `:passed`.
;; `:broken` matches a line anywhere in the output that says the run failed. It
;; catches a failure that no test reports when the command hides the exit code,
;; and needs no summary, because a runner can stop before it prints one.
;; `:packages` matches a line that stands for a package whose tests are not
;; counted. `:repeated` matches a line for an error in a test that the summary
;; also counts as passed or failed. `:idle` matches the summary lines of tests
;; that ran nothing, whose passes do not count.
;; Repeats are bounded, so a long line costs linear work.
(def ^{:stratum 0} ^:private failed-cargo-binary-pattern
  "Cargo's line for a test binary that failed, crashed or did not build."
  #"(?m)^error: (?:doc)?test failed, to rerun")

(defn- ^{:stratum 0} count-in
  "The numbers `pattern` captures in `text`, added up, or its matches counted
   when it captures nothing. A nil pattern counts 0."
  [pattern text]
  (reduce + 0 (map #(if (vector? %) (parse-long (peek %)) 1)
                   (when pattern (re-seq pattern text)))))

(defn- ^{:stratum 0} total
  "Several runners' tallies as one."
  [tallies]
  (assoc (apply merge-with + (map #(dissoc % :broken?) tallies))
         :broken? (boolean (some :broken? tallies))))

(defn ^{:stratum 0} outside-cargo-tests
  "`text` without what Cargo's finished test binaries printed, from each one's
   `running N tests` to its summary. A binary that crashed has no summary, so
   what it printed stays."
  [text]
  (let [[before & binaries] (str/split text #"(?m)^running \d+ tests?$")]
    (str/join "\n" (cons before (map #(peek (str/split % config/cargo-summary-pattern 2)) binaries)))))

(def ^{:stratum 0} ^:private cargo-format
  "One summary per test binary. The first is often a library with no unit tests."
  {:summary  config/cargo-summary-pattern
   :passed   #"(\d+) passed"
   :failures #"(\d+) failed"})

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private runner-formats
  "One format per runner. Cargo's summaries are counted by `cargo-tally`, so
   its entry finds only a binary that failed."
  [{:broken failed-cargo-binary-pattern}
   ;; pytest: `=== 1 failed, 2 passed, 1 xfailed in 0.12s ===`; -q drops the
   ;; `=`. An xfailed test may never have run, so it is not counted. A run
   ;; stopped early names the exception between exclamation marks.
   {:summary  #"(?m)^(?:=+ )?(?=[^\n]{0,200}?\d (?:x?passed|x?failed|errors?|skipped)\b)(?:\d+ [a-z]+(?: [a-z]+)?, ){0,12}\d+ [a-z]+(?: [a-z]+)? in \d+\.\d+ ?s(?:econds)?(?: \((?:\d+ days?, )?[\d:]+\))?(?: =+)?$"
    :passed   #"(\d+) x?passed"
    :failures #"(\d+) failed"
    :errors   #"(\d+) errors?"
    :repeated #"(?m)^_+ ERROR at teardown of "
    :broken   #"(?m)^(?:INTERNALERROR>|!+ (?:[\w.]*Interrupted:|KeyboardInterrupt|_pytest\.outcomes\.Exit))"}
   ;; Jest: `Tests:       1 failed, 2 passed, 3 total`. A suite that did not
   ;; load fails with no test counted.
   {:summary  #"(?m)^Tests: +(?:\d+ [a-z]+, ){0,6}\d+ total$"
    :passed   #"(\d+) passed"
    :failures #"(\d+) failed"
    :broken   #"(?m)^Test Suites: +[1-9]\d* failed, [^\n]* total$"}
   ;; Vitest: `      Tests  1 failed | 2 passed (3)`. It pads each title to the
   ;; same width, which tells its `Errors` line from a linter's.
   {:summary  #"(?m)^      Tests  (?:\d+ [a-z]+(?: [a-z]+)? \| ){0,6}\d+ [a-z]+(?: [a-z]+)? \(\d+\)$"
    :passed   #"(\d+) (?:passed|expected fail)"
    :failures #"(\d+) failed"
    :broken   #"(?m)^(?: Test Files  [1-9]\d* failed[^\n]* \(\d+\)|     Errors  [1-9]\d* errors?)$"}
   ;; Go names a package's tests only under -v, or when one fails, and then the
   ;; package's own line, which ends with its time, `(cached)` or a reason such
   ;; as `[build failed]`. That line counts only when neither a named test nor
   ;; the warning that no test ran comes right before it. Text that a test's
   ;; setup prints can start the warning's line. A subtest's line is indented
   ;; and counts with its parent.
   {:summary  #"(?m)^(?:--- (?:PASS|FAIL|SKIP): \S+ \(\d+\.\d+s\)|(?:ok  |FAIL|\?   )\t.*)$|testing: warning: no (?:tests to run|fuzz tests to fuzz)$"
    :passed   #"(?m)^--- PASS: "
    :packages #"(?m)(?<!(?:s\)|to run|to fuzz)\n)^ok  \t\S+\t(?:\d+\.\d+s|\(cached\))(?:\tcoverage: .*| ?\[.*\])?(?<!\[no (?:tests to run|fuzz tests to fuzz)\])$"
    :failures #"(?m)^--- FAIL: "
    ;; Go calls a test passed even when `-run` matched none of its subtests.
    :idle     #"(?m)(?<!s\)\n)^(?:--- .*\n)++testing: warning: no tests to run$"
    :broken   #"(?m)^FAIL\t\S+(?:\t\d+\.\d+s| \[.*\])$"}
   ;; Maven Surefire and Failsafe print one totals line per module. A class's
   ;; own line goes on to its elapsed time, so it is not counted again.
   {:summary  #"(?m)^(?:\[[A-Z]+\] +)?Tests run: \d+, Failures: \d+, Errors: \d+, Skipped: \d+(?:, Flakes: \d+)?[ \t]*$"
    :ran      #"run: (\d+)"
    :skipped  #"Skipped: (\d+)"
    :failures #"Failures: (\d+)"
    :errors   #"Errors: (\d+)"
    :broken   #"(?m)^\[INFO\] BUILD FAILURE$"}])

(defn ^{:stratum 1} plain-text
  "`output` without colors, and with lines that split a clojure.test summary after it."
  [output]
  (-> (str/replace (str output) color-code-pattern "")
      (str/replace config/split-clojure-summary-pattern "$1\n$3\n$2")))

(defn- ^{:stratum 1} format-tally
  "What one format finds in `text`, or nil when `text` has neither a summary
   line nor a line that says the run failed. Each summary is read with the text
   before it, so that one run's errors leave another run's passes alone."
  [text {:keys [summary passed ran skipped failures errors repeated broken packages idle]}]
  (let [lines   (when summary (re-seq summary text))
        unrun   (- (count-in passed (str/join "\n" (when idle (re-seq idle (str/join "\n" lines))))))
        broken? (pos? (count-in broken text))
        runs    (for [[line before] (map vector lines (when lines (str/split text summary -1)))
                      :let [failed  (count-in failures line)
                            errored (count-in errors line)
                            tests   (if ran
                                      (- (count-in ran line) (count-in skipped line))
                                      (- (+ (count-in passed line) failed errored)
                                         (min errored (count-in repeated before))))]]
                  {:tests tests :passes (max 0 (- tests failed errored)) :failures failed :errors errored})]
    (when (or lines broken?)
      (assoc (apply merge-with + {:tests unrun :passes unrun :failures 0 :errors 0} runs)
             :packages (count-in packages (str/join "\n" lines))
             :broken? broken?))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} by-workspace
  "What each workspace printed in the plain `text`: prefix to its own plain text.
   Workspaces can run at once, so their lines can be mixed. The texts hold no
   prefixes, so they have no workspaces of their own."
  [text]
  (update-vals (group-by second (re-seq workspace-line-pattern text))
               #(plain-text (str/join "\n" (map peek %)))))

(defn ^{:stratum 2} cargo-tally
  "The tests Cargo's summaries count in the plain `text`, or nil without one.
   `:broken?` is true when Cargo said a binary failed, not when a test printed
   that line."
  [text]
  (when-let [counted (format-tally text cargo-format)]
    (assoc counted :broken? (some? (re-find failed-cargo-binary-pattern (outside-cargo-tests text))))))

(defn ^{:stratum 2} tally
  "The tests that the summaries of every runner but Cargo count in the plain
   `text`, added up, or nil when no runner reported. `:packages` counts the
   packages whose tests it could not count. `:broken?` is true when any runner,
   Cargo included, said its run failed. Workspaces' lines are left out."
  [text]
  (let [unprefixed (str/replace text workspace-line-pattern "")]
    (some-> (seq (keep (partial format-tally unprefixed) runner-formats)) total)))

(comment (tally "=== 2 passed, 1 skipped in 0.01s ==="))
