;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.agent.meta.dependency-feed-test
  "Reducer fences and the one-shot semantics of the subscriber."
  (:require [ai.miniforge.agent.meta.sli-feed :as feed]
            [ai.miniforge.failure-classifier.interface :as failure]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} failed []
  (merge {:event/type :workflow/failed :event/timestamp (java.util.Date.)
          :event/id (random-uuid) :workflow/id (random-uuid)}
         (failure/event-options {:error/message "Claude 429"})))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} duplicate-delivery-and-feedback
  (let [event (failed)
        [state entries] (feed/process-event (feed/initial-state) event)]
    (is (= [:workflow-metrics :failure-events :dependency/incidents] (mapv :entry-type entries)))
    (is (= (:event/timestamp event) (get-in entries [2 :entry :timestamp])))
    (is (= [state nil] (feed/process-event state event)))
    (doseq [kind [:dependency/recovered :dependency/health-updated :workflow/cancelled]]
      (is (= [state nil] (feed/process-event state (assoc event :event/type kind)))))))

(deftest ^{:stratum 1} malformed-attribution-leaves-the-slis-alone
  (let [event (failed)]
    (doseq [facts [nil {} (dissoc (:failure/attribution event) :dependency/class)
                   (assoc (:failure/attribution event) :failure/source :miniforge)
                   (assoc (:failure/attribution event) :failure/vendor :invented)]]
      (let [[_ entries] (feed/process-event (feed/initial-state)
                                            (assoc event :failure/attribution facts))]
        (is (= [:workflow-metrics :failure-events] (mapv :entry-type entries)))))))

(comment ::dependency-feed-test)
