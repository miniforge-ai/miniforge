;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.effect-transaction.workflow-commit-integration-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.control-plane.interface.workflow-start :as start]
            [ai.miniforge.control-plane.workflow-identity-fixtures :as fixture]
            [ai.miniforge.effect-transaction.fixtures :as fx]
            [ai.miniforge.effect-transaction.interface :as effect]
            [ai.miniforge.event-journal-test-support :as journal]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.execution-grant.run-authority-native-fixtures :as native]
            [ai.miniforge.runtime-signing.interface :as signing]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} attempt! [root directory]
  (let [{:keys [host request actor submitted stopped?]} (fixture/scenario root directory)]
    (is (= ::fixture/launched ((start/launcher host) request actor)))
    (let [[_ owner claims] (first @submitted)]
      (assoc (select-keys host [:pin])
             :controller (assoc (:controller host) :runtime-custody (signing/runtime-custody))
             :owner owner :clock (constantly fx/now) :stopped? stopped?
             :authorize? (fn [verified _ _] (= claims verified))))))

(defn- ^{:stratum 0} proposal [owner]
  (assoc owner :effect/action :merge :effect/target "example/pr/42" :effect/payload "revision-A"))

(defn- ^{:stratum 0} bound-case! [host dir scope requested]
  (let [issued (fx/merge-grant {:scope scope})
        t (fx/propose-merge! dir issued requested)
        calls (atom [])
        checks (atom [])
        policy (fn [claims current record]
                 (swap! checks conj (:grant/id current))
                 ((:authorize? host) claims current record))]
    (is (= issued (grant/register! dir issued)))
    (is (= :proposed (:effect/state t)))
    {:record t :calls calls :checks checks :issued issued
     :host (assoc host :grant-directory dir :authorize? policy :issued-id (:grant/id issued)
                  :submit! (fn [transaction] (swap! calls conj transaction) (fx/succeed!)))}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} verify-claim! [base dir]
  (let [operation (proposal (:owner base))
        {:keys [record calls checks issued host]} (bound-case! base dir operation operation)]
    (doseq [bad [(assoc host :issued-id (random-uuid))
                 (assoc-in host [:pin :tenant/id] (random-uuid))
                 (update host :controller dissoc :runtime-custody)
                 (assoc-in host [:controller :runtime-custody] (signing/memory-custody))
                 (assoc-in host [:controller :qualified-target?] (constantly false))
                 (assoc-in host [:owner :workflow/attempt-id] (random-uuid))
                 (assoc host :authorize? (constantly false))]]
      (is (anomaly/any-anomaly? (effect/commit-workflow! bad dir record)))
      (is (= record (effect/read-record dir (:effect/id record)))))
    (is (empty? @calls))
    (reset! checks [])
    (let [result (effect/commit-workflow! host dir record)]
      (is (= :succeeded (:effect/state result)))
      (is (= result (effect/read-record dir (:effect/id record))))
      (is (= (repeat 2 (:grant/id issued)) @checks))
      (is (= [:committing] (mapv :effect/state @calls)))
      (is (= operation (:effect/proposal (first @calls))))
      (is (anomaly/any-anomaly? (effect/commit-workflow! host dir record)))
      (is (= 1 (count @calls))))))

(defn- ^{:stratum 1} refuse-other-grants! [base dir]
  (let [operation (proposal (:owner base))]
    (doseq [scope [(dissoc operation :effect/payload)
                   (assoc operation :effect/action :approve)
                   (assoc operation :effect/target "other")
                   (assoc operation :effect/payload "revision-B")
                   (assoc operation :workflow/id (random-uuid))
                   (assoc operation :workflow/attempt-id (random-uuid))
                   (update operation :authority/fence-generation inc)]]
      (let [{:keys [record host calls]} (bound-case! base dir scope operation)]
        (is (anomaly/any-anomaly? (effect/commit-workflow! host dir record)))
        (is (empty? @calls))
        (is (= record (effect/read-record dir (:effect/id record))))))))

(defn- ^{:stratum 1} withdraw-before-dispatch! [base dir]
  (let [operation (proposal (:owner base))
        {:keys [record host calls checks]} (bound-case! base dir operation operation)
        policy (fn [claims current t] (and ((:authorize? host) claims current t) (= :proposed (:effect/state t))))
        result (effect/commit-workflow! (assoc host :authorize? policy) dir record)]
    (is (= 2 (count @checks)))
    (is (empty? @calls))
    (is (= :failed (:effect/state result)))
    (is (= result (effect/read-record dir (:effect/id record))))))

(defn- ^{:stratum 1} revoked-grant! [base dir]
  (let [operation (proposal (:owner base))
        {:keys [record host issued calls]} (bound-case! base dir operation operation)
        revoked (grant/revoke-stored! dir (:grant/id issued) :revocation/operator fx/now)]
    (is (some? (:grant/revoked-at revoked)))
    (is (anomaly/any-anomaly? (effect/commit-workflow! host dir record)))
    (is (empty? @calls))
    (is (= record (effect/read-record dir (:effect/id record))))))

(defn- ^{:stratum 1} uncertain-submission! [base dir]
  (let [operation (proposal (:owner base))
        {:keys [record host calls]} (bound-case! base dir operation operation)
        send! (fn [t] (swap! calls conj t) (throw (ex-info "Lost reply" {})))
        target (assoc host :submit! send!)
        result (effect/commit-workflow! target dir record)]
    (is (= :unknown-outcome (:effect/state result)))
    (is (= result (effect/read-record dir (:effect/id record))))
    (is (anomaly/any-anomaly? (effect/commit-workflow! target dir record)))
    (is (= 1 (count @calls)))))

(defn- ^{:stratum 1} interrupt-during-submission! [base dir]
  (let [operation (proposal (:owner base))
        {:keys [record host calls]} (bound-case! base dir operation operation)
        entered (promise)
        release (promise)
        thread (promise)
        send! (fn [t] (deliver entered true) (when (deref release 10000 false) ((:submit! host) t)))
        target (assoc host :submit! send!)
        caller (future
                 (deliver thread (Thread/currentThread))
                 [(effect/commit-workflow! target dir record) (Thread/interrupted)])]
    (try
      (when (is (true? (deref entered 20000 false)))
        (.interrupt ^Thread @thread)
        (is (= ::waiting (deref caller 200 ::waiting))))
      (finally (deliver release true)))
    (let [[answer interrupted?] (deref caller 10000 [nil false])]
      (is (= :uncertain (get-in answer [:anomaly/data :launch/outcome])))
      (is (true? interrupted?))
      (is (= 1 (count @calls)))
      (is (= :succeeded (:effect/state (effect/read-record dir (:effect/id record))))))))

(defn- ^{:stratum 1} fence-before-claim! [base dir]
  (let [{:workflow/keys [id identity-digest] :as owner} (:owner base)
        prior (select-keys owner [:workflow/attempt-id :authority/fence-generation])
        operation (proposal owner)
        {:keys [host record calls checks]} (bound-case! base dir operation operation)
        next-owner (grant/advance-run-attempt! (get-in base [:pin :root]) id identity-digest prior)]
    (is (= :active (:authority/state next-owner)))
    (is (anomaly/any-anomaly? (effect/commit-workflow! host dir record)))
    (is (empty? @checks))
    (is (empty? @calls))
    (is (= record (effect/read-record dir (:effect/id record))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2 :integration true} only-the-current-attempt-can-submit-its-durable-operation
  (with-redefs [signing/runtime-custody (constantly (signing/memory-custody))]
    (native/call-with-root
     (fn [root]
       (journal/with-directory
         (fn [directory]
           (let [host (attempt! root directory)
                 dir (.getCanonicalPath (java.io.File. ^String (fx/tmp-dir)))]
             (verify-claim! host dir)
             (refuse-other-grants! host dir)
             (withdraw-before-dispatch! host dir)
             (revoked-grant! host dir)
             (uncertain-submission! host dir)
             (interrupt-during-submission! host dir)
             (fence-before-claim! host dir))))))))

(comment ::local-controller-only)
