;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-software-factory.verify.runner-tally
  "Count the tests in the summaries of runners other than clojure.test."
  (:require [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private color-code-pattern
  "A terminal color code, which a runner can print inside its summary."
  #"\u001b\[[0-9;]*m")

;; A format is a map of patterns. `:summary` matches the runner's own summary
;; lines, and the count patterns are read in those lines only. A count pattern
;; with a group adds up the numbers it captures; one without counts its matches.
;; A runner that prints a total gives `:ran`, less `:skipped`, not `:passed`.
;; `:broken` matches a line anywhere in the output that says the run failed. It
;; catches a failure that no test reports when the command hides the exit code,
;; and needs no summary, because a runner can stop before it prints one.
;; `:names-tests` matches a summary line that names a test. A format that has it
;; counted packages, not tests, when no line matches.
;; Repeats are bounded, so a long line costs linear work.
(def ^{:stratum 0} ^:private failed-cargo-binary-pattern
  "Cargo's line for a test binary that failed, crashed or did not build."
  #"(?m)^error: (?:doc)?test failed, to rerun")

(def ^{:stratum 0} ^:private failed-go-package-pattern
  "A failed package's line, which ends with its time or with a reason such as
   `[build failed]`."
  #"(?m)^FAIL\t\S+(?:\t\d| \[)")

(defn- ^{:stratum 0} count-in
  "The numbers `pattern` captures in `text`, added up, or its matches counted
   when it captures nothing. A nil pattern counts 0."
  [pattern text]
  (reduce + 0 (map #(if (vector? %) (parse-long (peek %)) 1)
                   (when pattern (re-seq pattern text)))))

(defn- ^{:stratum 0} total
  "Several runners' tallies as one."
  [tallies]
  (let [counts    (apply merge-with + (map #(select-keys % [:tests :failures :errors]) tallies))
        broken?   (boolean (some :broken? tallies))
        packages? (every? :packages? tallies)]
    (assoc counts :broken? broken? :packages? packages?)))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private cargo-format
  "`cargo test --workspace` prints one summary per test binary, and the first
   is often a library with no unit tests."
  {:summary  #"test result: \w+\. \d+ passed; \d+ failed"
   :passed   #"(\d+) passed"
   :failures #"(\d+) failed"
   :broken   failed-cargo-binary-pattern})

(def ^{:stratum 1} ^:private runner-formats
  "One format per runner. Cargo's summaries are counted by `cargo-tally`, so
   its entry finds only a binary that failed."
  [{:broken failed-cargo-binary-pattern}
   ;; pytest: `=== 1 failed, 2 passed, 1 xfailed in 0.12s ===`; -q drops the
   ;; `=`. An xfailed test may never have run, so it is not counted. A run
   ;; stopped early names the exception between exclamation marks.
   {:summary  #"(?m)^(?:=+ )?(?=[^\n]{0,200}?\d (?:x?passed|x?failed|errors?|skipped)\b)(?:\d+ [a-z]+(?: [a-z]+)?, ){0,12}\d+ [a-z]+(?: [a-z]+)? in \d+\.\d+ ?s"
    :passed   #"(\d+) x?passed"
    :failures #"(\d+) failed"
    :errors   #"(\d+) errors?"
    :broken   #"(?m)^(?:INTERNALERROR>|!+ (?:[\w.]*Interrupted:|KeyboardInterrupt|_pytest\.outcomes\.Exit))"}
   ;; Jest: `Tests:       1 failed, 2 passed, 3 total`. A suite that did not
   ;; load fails with no test counted.
   {:summary  #"Tests: +(?:\d+ [a-z]+, ){0,6}\d+ total\b"
    :passed   #"(\d+) passed"
    :failures #"(\d+) failed"
    :broken   #"Test Suites: +[1-9]\d* failed"}
   ;; Vitest: `      Tests  1 failed | 2 passed (3)`. It pads each title to the
   ;; same width, which tells its `Errors` line from a linter's.
   {:summary  #" Tests +(?:\d+ [a-z]+(?: [a-z]+)? \| ){0,6}\d+ [a-z]+(?: [a-z]+)? \(\d+\)"
    :passed   #"(\d+) (?:passed|expected fail)"
    :failures #"(\d+) failed"
    :broken   #" Test Files  [1-9]\d* failed|     Errors  [1-9]\d* error"}
   ;; Go names a package's tests only under -v, or when one fails, and then the
   ;; package's own line. That line counts only when no named test, whose match
   ;; ends in `: `, comes right before it. A subtest's line is indented and
   ;; counts with its parent.
   {:summary     #"(?m)^(?:--- (?:PASS|FAIL|SKIP): |(?:ok  |FAIL|\?   )\t[^\n]*)"
    :passed      #"(?m)^--- PASS|(?<!: \n)^ok  \t(?![^\n]*\[no tests to run\])"
    :failures    #"(?m)^--- FAIL"
    :broken      failed-go-package-pattern
    :names-tests #"(?m)^--- "}
   ;; Maven Surefire and Failsafe print one totals line per module. A class's
   ;; own line goes on to its elapsed time, so it is not counted again.
   {:summary  #"(?m)Tests run: \d+, Failures: \d+, Errors: \d+, Skipped: \d+(?:, Flakes: \d+)?[ \t]*$"
    :ran      #"run: (\d+)"
    :skipped  #"Skipped: (\d+)"
    :failures #"Failures: (\d+)"
    :errors   #"Errors: (\d+)"
    :broken   #"\[INFO\] BUILD FAILURE"}])

(defn- ^{:stratum 1} plain-text [output]
  (str/replace (str output) color-code-pattern ""))

(defn- ^{:stratum 1} format-tally
  "What one format finds in `text`, or nil when `text` has neither a summary
   line nor a line that says the run failed."
  [text {:keys [summary passed ran skipped failures errors broken names-tests]}]
  (let [lines   (when summary (re-seq summary text))
        broken? (pos? (count-in broken text))]
    (when (or lines broken?)
      (let [summaries (str/join "\n" lines)
            failed    (count-in failures summaries)
            errored   (count-in errors summaries)
            tests     (if ran
                        (- (count-in ran summaries) (count-in skipped summaries))
                        (+ (count-in passed summaries) failed errored))
            packages? (and (some? names-tests) (nil? (re-find names-tests summaries)))]
        {:tests     tests
         :failures  failed
         :errors    errored
         :broken?   broken?
         :packages? packages?}))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} cargo-tally
  "The tests Cargo's summaries count in `output`, or nil when it has none."
  [output]
  (let [text (plain-text output)]
    (when (re-find (:summary cargo-format) text)
      (format-tally text cargo-format))))

(defn ^{:stratum 2} tally
  "The tests that the summaries of every runner but Cargo count in `output`,
   added up, or nil when no runner reported in it. `:broken?` is true when any
   runner, Cargo included, said its run failed, and `:packages?` when only
   packages were counted."
  [output]
  (let [text (plain-text output)]
    (some->> runner-formats
             (keep (partial format-tally text))
             seq
             total)))

(comment
  (tally "=== 2 passed, 1 skipped in 0.01s ==="))
