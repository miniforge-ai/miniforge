;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.initial-attempt-integration-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.control-plane.full-stop-fixtures :as fixture]
            [ai.miniforge.control-plane.interface.initial-attempt :as initial]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.execution-grant.run-authority-fixtures :as authority]
            [ai.miniforge.execution-grant.run-authority-native-fixtures :as native]
            [ai.miniforge.runtime-signing.interface :as signing]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} scenario [root]
  (let [controller {:issuer "test" :custody (signing/memory-custody)}
        {:keys [subject envelope] :as run} (fixture/signed-run controller :k8s)
        consumed (atom nil)]
    {:pin (assoc (select-keys subject [:tenant/id :authority/root-id]) :root root)
     :run run :consumed consumed
     :host {:read-run! (constantly run) :identity-verifier controller
            :clock (constantly fixture/now)
            :authorize-start? (fn [expected claims]
                                (and (= expected subject) (= claims (:identity/claims envelope))))
            :consume-start! #(compare-and-set! consumed nil %)}}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} check-first-owner [root]
  (let [{:keys [pin host run consumed]} (scenario root)
        {:workflow/keys [id identity-digest] :as subject} (:subject run)
        start (initial/starter host pin)
        owner (start id)
        current (grant/read-identified-run-authority root id identity-digest)
        stop (assoc (authority/stop-request id) :workflow/identity-digest identity-digest)]
    (is (= subject @consumed))
    (is (= 1 (:authority/fence-generation owner)))
    (is (uuid? (:workflow/attempt-id owner)))
    (is (= owner (merge (select-keys subject [:workflow/id :workflow/identity-digest])
                        (:authority/attempt current))))
    (is (anomaly/anomaly? (start id)))
    (is (anomaly/anomaly? ((initial/starter (assoc host :consume-start! (constantly true)) pin) id)))
    (is (= current (grant/read-identified-run-authority root id identity-digest)))
    (is (= :full-stop (:authority/state (grant/full-stop-identified-run-authority! root stop))))
    (is (anomaly/anomaly? ((initial/starter (assoc host :consume-start! (constantly true)) pin) id)))
    (is (= :full-stop (:authority/state (grant/read-identified-run-authority root id identity-digest))))))

(deftest ^{:stratum 1} refuse-before-registration
  (let [{:keys [pin host run consumed]} (scenario :unavailable)
        id (get-in run [:subject :workflow/id])
        writes (atom 0)
        changed (assoc-in run [:envelope :identity/claims :execution/mode] :local)]
    (with-redefs [grant/register-identified-run-authority! (fn [& _] (swap! writes inc))]
      (doseq [[ports target request]
              [[host pin (random-uuid)]
               [host (assoc pin :tenant/id (random-uuid)) id]
               [host (assoc pin :authority/root-id "foreign") id]
               [(assoc host :read-run! (constantly changed) :authorize-start? (constantly true)) pin id]
               [(assoc host :authorize-start? (constantly {:error :unavailable})) pin id]
               [(assoc host :consume-start! (constantly false)) pin id]
               [(dissoc host :consume-start!) pin id]]]
        (is (anomaly/anomaly? ((initial/starter ports target) request))))
      (let [offline (assoc host :read-run! (fn [_] (throw (ex-info "Unavailable" {}))))]
        (is (= :unavailable (:anomaly/type ((initial/starter offline pin) id)))))
      (is (nil? @consumed))
      (is (zero? @writes)))))

(defn- ^{:stratum 1} check-acknowledgment! [change root]
  (let [{:keys [host pin run]} (scenario root)
        {:workflow/keys [id identity-digest]} (:subject run)
        start (initial/starter host pin)
        current grant/read-identified-run-authority
        observed (atom nil)]
    (with-redefs [grant/read-identified-run-authority
                  (fn [store key digest]
                    (let [prior (:authority/attempt (current store key digest))]
                      (reset! observed prior)
                      (case change
                        :transfer (grant/advance-run-attempt! store key digest prior)
                        :stop (grant/full-stop-identified-run-authority!
                               store (assoc (authority/stop-request key) :workflow/identity-digest digest))
                        :missing nil
                        :offline (throw (ex-info "Unavailable" {})))))]
      (is (= :unavailable (:anomaly/type (start id)))))
    (is (= 1 (:authority/fence-generation @observed)))
    (let [after (current root id identity-digest)]
      (case change
        :transfer (is (= 2 (get-in after [:authority/attempt :authority/fence-generation])))
        :stop (is (= :full-stop (:authority/state after)))
        (is (= @observed (:authority/attempt after)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2 :integration true} never-acknowledge-unconfirmed-ownership
  (doseq [change [:transfer :stop :missing :offline]]
    (native/call-with-root (partial check-acknowledgment! change))))

(deftest ^{:stratum 2 :integration true} only-the-first-attempt-can-be-admitted
  (native/call-with-root check-first-owner))

(comment (scenario nil))
