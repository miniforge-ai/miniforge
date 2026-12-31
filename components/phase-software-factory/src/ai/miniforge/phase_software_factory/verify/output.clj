;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-software-factory.verify.output
  "Parse test output and build bounded verification summaries."
  (:require [ai.miniforge.phase-software-factory.verify.output-config :as config]
            [ai.miniforge.phase-software-factory.verify.compile-error :as compile-error]
            [ai.miniforge.phase-software-factory.verify.failure-block :as block]
            [ai.miniforge.phase-software-factory.verify.result :as result]
            [ai.miniforge.phase-software-factory.verify.runner-tally :as runner-tally]
            [ai.miniforge.phase-software-factory.verify.workspace-error :as workspace-error]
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
   it; the exit code and any compile or workspace errors found in `output`
   travel for the summary. Counted failures are never topped up."
  [parsed exit-code output]
  (let [compile-errors (compile-error/listed output)
        workspace-errors (workspace-error/listed output)]
    (cond-> (assoc parsed :error-count 1 :uncounted-error? true :exit-code exit-code)
      (seq compile-errors) (assoc :compile-errors compile-errors)
      (seq workspace-errors) (assoc :workspace-errors workspace-errors))))

(defn- ^{:stratum 0} exit-message
  "Why a run that named no failing test failed: its exit code, and the
   signal it likely stands for when the code is `config/signal-exit-base`
   plus a signal number. The code alone cannot prove a signal: a program
   can exit with it directly. Exit 0 means the runner's own output said the
   run failed and the command hid its exit code."
  [exit-code]
  (let [signal (- exit-code config/signal-exit-base)]
    (cond
      (zero? exit-code) (messages/t :verify/hidden-failure)
      (<= 1 signal config/max-signal) (messages/t :verify/killed-by-signal {:exit-code exit-code :signal signal})
      :else (messages/t :verify/exited-without-failure {:exit-code exit-code}))))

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

(defn- ^{:stratum 0} unsummarized-headline
  [exit-code]
  (if (or (nil? exit-code) (zero? exit-code))
    (messages/t :verify/output-unparseable)
    (messages/t :verify/exited-unsummarized {:exit-code exit-code})))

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

(defn- ^{:stratum 0} clojure-summary? [output]
  (and (some? (re-find config/ran-tests-pattern output))
       (some? (re-find config/namespace-summary-pattern output))))

(defn- ^{:stratum 0} after-last-summary
  "The part of the plain `text` after its last Cargo or clojure.test summary that
   counts a test, or all of it. A test prints before its runner's summary, so what
   looks like another runner's counts only where a later command printed it."
  [text]
  (peek (str/split text config/own-summary-pattern -1)))

(defn- ^{:stratum 0} conclusive?
  "Whether a result shows a failure, or a test or a package that passed."
  [{:keys [passed? test-count package-count] :or {package-count 0}}]
  (or (not passed?) (pos? (+ test-count package-count))))

(defn ^{:stratum 0} verify-passed-message
  "What passed. A package whose tests were not counted is called a package."
  [{:keys [test-count package-count] :or {test-count 0 package-count 0}}]
  (messages/t (cond
                (zero? package-count) :verify/tests-passed
                (zero? test-count)    :verify/packages-passed
                :else                 :verify/tests-and-packages-passed)
              {:pass-count test-count :package-count package-count}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} parse-tally
  "The result of a run whose summaries `runner-tally` counted. These runners
   count tests, not assertions, so both fields hold the tests."
  [{:keys [tests passes packages failures errors broken?]} output exit-code]
  (let [clean?  (and (zero? failures) (zero? errors))
        passed? (and clean? (not broken?) (zero? exit-code))]
    (cond-> (assoc (result/summary passed? tests tests failures errors output) :pass-count passes)
      (pos? packages) (assoc :package-count packages)
      (and clean? (not passed?)) (uncounted-exit-result exit-code nil))))

(defn- ^{:stratum 1} combined-result
  "One result for a run, from those of each summary in its output. The first
   that counted a failure, or else that failed outside any test, decides its
   verdict. What ran and the counted failures are added up, with their details.
   A compile error counts anywhere in `output`, as it has no summary."
  [results output exit-code]
  (let [failed  (remove :passed? results)
        counted (remove :uncounted-error? failed)
        add-up  (fn [ks rs] (apply merge-with + (map #(select-keys % ks) rs)))
        result  (merge (first (concat counted failed results))
                       (add-up [:test-count :pass-count :assertion-count :package-count] results)
                       (add-up [:fail-count :error-count] counted)
                       {:output output :failures (vec (take config/max-failure-blocks (mapcat :failures results)))})]
    (cond-> result
      (:uncounted-error? result) (uncounted-exit-result exit-code output))))

(defn- ^{:stratum 1} parse-no-tests [output exit-code]
  (cond-> (assoc (result/summary (zero? exit-code) 0 0 0 0 output) :no-tests? true)
    (not (zero? exit-code)) (uncounted-exit-result exit-code output)))

(defn- ^{:stratum 1} parse-clojure [output exit-code]
  (let [summed-failures (sum-groups config/namespace-summary-pattern 1 output)
        summed-errors (sum-groups config/namespace-summary-pattern 2 output)
        clean? (and (zero? summed-failures) (zero? summed-errors))
        ;; A namespace that stopped before its summary can hide behind exit 0.
        passed? (and clean? (every? zero? (cons exit-code (header-counts (unfinished-namespace output)))))
        clean-failure? (and clean? (not passed?))
        failing-output (if clean-failure? (unfinished-namespace output) output)
        blocks (if passed? [] (failure-blocks failing-output))
        [failures errors] (if clean-failure?
                            (header-counts failing-output)
                            [summed-failures summed-errors])
        tests (sum-groups config/ran-tests-pattern 1 output)
        assertions (sum-groups config/ran-tests-pattern 2 output)]
    (cond-> (assoc (result/summary passed? tests assertions failures errors output) :failures blocks)
      ;; It counts failed assertions, and one test can have several, so each
      ;; summary gives the fewest that passed. For mixed ones it is an estimate.
      (not clean?) (assoc :pass-count (reduce + 0 (for [summary (re-seq config/clojure-summary-pattern output)]
                                                    (max 0 (- (sum-groups config/ran-tests-pattern 1 summary)
                                                              (sum-groups config/namespace-summary-pattern 1 summary)
                                                              (sum-groups config/namespace-summary-pattern 2 summary))))))
      (uncounted-exit? failures errors exit-code) (uncounted-exit-result exit-code output))))

(defn- ^{:stratum 1} parse-unsummarized
  "Output with no clojure.test summary. Failure headers in it are a run
   stopped inside its first namespace, so they count; output without them
   cannot be read."
  [output exit-code]
  (let [[failures errors] (header-counts output)]
    (if (pos? (+ failures errors))
      (assoc (result/summary false 0 0 failures errors output) :failures (failure-blocks output))
      (assoc (result/test-error-result output) :parse-error? true :exit-code exit-code))))

(defn- ^{:stratum 1} parse-error-message [results]
  (let [preview (not-empty (bounded-output-preview (:output results)))]
    (str (unsummarized-headline (:exit-code results)) (when preview (str "\n" preview)))))

(defn- ^{:stratum 1} uncounted-exit-message
  [results]
  (apply str (exit-message (:exit-code results))
         (for [[errors-key heading] config/uncounted-error-listings
               :let [errors (get results errors-key)]
               :when (seq errors)]
           (str "\n" (messages/t heading) "\n" (bounded-output-preview (str/join "\n" errors))))))

(defn- ^{:stratum 1} failure-count-message [results failures errors]
  (let [names (map :test (:failures results))
        counts (messages/t :verify/tests-failed {:fail-count failures
                                                 :error-count errors})]
    (cond-> counts
      (seq names) (str " " (messages/t :verify/failing-tests {:tests (failing-test-list names)})))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} parse-test-output
  "Parse a test run's output. A test summary wins over a runner's no-work
   line: a multi-command run can print both, and the summary counts the
   tests that ran. Cargo and clojure.test summaries count anywhere in the `plain`
   text, other runners' only in `rest-text`. A workspace's lines are read apart."
  ([output exit-code]
   (let [plain (runner-tally/plain-text output)] (parse-test-output output plain plain exit-code)))
  ([output plain rest-text exit-code]
   (let [cargo    (runner-tally/cargo-tally plain)
         ;; A Rust test can print a clojure.test summary.
         outside  (runner-tally/outside-cargo-tests plain)
         clojure? (clojure-summary? outside)
         own      (cond-> []
                    cargo    (conj (parse-tally cargo output exit-code))
                    clojure? (conj (parse-clojure outside exit-code)))
         later    (after-last-summary rest-text)
         others   (runner-tally/tally later)
         stopped? (and (not clojure?) (some pos? (header-counts later)))
         no-work? (re-find config/no-work-pattern plain)
         rests    (runner-tally/by-workspace later)
         prefixed (for [[prefix text] (runner-tally/by-workspace plain)]
                    (parse-test-output text text (get rests prefix "") exit-code))
         ;; One stream's no-work line does not excuse another that ran no test.
         idle?    (and (every? :no-tests? prefixed) (or no-work? (and (seq prefixed) (not others))))
         results  (cond-> (into own (remove (some-fn :parse-error? :no-tests?)) prefixed)
                    stopped? (conj (parse-unsummarized later exit-code))
                    others   (conj (parse-tally others output exit-code)))]
     (cond
       (some conclusive? results) (combined-result results output exit-code)
       (and idle? (empty? own))   (parse-no-tests output exit-code)
       :else (assoc (parse-unsummarized rest-text exit-code) :output output)))))

(defn ^{:stratum 2} verify-failure-message [results failures errors]
  (cond
    (some results [:timed-out? :output-limit? :output-unsettled? :deadline-passed? :interrupted?])
    (str (:output results))
    (:parse-error? results) (parse-error-message results)
    (and (:uncounted-error? results) (:exit-code results)) (uncounted-exit-message results)
    :else (failure-count-message results failures errors)))

(comment ::test-output-language)
