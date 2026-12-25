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
   when it captures nothing."
  [pattern text]
  (reduce + 0 (map #(if (vector? %) (parse-long (peek %)) 1)
                   (re-seq pattern text))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} plain-text [output]
  (str/replace (str output) color-code-pattern ""))

(defn- ^{:stratum 1} format-tally
  "The tests one format's summary lines count in `text`, or nil when `text`
   has no such line."
  [text {:keys [summary passed failures broken]}]
  (when-let [lines (re-seq summary text)]
    (let [summaries (str/join "\n" lines)
          failed    (count-in failures summaries)
          tests     (+ (count-in passed summaries) failed)
          broken?   (pos? (count-in broken text))]
      {:tests    tests
       :failures failed
       :errors   0
       :broken?  broken?})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} cargo-tally
  "The tests Cargo's summaries count in `output`, or nil when it has none."
  [output]
  (format-tally (plain-text output) cargo-format))

(comment
  (cargo-tally "test result: ok. 2 passed; 0 failed"))
