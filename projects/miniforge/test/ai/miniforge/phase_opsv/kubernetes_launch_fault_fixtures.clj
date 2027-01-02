;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.kubernetes-launch-fault-fixtures
  "Inject faults on either side of the sender handoff."
  (:require [ai.miniforge.execution-grant.run-authority-fixtures :as authority]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-authorization :as authorization]
            [ai.miniforge.phase-opsv.boundary.kubernetes-forward-dispatch :as dispatch]
            [ai.miniforge.phase-opsv.boundary.kubernetes-launch :as launch]
            [ai.miniforge.phase-opsv.boundary.kubernetes-recovery-dispatch :as recovery]
            [ai.miniforge.phase-opsv.interface :as phase]
            [ai.miniforge.phase-opsv.kubernetes-baseline-restoration-execution-fixtures :as compensation]
            [ai.miniforge.phase-opsv.kubernetes-forward-execution-fixtures :as forward]
            [ai.miniforge.phase-opsv.kubernetes-permit-release-fixtures :as permit]
            [ai.miniforge.phase-opsv.kubernetes-replica-trial-execution-fixtures :as trial]
            [clojure.test :refer [is]]
            [slingshot.slingshot :refer [throw+ try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} interrupt-after-prepare! [prepare settings record]
  (let [request (prepare settings record)]
    (.interrupt (Thread/currentThread))
    request))

(defn- ^{:stratum 0} transfer! [owner]
  (-> owner (update :authority/fence-generation inc) (assoc :workflow/attempt-id (random-uuid))))

(defn ^{:stratum 0} fail-start! [sender failure & _]
  (reset! sender (Thread/currentThread))
  (throw+ failure))

(defn- ^{:stratum 0} fail-worker-exit! [permit! submit!]
  (let [reply (permit! (partial permit/fail-after! submit! (java.io.IOException.)))]
    (is (= :unavailable (:anomaly/type reply)))
    (is (= :uncertain (get-in reply [:anomaly/data :launch/outcome])))
    reply))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} fail-authorization! [stage sender failure & _]
  (let [fail! (partial fail-start! sender failure)]
    (case stage :prepare (fail!) :permit fail!)))

(defn ^{:stratum 1} change! [change {:keys [host/record host/runtime ctx] :as fixture}]
  (case change
    :transfer (swap! record update :authority/attempt transfer!)
    :durable-stop (forward/stop-record! fixture)
    :recovery-permission (compensation/deny-effect! fixture)
    :local-fence (phase/fence-attempt-control! (:control runtime) (:execution/id ctx) authority/identity-digest)
    (trial/change! change fixture)))

(defn- ^{:stratum 1} check-start! [permit! caller]
  (let [fatal (AssertionError.)
        sender (atom nil)
        start! (partial fail-start! sender fatal)
        caught (try+ (launch/start! permit! start!) nil (catch Error error error))]
    (is (some? @sender))
    (is (not (identical? caller @sender)))
    (is (identical? fatal caught))
    (is (empty? (.getSuppressed fatal)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} check-authorization-transfer! [control caller]
  (doseq [admit! [dispatch/launch-if-current! recovery/launch-if-current!]
          stage [:prepare :permit]]
    (let [fatal (AssertionError.)
          sender (atom nil)
          starts (atom 0)
          permit! (partial admit! {:control control} {} {})
          caught (with-redefs [authorization/prepare-launch! (partial fail-authorization! stage sender fatal)]
                   (try+ (launch/start! permit! #(swap! starts inc)) (catch Error error error)))]
      (is (some? @sender))
      (is (not (identical? caller @sender)))
      (is (identical? fatal caught))
      (is (zero? @starts)))))

(defn ^{:stratum 2} check-error-transfer! [permit! caller]
  (check-start! permit! caller)
  (check-start! (partial fail-worker-exit! permit!) caller))

(comment ::guarded-launch-faults)
