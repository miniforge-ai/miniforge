;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.kubernetes-guarded-handoff-integration-test
  (:require [ai.miniforge.effect-transaction.interface :as effect]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.execution-grant.run-authority-fixtures :as authority]
            [ai.miniforge.execution-grant.run-authority-native-fixtures :as native]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-http :as http]
            [ai.miniforge.phase-opsv.boundary.kubernetes-launch :as launch]
            [ai.miniforge.phase-opsv.interface :as phase]
            [ai.miniforge.phase-opsv.kubernetes-launch-fault-fixtures :as launch-fault]
            [ai.miniforge.phase-opsv.run-attempt :as attempt]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} register! [root id]
  (let [digest authority/identity-digest
        registered (grant/register-identified-run-authority! root id digest authority/now)
        record (grant/advance-run-attempt! root id digest :authority/unowned)
        owner (assoc (:authority/attempt record) :workflow/id id :workflow/identity-digest digest)]
    (is (= :active (:authority/state registered)))
    (:control (phase/register-attempt-control! (phase/create-run-supervisor) root owner
                                               (str (native/directory root)) (constantly true)))))

(defn- ^{:stratum 0} submit! [starts pending _prepared]
  (swap! starts conj (Thread/currentThread))
  pending)

(defn- ^{:stratum 0} observe! [root id caller pending handle]
  (is (identical? caller (Thread/currentThread)))
  (is (identical? pending handle))
  (let [request (assoc (authority/stop-request id) :workflow/identity-digest authority/identity-digest)
        stopped (grant/full-stop-identified-run-authority! root request)]
    (is (= :full-stop (:authority/state stopped)))
    ::observed))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} check! [root]
  (let [id (random-uuid)
        caller (Thread/currentThread)
        pending (Object.)
        starts (atom [])
        handle (register! root id)
        permit! (fn [submit!] (attempt/forward! handle (constantly submit!)))
        start! (partial launch/start! permit! #(http/start! ::prepared))
        observe-handle! (partial observe! root id caller pending)]
    (is (some? handle))
    (launch-fault/check-authorization-transfer! handle caller)
    (launch-fault/check-error-transfer! permit! caller)
    (with-redefs [http/start! (partial submit! starts pending)]
      (is (= ::observed (effect/call-with-provider-handoff! #(%) start! (partial launch/observe! observe-handle!))))
      (is (nil? (start!)))
      (is (= 1 (count @starts)))
      (is (not (identical? caller (first @starts)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2 :integration true} test-stop-commits-before-observation-finishes-and-refuses-the-next-ticket
  (native/call-with-root check!))

(comment (clojure.test/run-tests 'ai.miniforge.phase-opsv.kubernetes-guarded-handoff-integration-test))
