;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.kubernetes-native-attempt-control-integration-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.execution-grant.run-authority-fixtures :as authority]
            [ai.miniforge.execution-grant.run-authority-native-fixtures :as native]
            [ai.miniforge.phase-opsv.interface :as phase]
            [ai.miniforge.phase-opsv.kubernetes-forward-execution-fixtures :as forward]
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

;------------------------------------------------------------------------------ Layer 1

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
  (doseq [[with-input execute! provider] interrupt/operations stage [:prepared :submitted :direct :wrapped]]
    (native/call-with-root
     (fn [root] (with-input (partial registered! root) (partial interrupt/check! execute! provider stage))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2 :integration true} test-full-stop-during-issuance-retains-the-root
  (native/call-with-root
   (fn [root]
     (trial/with-executable (partial registered! root) stop-during-issuance!))))

(deftest ^{:stratum 2 :integration true} test-full-stop-after-claim-before-durable-grant-publication
  (native/call-with-root
   (fn [root]
     (trial/with-executable (partial registered! root) race!))))

(comment (clojure.test/run-tests 'ai.miniforge.phase-opsv.kubernetes-native-attempt-control-integration-test))
