;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.kubernetes-native-attempt-control-integration-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.effect-transaction.interface :as effect]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.execution-grant.run-authority-fixtures :as authority]
            [ai.miniforge.execution-grant.run-authority-native-fixtures :as native]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-http :as http]
            [ai.miniforge.phase-opsv.interface :as phase]
            [ai.miniforge.phase-opsv.kubernetes-forward-execution-fixtures :as forward]
            [ai.miniforge.phase-opsv.kubernetes-load-recovery-execution-fixtures :as recovery]
            [ai.miniforge.phase-opsv.kubernetes-replica-trial-execution-fixtures :as trial]
            [ai.miniforge.phase-opsv.kubernetes-sender-interrupt-fixtures :as interrupt]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} timeout-ms 15000)

(defn- ^{:stratum 0} registered! [root f {:keys [ctx] :as fixture}]
  (let [id (:execution/id ctx)
        digest authority/identity-digest
        active (grant/register-identified-run-authority! root id digest authority/now)
        retained (grant/advance-run-attempt! root id digest :authority/unowned)
        owner (assoc (:authority/attempt retained) :workflow/id id :workflow/identity-digest digest)]
    (is (= :active (:authority/state active)))
    (is (= 1 (:authority/fence-generation owner)))
    (forward/registered-runtime root owner f fixture)))

(defn- ^{:stratum 0} stop! [control id now]
  (is (= :locally-fenced (phase/fence-attempt-control! control id authority/identity-digest)))
  (let [early (phase/retire-run-control! control now)]
    (is (false? (:retired? early)))
    (is (false? (:cleanup-confirmed? early)))))

(defn- ^{:stratum 0} delayed-publication! [publish! claimed release budget directory issued]
  (deliver claimed (:grant/id issued))
  (if (= :publish (deref release budget ::timeout))
    (publish! directory issued)
    (authority/io-failure)))

(defn- ^{:stratum 0} confirm-refusal! [response]
  (is (vector? response))
  (when (vector? response)
    (let [[result calls] response]
      (is (anomaly/anomaly? result))
      (is (empty? (trial/mutations calls))))))

(defn- ^{:stratum 0} prepare-recovery! [prepare root id stop? prepared settings record]
  (let [request (prepare settings record)]
    (swap! prepared inc)
    ;; No local stop signal: the launch must observe the durable fence.
    (when stop?
      (let [stop (assoc (authority/stop-request id) :workflow/identity-digest authority/identity-digest)]
        (is (= :full-stop (:authority/state (grant/full-stop-identified-run-authority! root stop))))))
    request))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} check-recovery! [root operation stop? {:keys [host/runtime request ctx] :as fixture}]
  (let [id (:execution/id ctx)
        prepared (atom 0)
        ;; Native lock observation consumes the real request budget. Use the
        ;; product default, not the simulated provider's shorter timeout.
        native-input (update-in fixture [:request :ownership/runtime :provider] dissoc :kubernetes/timeout-ms)
        prepare! (partial prepare-recovery! http/prepare root id stop? prepared)
        [_ calls requests] (with-redefs [http/prepare prepare!] (recovery/execute operation native-input))
        record (effect/read-record (:effects-directory runtime) (:effect/id request))
        retained (grant/read-identified-run-authority root id authority/identity-digest)
        expected (if stop? :failed :succeeded)]
    (is (= 1 @prepared (count requests)))
    (is (= (if stop? 0 1) (count (recovery/mutations calls))))
    (is (= expected (:effect/state record)))
    (is (= [:proposed :committing expected] (mapv :opsv/effect-state (forward/dispositions fixture))))
    (is (= (if stop? :full-stop :active) (:authority/state retained)))
    (when stop?
      (is (some? (:grant/revoked-at (grant/current (:authority-directory runtime) (:effect/grant-id record))))))))

(defn- ^{:stratum 1} race! [{:keys [host/runtime ctx] :as fixture}]
  (let [{:keys [control clock authority-directory]} runtime
        claimed (promise)
        release (promise)
        publish! (partial delayed-publication! grant/register! claimed release timeout-ms)]
    (with-redefs [grant/register! publish!]
      (let [worker (future (trial/execute fixture))]
        (try
          (let [id (deref claimed timeout-ms ::timeout)]
            (is (uuid? id))
            (when (uuid? id)
              (stop! control (:execution/id ctx) (clock))
              (deliver release :publish)
              (confirm-refusal! (deref worker timeout-ms ::timeout))
              (is (some? (:grant/revoked-at (grant/current authority-directory id))))
              (is (true? (:retired? (phase/retire-run-control! control (clock)))))))
          (finally
            (deliver release :abort)
            (future-cancel worker)))))))

(defn- ^{:stratum 1} stop-during-issuance! [{:keys [host/runtime ctx] :as fixture}]
  (let [{:keys [control clock]} runtime
        issue! grant/issue-for-effect
        interrupted (atom false)
        retire! #(phase/retire-run-control! control (clock))]
    (with-redefs [grant/issue-for-effect
                  (fn [directory request now]
                    (reset! interrupted true)
                    (is (= :locally-fenced (phase/fence-attempt-control!
                                            control (:execution/id ctx) authority/identity-digest)))
                    (let [early (retire!)]
                      (is (pos? (get-in early [:mutation-status :in-flight])))
                      (is (false? (:retired? early))))
                    (issue! directory request now))]
      (confirm-refusal! (trial/execute fixture)))
    (is @interrupted)
    (is (true? (:retired? (retire!))))))

(deftest ^{:stratum 1 :integration true} test-durable-sender-interrupts-waiting-caller
  (doseq [[with-input execute! provider] interrupt/operations scenario interrupt/scenarios]
    (native/call-with-root
     (fn [root] (with-input (partial registered! root) (partial interrupt/check! execute! provider scenario))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2 :integration true} durable-stop-after-recovery-preparation-blocks-the-write
  (doseq [operation [:stop-load :cleanup-load] stop? [false true]]
    (native/call-with-root
     (fn [root]
       (recovery/with-input operation (partial registered! root) (partial check-recovery! root operation stop?))))))

(deftest ^{:stratum 2 :integration true} test-full-stop-during-issuance-retains-the-root
  (native/call-with-root
   (fn [root]
     (trial/with-executable (partial registered! root) stop-during-issuance!))))

(deftest ^{:stratum 2 :integration true} test-full-stop-after-claim-before-durable-grant-publication
  (native/call-with-root
   (fn [root]
     (trial/with-executable (partial registered! root) race!))))

(comment (clojure.test/run-tests 'ai.miniforge.phase-opsv.kubernetes-native-attempt-control-integration-test))
