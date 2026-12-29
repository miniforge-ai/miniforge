;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.event-stream.full-stop-link-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.event-stream.boundary.journal-recovery :as recovery]
            [ai.miniforge.event-stream.commit-model :as model]
            [ai.miniforge.event-stream.commit-test-support :as support]
            [ai.miniforge.event-stream.journal-record :as record]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} pair []
  (let [id (random-uuid)
        scope [:workflow id]
        target {:target-type :workflow :target-id id
                :target-context {:workflow/identity-digest (format "%064x" 1)}}
        common {:workflow/id id :scope/type :workflow :action/id (random-uuid)
                :action/type :full-stop :action/target target}
        request (assoc (merge (support/draft) common)
                       :event/type :control-action/requested :event/sequence-number 0)
        outcome (assoc (merge (support/draft) common)
                       :event/type :control-action/executed :event/parent-id (:event/id request))]
    [scope request outcome]))

(defn- ^{:stratum 0} reopen [scope request outcome]
  (recovery/recover-state [(record/wrap-event scope (assoc outcome :event/sequence-number 1))
                           (record/wrap-event scope request)]))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-only-the-matching-earlier-request-can-parent-an-outcome
  (let [[scope request outcome] (pair)
        empty-journal (model/empty-state)
        state (model/accept empty-journal scope request)
        expected (assoc outcome :event/sequence-number 1)]
    (is (anomaly/anomaly? (model/candidate empty-journal scope outcome)))
    (is (anomaly/anomaly? (model/candidate state [:workflow (random-uuid)] outcome)))
    (doseq [path [[:event/parent-id] [:action/id] [:workflow/id] [:org/id] [:workspace/id] [:repo/id]
                  [:action/target :target-context :workflow/identity-digest]]]
      (let [foreign (assoc-in outcome path (if (= :action/target (first path)) (format "%064x" 2) (random-uuid)))]
        (is (anomaly/anomaly? (model/candidate state scope foreign)))
        (is (anomaly/anomaly? (reopen scope request foreign)))))
    (is (= expected (model/candidate state scope outcome)))
    (is (= expected (model/candidate (reopen scope request outcome) scope outcome)))))

(deftest ^{:stratum 1} test-optional-context-compares-values-on-append-and-reopen
  (let [[scope parent child] (pair)]
    (doseq [k [:org/id :workspace/id :repo/id]
            [request outcome] [[(dissoc parent k) (assoc child k nil)]
                               [(assoc parent k nil) (dissoc child k)]]]
      (let [state (model/accept (model/empty-state) scope request)
            expected (assoc outcome :event/sequence-number 1)]
        (is (= expected (model/candidate state scope outcome)))
        (is (= expected (model/candidate (reopen scope request outcome) scope outcome)))))))

(comment (clojure.test/run-tests 'ai.miniforge.event-stream.full-stop-link-test))
