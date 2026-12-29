;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.workflow-runtime-handoff-integration-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.control-plane.interface.workflow-start :as start]
            [ai.miniforge.control-plane.interface.workflow-task :as task]
            [ai.miniforge.control-plane.workflow-identity-fixtures :as fixture]
            [ai.miniforge.event-journal-test-support :as support]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.execution-grant.run-authority-native-fixtures :as native]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} ports [host owner id]
  (let [slot (atom nil)
        observed (atom :k8s)
        evidence (atom [])
        sent (atom nil)
        acquired (atom [])
        failures (atom [])
        probes (atom [])
        available? (fn [executor] (swap! probes conj executor) true)
        read! (fn [o t] (when (and (= o owner) (= t id)) @slot))
        reserve! (fn [t selection] (and (= t id) (compare-and-set! slot nil {:selection selection})))
        acquire! (fn [t selection] (swap! acquired conj [t selection]) true)
        retain! (fn [selection receipt] (swap! evidence conj [selection receipt]) true)
        failure! (fn [o t error] (swap! failures conj [o t error]) true)
        submit! (fn [t choice receipt] (compare-and-set! sent nil [t choice receipt]))
        target (assoc host :current? #(= % owner) :executor-types [:worktree :docker :kubernetes]
                      :policy? (constantly true) :available? available? :authorize-task? (constantly true)
                      :observe! (fn [_ _] @observed) :record-failure! failure! :reserve! reserve!
                      :read-task! read! :acquire! acquire! :retain! retain! :submit! submit!)]
    {:id id :owner owner :target target :slot slot :observed observed
     :acquired acquired :sent sent :evidence evidence :failures failures :probes probes}))

(defn- ^{:stratum 0} acquired! [{:keys [target id owner slot acquired probes]}]
  (is (true? (task/acquire! target owner id :worktree)))
  (let [choice {:owner owner :executor-type :kubernetes :evidence/runtime-class :k8s}]
    (is (= [[:kubernetes] [[id choice]] {:selection choice}] [@probes @acquired @slot]))
    (swap! slot assoc :receipt {:task-id id :executor-type :kubernetes})))

(defn- ^{:stratum 0} transfer! [root owner]
  (let [prior (select-keys owner [:workflow/attempt-id :authority/fence-generation])
        changed (grant/advance-run-attempt! root (:workflow/id owner) (:workflow/identity-digest owner) prior)]
    (is (= 2 (get-in changed [:authority/attempt :authority/fence-generation])))))

(defn- ^{:stratum 0} unavailable! [{:keys [target owner id acquired sent probes failures]}]
  (doseq [invalid [(assoc target :executor-types [:worktree :docker])
                   (assoc target :available? (constantly false))
                   (assoc target :policy? (constantly false))
                   (assoc-in target [:controller :qualified-target?] (constantly false))]]
    (is (anomaly/any-anomaly? (task/acquire! invalid owner id :worktree))))
  (is (= (repeat 4 [owner id {:execution/error :no-conformant-capsule}]) @failures))
  (is (empty? @probes))
  (let [live? (atom true)
        reserve! (fn [& _] (reset! live? false) true)
        revoked (assoc target :reserve! reserve! :policy? (fn [& _] @live?))]
    (is (anomaly/any-anomaly? (task/acquire! revoked owner id nil))))
  (is (anomaly/any-anomaly? (task/acquire! (dissoc target :retain!) owner id nil)))
  (is (empty? @acquired))
  (is (empty? @sent)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} no-downgrade! [{:keys [id owner target slot sent observed evidence] :as sample}]
  (acquired! sample)
  (doseq [stale [(assoc-in @slot [:receipt :task-id] (random-uuid))
                 (assoc-in @slot [:receipt :executor-type] :worktree)
                 (assoc-in @slot [:selection :owner :workflow/attempt-id] (random-uuid))
                 (assoc-in @slot [:selection :evidence/runtime-class] :worktree)]]
    (let [changed (assoc target :read-task! (constantly stale))]
      (is (anomaly/any-anomaly? (task/submit! changed owner id)))))
  (is (empty? @evidence))
  (doseq [invalid [(assoc target :authorize-task? (constantly false))
                   (assoc target :retain! (constantly nil))
                   (assoc target :observe! (constantly nil))
                   (assoc target :observe! (constantly :worktree))
                   (assoc target :retain! (fn [& _] (reset! observed :docker) true))]]
    (is (anomaly/any-anomaly? (task/submit! invalid owner id))))
  (is (empty? @sent)))

(defn- ^{:stratum 1} permitted! [{:keys [owner target id slot evidence acquired sent] :as sample}]
  (acquired! sample)
  (is (anomaly/any-anomaly? (task/acquire! target owner id nil)))
  (is (= 1 (count @acquired)))
  (is (true? (task/submit! target owner id)))
  (is (= [[(:selection @slot) (:receipt @slot)]] @evidence))
  (is (= [id (:selection @slot) (:receipt @slot)] @sent))
  (is (anomaly/any-anomaly? (task/submit! target owner id))))

(defn- ^{:stratum 1} superseded! [root {:keys [owner target id sent] :as sample}]
  (acquired! sample)
  (transfer! root owner)
  (is (anomaly/any-anomaly? (task/submit! target owner id)))
  (is (empty? @sent)))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2 :integration true} acquisition-and-submission-use-the-same-live-owner
  (native/call-with-root
   (fn [root]
     (support/with-directory
       (fn [dir]
         (let [{:keys [host request actor recorded]} (fixture/scenario root dir)]
           (is (= ::fixture/launched ((start/launcher host) request actor)))
           (let [owner (first @recorded)]
             (unavailable! (ports host owner (random-uuid)))
             (no-downgrade! (ports host owner (random-uuid)))
             (permitted! (ports host owner (random-uuid)))
             (superseded! root (ports host owner (random-uuid))))))))))

(comment ::test-provider-only)
