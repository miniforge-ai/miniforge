;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-software-factory.verify.output
  "Parse test output and build bounded verification summaries."
  (:require [ai.miniforge.phase-software-factory.verify.output-config :as config]
            [ai.miniforge.phase-software-factory.verify.failure-block :as block]
            [ai.miniforge.phase-software-factory.verify.result :as result]
            [ai.miniforge.phase-software-factory.messages :as messages]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} sum-groups
  "Sum capture group `group` over every match of `pattern` in `output`."
  [pattern group output]
  (reduce + 0 (map #(parse-long (nth % group)) (re-seq pattern output))))

(defn- ^{:stratum 0} uncounted-exit?
  "True when every count is clean yet the runner exited non-zero: the run
   failed outside any test (a brick that failed to compile leaves no
   summary line; a killed test process stops before printing one)."
  [fail-count error-count exit-code]
  (and (zero? fail-count) (zero? error-count) (not (zero? exit-code))))

(defn- ^{:stratum 0} unfinished-namespace
  "The output after its last namespace summary line: what a stopped run's
   unfinished namespace printed. Assumes namespaces print one after
   another, as clojure.test and poly test print them: a failure header
   before a clean summary then belongs to a namespace that reported no
   failure, so a test printed it."
  [output]
  (->> (str/split-lines (str output))
       reverse
       (take-while #(nil? (re-find config/namespace-summary-pattern %)))
       reverse
       (str/join "\n")))

(defn- ^{:stratum 0} header-counts
  "[failures errors] counted from every FAIL / ERROR header in `output`,
   past the cap on kept blocks. A run stopped after a namespace's failure
   block, before its summary line, leaves the summed counts clean; its
   headers still show the tests that failed."
  [output]
  (let [tags (frequencies (keep #(second (re-find config/failure-header-pattern %))
                                (str/split-lines (str output))))]
    [(get tags "FAIL" 0) (get tags "ERROR" 0)]))

(defn- ^{:stratum 0} uncounted-exit-result
  "`parsed` with one error that stands for the non-zero exit, so a failed run
   never reports 0 errors. `:uncounted-error?` marks that no test reported
   it; the exit code and any compile errors found in the output travel for
   the summary. Counted failures are never topped up."
  [parsed exit-code found-errors]
  (cond-> (assoc parsed :error-count 1 :uncounted-error? true :exit-code exit-code)
    (seq found-errors) (assoc :compile-errors found-errors)))

(defn- ^{:stratum 0} exit-message
  "Why a run that named no failing test failed: its exit code, and the
   signal it likely stands for when the code is `config/signal-exit-base`
   plus a signal number. The code alone cannot prove a signal: a program
   can exit with it directly."
  [exit-code]
  (let [signal (- exit-code config/signal-exit-base)]
    (if (<= 1 signal config/max-signal)
      (messages/t :verify/killed-by-signal {:exit-code exit-code :signal signal})
      (messages/t :verify/exited-without-failure {:exit-code exit-code}))))

(defn- ^{:stratum 0} compile-errors
  "Each distinct compile error in `output`, once, with the cause printed
   beside it, less poly's trailing form. A copy without a cause, as a stack
   trace prints it, gives way to a copy of the same error with one."
  [output]
  (let [found (distinct (for [[_ header cause] (re-seq config/compile-error-pattern (str output))]
                          [header (some-> cause (str/replace config/form-trailer-pattern "")
                                          str/trim not-empty)]))
        caused (set (keep (fn [[header cause]] (when cause header)) found))]
    (into []
          (comp (remove (fn [[header cause]] (and (nil? cause) (caused header))))
                (map (fn [[header cause]] (str/join " " (remove nil? [header cause]))))
                (take config/max-compile-errors))
          found)))

(defn- ^{:stratum 0} failing-test-list
  "Comma-separated failing test names, at most `config/max-named-failures`, with
   the remainder counted."
  [names]
  (let [shown (take config/max-named-failures names)
        extra (- (count names) (count shown))
        listed (str/join ", " shown)]
    (if (pos? extra)
      (messages/t :verify/more-failing-tests {:tests listed
                                            :count extra})
      listed)))

(defn- ^{:stratum 0} bounded-output-preview
  "Return a bounded, trimmed preview of test runner output."
  [output]
  (let [trimmed (str/trim (str output))]
    (cond-> (subs trimmed 0 (min (count trimmed) config/verify-error-preview-limit))
      (> (count trimmed) config/verify-error-preview-limit)
      (str config/truncated-output-suffix))))

(defn- ^{:stratum 0} failure-blocks
  "Every `FAIL in` / `ERROR in` block in clojure.test output, in order,
   capped at `config/max-failure-blocks`. Names the failing tests so a consumer
   three namespaces into a 6,000-line run is not hidden behind the first
   namespace's clean summary."
  [output]
  (let [lines (vec (str/split-lines (str output)))]
    (->> (keep-indexed block/failure-header-index lines)
         (take config/max-failure-blocks)
         (mapv #(block/failure-block (subvec lines %))))))

(defn- ^{:stratum 0} parse-cargo
  "Sum every test binary's `test result:` summary; `cargo test --workspace`
   prints one per binary, and the first is often a library with no unit tests."
  [output exit-code]
  (let [counts (for [[_ _ passed-text failed-text]
                     (re-seq #"test result: (\w+)\. (\d+) passed; (\d+) failed" output)]
                 [(parse-long passed-text) (parse-long failed-text)])
        passed (reduce + 0 (map first counts))
        failed (reduce + 0 (map second counts))
        tests (+ passed failed)]
    (result/summary (zero? exit-code) tests tests failed 0 output)))

(defn- ^{:stratum 0} clojure-summary? [output]
  (and (some? (re-find config/ran-tests-pattern output))
       (some? (re-find config/namespace-summary-pattern output))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} parse-no-tests [output exit-code]
  (cond-> (assoc (result/summary (zero? exit-code) 0 0 0 0 output) :no-tests? true)
    (not (zero? exit-code)) (uncounted-exit-result exit-code (compile-errors output))))

(defn- ^{:stratum 1} parse-clojure [output exit-code]
  (let [summed-failures (sum-groups config/namespace-summary-pattern 1 output)
        summed-errors (sum-groups config/namespace-summary-pattern 2 output)
        clean? (and (zero? summed-failures) (zero? summed-errors))
        passed? (and clean? (zero? exit-code))
        clean-failure? (and clean? (not passed?))
        failing-output (if clean-failure? (unfinished-namespace output) output)
        blocks (if passed? [] (failure-blocks failing-output))
        [failures errors] (if clean-failure?
                            (header-counts failing-output)
                            [summed-failures summed-errors])
        tests (sum-groups config/ran-tests-pattern 1 output)
        assertions (sum-groups config/ran-tests-pattern 2 output)]
    (cond-> (assoc (result/summary passed? tests assertions failures errors output) :failures blocks)
      (uncounted-exit? failures errors exit-code) (uncounted-exit-result exit-code (compile-errors output)))))

(defn- ^{:stratum 1} parse-unsummarized
  "Output with no clojure.test summary. Failure headers in it are a run
   stopped inside its first namespace, so they count; output without them
   cannot be read."
  [output]
  (let [[failures errors] (header-counts output)]
    (if (pos? (+ failures errors))
      (assoc (result/summary false 0 0 failures errors output) :failures (failure-blocks output))
      (assoc (result/test-error-result output) :parse-error? true))))

(defn- ^{:stratum 1} parse-error-message [results]
  (let [preview (not-empty (bounded-output-preview (:output results)))]
    (str (messages/t :verify/output-unparseable) (when preview (str "\n" preview)))))

(defn- ^{:stratum 1} uncounted-exit-message
  [results]
  (let [errors (:compile-errors results)]
    (cond-> (exit-message (:exit-code results))
      (seq errors) (str "\n" (messages/t :verify/compile-errors) "\n"
                        (bounded-output-preview (str/join "\n" errors))))))

(defn- ^{:stratum 1} failure-count-message [results failures errors]
  (let [names (map :test (:failures results))
        counts (messages/t :verify/tests-failed {:fail-count failures
                                               :error-count errors})]
    (cond-> counts
      (seq names) (str " " (messages/t :verify/failing-tests {:tests (failing-test-list names)})))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} parse-test-output [output exit-code]
  (cond
    (re-find #"(?i)No changed bricks|nothing to test" output) (parse-no-tests output exit-code)
    (re-find #"test result:" output) (parse-cargo output exit-code)
    (clojure-summary? output) (parse-clojure output exit-code)
    :else (parse-unsummarized output)))

(defn ^{:stratum 2} verify-failure-message [results failures errors]
  (cond
    (some results [:timed-out? :output-limit? :output-unsettled?]) (str (:output results))
    (:parse-error? results) (parse-error-message results)
    (and (:uncounted-error? results) (:exit-code results)) (uncounted-exit-message results)
    :else (failure-count-message results failures errors)))

(comment ::test-output-language)
