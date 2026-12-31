;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.cli.workflow-runner.dependency-attribution-test
  "The terminal event describes the attempt that ended the run."
  (:require [ai.miniforge.cli.workflow-runner.execution :as execution]
            [ai.miniforge.cli.workflow-runner.spec-run-harness :as harness]
            [ai.miniforge.event-stream.interface :as es]
            [ai.miniforge.failure-classifier.interface :as failure]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} failed-attempts [message]
  {:execution/status :failed
   :execution/errors [{:message "Claude 429"} {:message message}]})

(defn- ^{:stratum 0} terminal [pipeline]
  (let [run (harness/run-spec! pipeline {})]
    (es/get-events (:stream run) {:event-type :workflow/failed})))

(deftest ^{:stratum 0} test-interrupted-anomaly-cannot-blame-a-provider
  (let [thrown {:anomaly/ex-class "java.lang.InterruptedException"
                :anomaly/message "Claude 429"}]
    (is (nil? (execution/thrown-failure-options thrown (ex-info "wrapper" thrown))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-the-final-attempt-supplies-the-facts
  (let [message "GitHub 503"
        result (failed-attempts message)
        [event & extra] (terminal (constantly result))]
    (is (empty? extra))
    (is (= (failure/classify {:error/message message}) (:failure/class event)))
    (is (= {:failure/source :external-platform
            :failure/vendor :github
            :dependency/class :outage
            :dependency/retryability :retryable}
           (:failure/attribution event)))))

(deftest ^{:stratum 1} test-exceptions-use-the-original-message
  (let [[event] (terminal (fn [& _] (throw (ex-info "Claude 429" {}))))
        [cancel] (terminal (fn [& _] (throw (InterruptedException. "Claude 429"))))]
    (is (= :anthropic (get-in event [:failure/attribution :failure/vendor])))
    (is (some? cancel))
    (is (not (contains? cancel :failure/class)))
    (is (not (contains? cancel :failure/attribution)))))

(comment ::dependency-attribution-test)
