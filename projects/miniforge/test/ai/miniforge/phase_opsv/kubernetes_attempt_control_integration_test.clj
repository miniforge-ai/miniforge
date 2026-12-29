;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.kubernetes-attempt-control-integration-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.effect-transaction.interface :as effect]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.execution-grant.run-authority-fixtures :as authority]
            [ai.miniforge.file-durability.interface :as durability]
            [ai.miniforge.phase-opsv.boundary.kubernetes-grant-issuer :as issuer]
            [ai.miniforge.phase-opsv.interface :as phase]
            [ai.miniforge.phase-opsv.kubernetes-baseline-restoration-execution-fixtures :as recovery]
            [ai.miniforge.phase-opsv.kubernetes-forward-execution-fixtures :as forward]
            [ai.miniforge.phase-opsv.kubernetes-replica-trial-execution-fixtures :as trial]
            [ai.miniforge.phase-opsv.run-attempt :as attempt]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} unexpected! [& _] (throw (AssertionError.)))

(defn- ^{:stratum 0} change-on-entry! [fixture entered read! & args]
  (reset! entered true)
  (forward/deny-policy! fixture)
  (apply read! args))

(defn- ^{:stratum 0} assert-no-issue! [execute mutations fixture]
  (let [requests (atom 0)]
    (with-redefs [grant/issue-for-effect (fn [& _] (swap! requests inc) (authority/io-failure))]
      (let [[result calls] (execute fixture)]
        (is (anomaly/anomaly? result))
        (is (zero? @requests))
        (is (empty? (mutations calls)))))))

(deftest ^{:stratum 0} test-retirement-between-delivery-and-proposal
  (recovery/with-input
    (fn [{:keys [host/runtime ctx] :as fixture}]
      (let [control (:control runtime)
            retire! #(phase/retire-run-control! control ((:clock runtime)))
            propose! effect/propose!
            delivered (atom nil)
            pause! (fn [directory options now]
                     (reset! delivered (:grant-id options))
                     (is (= :locally-fenced (phase/fence-attempt-control!
                                             control (:execution/id ctx) authority/identity-digest)))
                     (let [early (retire!)]
                       (is (= 1 (:outstanding-recovery-grants early)))
                       (is (false? (:cleanup-confirmed? early)))
                       (is (false? (:retired? early))))
                     (propose! directory options now))]
        (with-redefs [effect/propose! pause!]
          (let [[result calls] (recovery/execute fixture)]
            (is (anomaly/anomaly? result))
            (is (empty? (recovery/mutations calls)))))
        (is (uuid? @delivered))
        (is (some? (:grant/revoked-at (recovery/current-grant fixture @delivered))))
        (is (true? (:retired? (retire!))))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} lost-reply! [late? fail-cleanup? {:keys [host/runtime] :as fixture}]
  (let [claimed (atom unexpected!)
        issued (atom nil)
        register! grant/register!
        capture! (fn [directory g] (reset! issued (:grant/id g)) (register! directory g))
        lose! (fn [_ _ _ prepare!]
                (reset! claimed (prepare!))
                (when-not late? (@claimed))
                (authority/io-failure))
        retire! #(phase/retire-run-control! (:control runtime) ((:clock runtime)))]
    (with-redefs [grant/with-run-attempt! lose!
                  grant/register! capture!
                  grant/revoke-stored! (if fail-cleanup? (constantly (authority/io-failure)) grant/revoke-stored!)]
      (let [[result calls] (recovery/execute fixture)]
        (is (anomaly/anomaly? result))
        (is (empty? (recovery/mutations calls)))
        (when late?
          (is (nil? @issued))
          (@claimed))
        (is (uuid? @issued))
        (if fail-cleanup?
          (is (false? (:retired? (retire!))))
          (is (some? (:grant/revoked-at (recovery/current-grant fixture @issued)))))))
    (is (:retired? (retire!)))
    (is (some? (:grant/revoked-at (recovery/current-grant fixture @issued))))))

(deftest ^{:stratum 1} test-a-code-owned-operation-cannot-use-the-opposite-path
  (with-redefs [attempt/forward! unexpected! attempt/recovery! unexpected!]
    (doseq [[issue! operation] [[issuer/recovery! :trial-apply] [issuer/forward! :restore-baseline]]]
      (let [prepared {:proposal {:opsv/experiment {:opsv/operation operation}}}]
        (is (= :unauthorized (:anomaly/type (issue! {} prepared authority/now))))))))

(defn- ^{:stratum 1} delayed! [fixture]
  (let [entered (atom false)]
    (with-redefs [durability/with-current-record! (partial change-on-entry! fixture entered durability/with-current-record!)]
      (assert-no-issue! trial/execute trial/mutations fixture))
    (is (true? @entered))))

(defn- ^{:stratum 1} unbound! [{:keys [host/runtime ctx] :as fixture}]
  (let [local (phase/register-run-control! (phase/create-run-supervisor) (:execution/id ctx)
                                           (:authority-directory runtime) (constantly true))]
    (is (some? (:control local)))
    (assert-no-issue! trial/execute trial/mutations (update fixture :host/runtime merge local))))

(defn- ^{:stratum 1} stale! [execute mutations {:keys [host/record] :as fixture}]
  (swap! record update-in [:authority/attempt :authority/fence-generation] inc)
  (assert-no-issue! execute mutations fixture))

(defn- ^{:stratum 1} stopped! [fixture]
  (forward/stop-record! fixture)
  (assert-no-issue! recovery/execute recovery/mutations fixture))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-lost-recovery-reply-revokes-even-after-return-and-retains-failed-cleanup
  (doseq [late? [true false] fail-cleanup? [true false]]
    (recovery/with-input (partial lost-reply! late? fail-cleanup?))))

(deftest ^{:stratum 2} test-authority-change-while-queued-denies-issuance
  (trial/with-executable delayed!))

(deftest ^{:stratum 2} test-local-registration-does-not-issue-a-native-grant
  (trial/with-executable unbound!))

(deftest ^{:stratum 2} test-stale-attempt-does-not-issue-forward-or-recovery-grants
  (trial/with-executable (partial stale! trial/execute trial/mutations))
  (recovery/with-input (partial stale! recovery/execute recovery/mutations)))

(deftest ^{:stratum 2} test-independent-recovery-cannot-issue-after-durable-stop
  (recovery/with-input stopped!))

(comment (clojure.test/run-tests 'ai.miniforge.phase-opsv.kubernetes-attempt-control-integration-test))
