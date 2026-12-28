;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.evidence-bundle.full-stop-projection-test
  (:require [clojure.edn :as edn]
            [ai.miniforge.evidence-bundle.control-fixtures :as fixtures]
            [ai.miniforge.evidence-bundle.control-projection :as projection]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} request []
  (let [id (random-uuid)]
    (-> (fixtures/action)
        (dissoc :action/result :action/pre-state :action/post-state)
        (assoc :event/id (random-uuid) :event/type :control-action/requested
               :workflow/id id :scope/type :workflow :action/type :full-stop
               :action/target {:target-type :workflow :target-id id
                               :target-context {:workflow/identity-digest (format "%064x" 1)}}))))

(defn- ^{:stratum 0} completion [requested status]
  (assoc (select-keys requested [:workflow/id :scope/type :action/id :action/type :action/target])
         :event/id (random-uuid) :event/type :control-action/executed
         :event/parent-id (:event/id requested) :action/result {:status status}))

(defn- ^{:stratum 0} statuses [requests executions]
  (mapv (comp :status :action/result) (projection/from-events requests executions)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-same-action-never-borrows-a-different-stop
  (let [action (request)
        observed (completion action :success)]
    (doseq [other [(dissoc observed :event/parent-id)
                   (assoc observed :action/type :cancel)
                   (assoc observed :scope/type :repo)
                   (assoc observed :workflow/id (random-uuid))
                   (assoc-in observed [:action/target :target-context :workflow/identity-digest] (format "%064x" 2))]]
      (is (= [:pending] (statuses [action] [other]))))
    (is (= [:pending] (statuses [(assoc action :action/type :pause)] [observed])))))

(deftest ^{:stratum 1} test-retry-preserves-the-earlier-failure-and-its-observations
  (let [first-stop (request)
        retry (assoc first-stop :event/id (random-uuid))
        failure (assoc (completion first-stop :failure)
                       :action/approval {:status :rejected :approvers []}
                       :action/post-state {:unresolved [:termination]})
        success (completion retry :success)
        evidence (projection/from-events [first-stop retry] [failure success])]
    (is (= [:failure :success]
           (statuses [first-stop] [failure (completion first-stop :success)])))
    (is (= [:failure :success] (statuses [first-stop retry] [success failure])))
    (is (= (:action/approval first-stop) (:action/approval (first evidence))))
    (is (= (:action/post-state failure) (:action/post-state (first evidence))))
    (is (not (contains? (second evidence) :action/post-state)))
    (is (every? fixtures/valid-action? evidence))))

(deftest ^{:stratum 1} test-persisted-links-distinguish-retries-and-multiple-observations
  (let [a (request)
        b (assoc a :event/id (random-uuid))
        c (assoc a :event/id (random-uuid))
        first-result (completion a :failure)
        second-result (completion a :failure)
        retry-result (completion b :success)
        observations [first-result second-result retry-result]
        records (projection/from-events [a b c] observations)
        saved (edn/read-string (pr-str records))]
    (is (= (mapv :event/id [a a b c]) (mapv :action/request-event-id saved)))
    (is (= (mapv :event/id observations) (mapv :action/execution-event-id (butlast saved))))
    (is (not (contains? (last saved) :action/execution-event-id)))
    (is (not= saved (projection/from-events [a b c]
                                            (assoc-in observations [1 :event/parent-id] (:event/id b)))))))

(comment (clojure.test/run-tests 'ai.miniforge.evidence-bundle.full-stop-projection-test))
