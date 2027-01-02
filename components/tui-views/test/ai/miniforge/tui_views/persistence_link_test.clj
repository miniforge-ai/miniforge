;; Title: Miniforge.ai
;; Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.tui-views.persistence-link-test
  (:require [ai.miniforge.tui-views.persistence :as history]
            [ai.miniforge.tui-views.persistence.summary :as summary]
            [ai.miniforge.tui-views.test-util :as util]
            [ai.miniforge.tui-views.update.events :as events]
            [ai.miniforge.tui-views.update.navigation :as nav]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} replay-follows-the-last-lifecycle-transition-test
  (let [id (random-uuid)
        started (history/workflow-started-event id {:name "opsv"})
        failed (history/workflow-failed-event id :timeout)
        resumed [started failed {:event/type :workflow/resumed :workflow/id id}]
        cancellation {:event/type :workflow/cancelled :workflow/id id
                      :workflow/duration-ms 27}]
    (is (= :running (summary/derive-status resumed)))
    (is (< (summary/derive-progress resumed) 100))
    (is (nil? (:error (history/detail-from-events id resumed))))
    (doseq [cancelled [[started cancellation] (conj resumed cancellation)]]
      (is (= :cancelled (summary/derive-status cancelled)))
      (is (= 100 (summary/derive-progress cancelled)))
      (is (= 27 (:duration-ms (history/detail-from-events id cancelled)))))))

(defn- ^{:stratum 0} bundle-id [detail]
  (get-in detail [:evidence :bundle-id]))

(deftest ^{:stratum 0} replay-keeps-agent-state-and-failure-distinct-test
  (doseq [[kind status error] [[:agent/started :started nil]
                               [:agent/completed :completed nil]
                               [:agent/status :failed nil]
                               [:agent/failed :failed :timeout]]]
    (let [event {:event/type kind :agent/id :worker :message "working"
                 :status/type :failed :agent/error :timeout}
          detail (history/detail-from-events (random-uuid) [event])
          entry {:status status :message "working"}]
      (is (= entry (get-in detail [:agents :worker])))
      (is (= (assoc entry :agent :worker) (:current-agent detail)))
      (is (= error (:error detail))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} workflow-completion-keeps-link-when-reopened-test
  (let [id (random-uuid)
        bundle (random-uuid)
        model (-> (util/fresh-model)
                  (util/with-workflows [{:workflow-id id :name "opsv"}])
                  nav/enter-workflow-detail)
        done (events/handle-workflow-done model {:workflow-id id :evidence-bundle-id bundle})]
    (is (= bundle (bundle-id (:detail done))))
    (is (= bundle (bundle-id (nav/workflow-detail-context (first (:workflows done))))))))

(deftest ^{:stratum 1} replay-binds-link-to-workflow-test
  (let [id (random-uuid)
        bundle (random-uuid)
        gate (history/gate-event id :verify true (java.util.Date.))
        completed (history/workflow-completed-event id :success 24 bundle)
        detail (history/detail-from-events id [gate completed])]
    (is (= bundle (bundle-id detail)))
    (is (true? (get-in detail [:evidence :validation :results 0 :passed?])))
    (is (nil? (bundle-id (history/detail-from-events (random-uuid) [completed]))))
    (is (nil? (bundle-id (history/detail-from-events id [(dissoc completed :workflow/evidence-bundle-id)]))))))

(comment (clojure.test/run-tests 'ai.miniforge.tui-views.persistence-link-test))
