;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.workflow-retry-integration-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.control-plane.interface.workflow-retry :as retry]
            [ai.miniforge.control-plane.workflow-continuation-fixtures :as fixture]
            [ai.miniforge.event-journal-test-support :as support]
            [ai.miniforge.execution-grant.run-authority-native-fixtures :as native]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} host-for [{:keys [target actor subject]} protected]
  (assoc target
         :retain-retry! (fn [principal plan]
                          (and (= actor principal) (compare-and-set! protected nil plan)))
         :read-retry! (fn [principal id]
                        (when (and (= actor principal) (= id (:workflow/id subject))) @protected))
         :consume-retry! (fn [principal plan owner selection]
                           (and (= principal actor) (= plan @protected)
                                ((:consume-resume! target) principal owner selection)))
         :prepare-resume! (fn [& args]
                            (let [handoff (apply (:prepare-resume! target) args)]
                              (fn [] (= ::fixture/handed-off (handoff)))))))

(defn- ^{:stratum 0} verify-plan [plan mode prior]
  (is (= mode (:execution/mode plan)))
  (is (= 1 (:event/sequence-number plan)))
  (is (= prior (select-keys plan (keys prior))))
  (is (uuid? (:checkpoint/generation plan)))
  (is (string? (:checkpoint/digest plan)))
  (is (= #{:execution/mode :event/sequence-number :workflow/id :workflow/identity-digest
           :workflow/attempt-id :authority/fence-generation :checkpoint/generation :checkpoint/digest}
         (set (keys plan)))))

(defn- ^{:stratum 0} check-stale! [host id plan actor]
  (let [launch! (retry/launcher host)]
    (is (anomaly/any-anomaly? (launch! (random-uuid) plan actor)))
    (is (anomaly/any-anomaly? (launch! id plan (random-uuid))))
    (is (anomaly/any-anomaly? (launch! id (assoc plan :force true) actor)))
    (let [calls (atom 0)
          revoked (assoc host :read-retry! (fn [& _] (when (= 1 (swap! calls inc)) plan)))]
      (is (anomaly/any-anomaly? ((retry/launcher revoked) id plan actor))))
    (doseq [changed [(dissoc host :consume-retry!)
                     (assoc host :consume-retry! (constantly {:unknown true}))]]
      (is (anomaly/any-anomaly? ((retry/launcher changed) id plan actor))))
    (doseq [bad [(update plan :event/sequence-number inc)
                 (assoc plan :checkpoint/generation (random-uuid))
                 (assoc plan :checkpoint/digest (apply str (repeat 64 "0")))
                 (update plan :authority/fence-generation inc)
                 (assoc plan :workflow/attempt-id (random-uuid))
                 (assoc plan :execution/mode :local)
                 (dissoc plan :execution/mode)]]
      ;; Present the same stale plan at both reads. Consumption must be unreachable.
      (let [called? (atom false)
            consume! (fn [& _] (reset! called? true) false)
            stale (retry/launcher (assoc host :read-retry! (constantly bad) :consume-retry! consume!))]
        (is (anomaly/any-anomaly? (stale id bad actor)))
        (is (false? @called?))))))

(defn- ^{:stratum 0} check-launch! [host plan {:keys [actor consumed launched stream prior]}]
  (let [result ((retry/launcher host) (:workflow/id prior) plan actor)
        [owner receipt] (peek @stream)]
    (is (true? @consumed))
    (is (= 1 (count @launched)))
    (is (= owner (ffirst @launched)))
    (is (= owner (select-keys result (keys prior))))
    (is (not= (:workflow/attempt-id prior) (:workflow/attempt-id result)))
    (is (= (:event/id receipt) (:event/id result)))
    (is (= (select-keys plan [:checkpoint/generation :checkpoint/digest]) (:checkpoint/reference receipt)))
    (is (= (:event/sequence-number plan) (:event/sequence-number receipt) (:event/sequence-number result)))
    (is (anomaly/any-anomaly? ((retry/launcher host) (:workflow/id prior) plan actor)))
    (is (= 1 (count @launched)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} successful-retry! [root dir mode status]
  (let [{:keys [actor subject prior consumed launched] :as sample} (fixture/scenario! root dir mode status)
        protected (atom nil)
        host (host-for sample protected)
        plan ((retry/planner host) subject actor)]
    (is (= @protected plan))
    (verify-plan plan mode prior)
    (when (= :governed mode) (check-stale! host (:workflow/id prior) plan actor))
    (is (false? @consumed))
    (is (empty? @launched))
    (check-launch! host plan sample)))

(defn- ^{:stratum 1} closed! [root dir status]
  (let [{:keys [subject actor consumed launched] :as sample} (fixture/scenario! root dir :governed status)
        protected (atom nil)
        host (host-for sample protected)]
    (is (anomaly/any-anomaly? ((retry/planner host) subject actor)))
    (is (nil? @protected))
    (is (false? @consumed))
    (is (empty? @launched))))

(defn- ^{:stratum 1} retry-without-phase! [root dir]
  (let [{:keys [subject actor stream] :as sample} (fixture/scenario! root dir :governed :paused)
        base (host-for sample (atom nil))
        stored (atom nil)
        restore (fn [& args] (assoc (apply (:restore base) args) :from-phase :workflow/no-phase))
        retain! (fn [o r reference] (reset! stored reference) ((:retain-resume! base) o r reference))
        host (assoc base :restore restore :retain-resume! retain!)
        plan ((retry/planner host) subject actor)
        result ((retry/launcher host) (:workflow/id subject) plan actor)
        [owner receipt] (peek @stream)]
    (is (uuid? (:event/id result)))
    (is (= (:event/id result) (:event/id receipt)))
    (is (= (:workflow/attempt-id result) (:workflow/attempt-id owner)))
    (is (= "1.1.0" (:event/version receipt)))
    (is (not (contains? receipt :checkpoint/reference)))
    (is (= (select-keys plan [:checkpoint/generation :checkpoint/digest]) @stored))))

(defn- ^{:stratum 1} lost-answer! [root dir]
  (let [{:keys [subject actor stream] :as sample} (fixture/scenario! root dir :governed :paused)
        host (host-for sample (atom nil))
        plan ((retry/planner host) subject actor)
        child (assoc host :prepare-resume! (fn [& _] (constantly nil)))]
    (is (anomaly/any-anomaly? ((retry/launcher child) (:workflow/id subject) plan actor)))
    (is (= :workflow/resumed (:event/type (second (peek @stream)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2 :integration true} automatic-child-rechecks-the-plan-and-correlates-the-receipt
  (native/call-with-root
   (fn [root]
     (support/with-directory #(successful-retry! root % :governed :running))
     (support/with-directory #(successful-retry! root % :local :blocked))
     (support/with-directory #(retry-without-phase! root %))
     (support/with-directory #(lost-answer! root %))
     (doseq [status [:queued :failed :completed :cancelled]]
       (support/with-directory #(closed! root % status))))))

(comment ::automatic-restart)
