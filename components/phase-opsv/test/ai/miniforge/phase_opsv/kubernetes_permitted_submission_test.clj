;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.kubernetes-permitted-submission-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.effect-transaction.interface :as effect]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-authorization :as authority]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-http :as http]
            [ai.miniforge.phase-opsv.boundary.kubernetes-provider-handoff :as handoff]
            [ai.miniforge.phase-opsv.kubernetes-effect-handoff-test-support :as fixture]
            [ai.miniforge.phase-opsv.kubernetes-replica-outcome :as outcome]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} expected {:execution/status :active})

(defn- ^{:stratum 0} permit! [trace current submit!]
  (swap! trace conj :entered)
  (try (submit! current) (finally (swap! trace conj :released))))

(defn- ^{:stratum 0} traced [trace step operation & args]
  (swap! trace conj step)
  (apply operation args))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} run-request! [trace current]
  (let [runtime {:current-context (partial permit! trace current)}
        admit! (partial authority/call! identity runtime {} {:context expected} fixture/record)
        diagnostics (effect/provider-dispatch-diagnostics "Unconfirmed" "Invalid")]
    (with-redefs [authority/prepare! (constantly (fn [submit!] (submit! (constantly true))))
                  http/prepare (partial traced trace :prepared http/prepare)
                  http/start! (partial traced trace :submitted http/start!)
                  http/observe! (partial traced trace :observed (constantly :response))]
      (handoff/dispatch! admit! fixture/settings fixture/record #{} vector outcome/refused diagnostics))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-submit-inside-permit-and-observe-after-release
  (fixture/with-request
    (fn [{:keys [started]}]
      (let [trace (atom [])]
        (is (= [fixture/record :response] (run-request! trace expected)))
        (is (= 1 (count @started)))
        (is (= [:prepared :entered :submitted :released :observed] @trace))))))

(deftest ^{:stratum 2} test-published-policy-change-refuses-without-submission
  (fixture/with-request
    (fn [{:keys [started]}]
      (let [trace (atom [])]
        (is (anomaly/anomaly? (run-request! trace {:execution/status :stopped})))
        (is (empty? @started))
        (is (= [:prepared :entered :released] @trace))))))

(comment (clojure.test/run-tests 'ai.miniforge.phase-opsv.kubernetes-permitted-submission-test))
