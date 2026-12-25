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
;; `:broken` matches a line anywhere in the output that says the run failed. It
;; catches a failure that no test reports when the command hides the exit code.
;; Repeats are bounded, so a long line costs linear work.
(def ^{:stratum 0} ^:private cargo-format
  "`cargo test --workspace` prints one summary per test binary, and the first
   is often a library with no unit tests."
  {:summary  #"test result: \w+\. \d+ passed; \d+ failed"
   :passed   #"(\d+) passed"
   :failures #"(\d+) failed"
   :broken   #"(?m)^error: (?:doc)?test failed, to rerun"})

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
        broken?   (boolean (some :broken? tallies))]
    (assoc counts :broken? broken?)))

(def ^{:stratum 0} ^:private runner-formats
  "The formats of every runner but Cargo, one entry per runner. Only the first
   of a runner's formats found in the output is counted."
  [;; pytest: `=== 1 failed, 2 passed, 1 xfailed in 0.12s ===`; -q drops the
   ;; `=`. An xfailed test may never have run, so it is not counted. A run
   ;; stopped early names the cause between exclamation marks.
   [{:summary  #"(?m)^(?:=+ )?(?=[^\n]{0,200}?\d (?:x?passed|x?failed|errors?|skipped)\b)(?:\d+ [a-z]+(?: [a-z]+)?, ){0,12}\d+ [a-z]+(?: [a-z]+)? in \d+\.\d+ ?s"
     :passed   #"(\d+) x?passed"
     :failures #"(\d+) failed"
     :errors   #"(\d+) errors?"
     :broken   #"(?m)^(?:INTERNALERROR>|!+ [^\n]+ !+$)"}]
   ;; Jest: `Tests:       1 failed, 2 passed, 3 total`. A suite that did not
   ;; load fails with no test counted.
   [{:summary  #"Tests: +(?:\d+ [a-z]+, ){0,6}\d+ total\b"
     :passed   #"(\d+) passed"
     :failures #"(\d+) failed"
     :broken   #"Test Suites: +[1-9]\d* failed"}]
   ;; Vitest: `      Tests  1 failed | 2 passed (3)`.
   [{:summary  #" Tests +(?:\d+ [a-z]+(?: [a-z]+)? \| ){0,6}\d+ [a-z]+(?: [a-z]+)? \(\d+\)"
     :passed   #"(\d+) (?:passed|expected fail)"
     :failures #"(\d+) failed"
     :broken   #" (?:Test Files +[1-9]\d* failed|Errors +[1-9]\d* error)"}]])

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} plain-text [output]
  (str/replace (str output) color-code-pattern ""))

(defn- ^{:stratum 1} format-tally
  "The tests one format's summary lines count in `text`, or nil when `text`
   has no such line."
  [text {:keys [summary passed failures errors broken]}]
  (when-let [lines (re-seq summary text)]
    (let [summaries (str/join "\n" lines)
          failed    (count-in failures summaries)
          errored   (count-in errors summaries)
          tests     (+ (count-in passed summaries) failed errored)
          broken?   (pos? (count-in broken text))]
      {:tests    tests
       :failures failed
       :errors   errored
       :broken?  broken?})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} cargo-tally
  "The tests Cargo's summaries count in `output`, or nil when it has none."
  [output]
  (format-tally (plain-text output) cargo-format))

(defn ^{:stratum 2} tally
  "The tests that the summaries of every runner but Cargo count in `output`,
   added up, or nil when it has none. `:broken?` is true when a runner said its
   run failed."
  [output]
  (let [text (plain-text output)]
    (some->> runner-formats
             (keep #(some (partial format-tally text) %))
             seq
             total)))

(comment
  (tally "=== 2 passed, 1 skipped in 0.01s ==="))
