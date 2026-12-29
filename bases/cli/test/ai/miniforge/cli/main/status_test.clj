;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.cli.main.status-test
  (:require [ai.miniforge.cli.main.status.history :as history]
            [ai.miniforge.cli.main.status.presentation :as presentation]
            [ai.miniforge.cli.main.status.summary :as summary]
            [ai.miniforge.cli.app-config :as app-config]
            [ai.miniforge.cli.messages :as messages]
            [ai.miniforge.event-stream.interface :as events]
            [ai.miniforge.workflow-resume.interface :as resume]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} context [flag]
  (assoc {:completed? false :failed? false :dag-paused? false :event-count 0} flag true))

(defn- ^{:stratum 0} row [workflow-id at]
  {:workflow-id workflow-id :last-updated at :status :running
   :event-count 0 :completed-phases [] :completed-dag-task-count 0})

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} read-fixture [workflow-id]
  (case workflow-id
    "old" (row workflow-id "2026-09-01T00:00:00Z")
    "new" (row workflow-id "2026-10-01T00:00:00Z")
    (throw (IllegalStateException. "unreadable fixture"))))

(deftest ^{:stratum 1} terminal-statuses-do-not-require-a-last-event
  (doseq [[flag expected] [[:completed? :completed] [:failed? :failed] [:dag-paused? :paused]]]
    (with-redefs [events/read-workflow-events-by-id (constantly [])
                  resume/reconstruct-context (constantly (context flag))]
      (let [result (summary/read-workflow "test-workflow")]
        (is (= expected (:status result)))
        (is (nil? (:last-updated result)))
        (is (zero? (:completed-dag-task-count result)))))))

(deftest ^{:stratum 1} a-cancelled-run-reads-as-cancelled
  (doseq [[snapshot history] [[{:execution/status :cancelled} []]
                              [nil [{:event/type :workflow/cancelled}]]]]
    (with-redefs [events/read-workflow-events-by-id (constantly history)
                  resume/reconstruct-context
                  (constantly (assoc (context :event-count) :machine-snapshot snapshot))]
      (is (= :cancelled (:status (summary/read-workflow "test-workflow")))
          "not running, stale or failed (N2 2.2)"))))

(deftest ^{:stratum 1} presentation-handles-empty-and-partial-summaries
  (is (.contains (with-out-str (presentation/print-all [])) (messages/t :status/value-none)))
  (is (.contains (with-out-str (presentation/print-workflow (row "test" nil))) "test")))

(deftest ^{:stratum 1} local-status-never-promotes-execution-claims
  (let [summary (assoc (row "local-result" nil) :execution/mode :governed :evidence/runtime-id "private-provider")
        detail (with-out-str (presentation/print-workflow summary))
        listing (with-out-str (presentation/print-all [summary]))]
    (doseq [output [detail listing]]
      (is (.contains output "local-result"))
      (is (.contains output (messages/t :workflow-history/unverified)))
      (is (not (.contains output "private-provider")))
      (is (not (.contains output "governed"))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} discovery-is-empty-on-first-run-and-skips-unreadable-workflows
  (with-redefs [app-config/events-dir (constantly "unused-fixture-directory")
                events/stored-workflow-ids (constantly [])]
    (is (empty? (history/newest-first))))
  (with-redefs [app-config/events-dir (constantly "unused-fixture-directory")
                events/stored-workflow-ids (constantly ["old" "broken" "new"])
                summary/read-workflow read-fixture]
    (is (= ["new" "old"] (mapv :workflow-id (history/newest-first))))))

(comment
  (clojure.test/run-tests 'ai.miniforge.cli.main.status-test))
