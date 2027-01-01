;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.kubernetes-load-recovery-provider-fixtures
  (:require [ai.miniforge.effect-transaction.interface :as effect]
            [ai.miniforge.effect-transaction.provider-dispatch-fixtures :as dispatch]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.execution-grant.opsv-scope-fixtures :as clock]
            [ai.miniforge.phase-opsv.boundary.bounded-io :as io]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-http :as effect-http]
            [ai.miniforge.phase-opsv.boundary.http-transport :as http]
            [ai.miniforge.phase-opsv.kubernetes-load-recovery-authority-fixtures :as authority]
            [ai.miniforge.phase-opsv.kubernetes-effect-record-fixtures :as records]
            [ai.miniforge.phase-opsv.kubernetes-load-stop-fixtures :as creation]
            [ai.miniforge.phase-opsv.messages :as msg]
            [ai.miniforge.phase-opsv.prometheus-test-support :as wire]
            [cheshire.core :as json]
            [clojure.test :refer [is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} pending-timeout-ms
  "Expire only the pending mutation wait after ownership reconstruction has finished." 1)

(defn- ^{:stratum 0} respond! [calls pod pending options]
  (swap! calls conj options)
  (if (= :get (:method options))
    (wire/completed (wire/response (json/generate-string pod)))
    pending))

(def ^{:stratum 0} rebind! records/rebind!)

(defn- ^{:stratum 0} proposed! [prepare fixture]
  (let [[proposal reads] (prepare fixture (:pod fixture))
        issued (authority/issue! fixture proposal)]
    (is (= 1 (count reads)))
    (when issued (records/propose! fixture proposal issued))))

(defn- ^{:stratum 0} reject-request! [attempts & _]
  (swap! attempts inc)
  (throw (java.io.IOException.)))

(defn- ^{:stratum 0} return-after-launch! [returned? launch!]
  (let [result (launch!)]
    (reset! returned? true)
    result))

(defn- ^{:stratum 0} observe-after-return! [returned? observed? observe! & args]
  (is @returned?)
  (reset! observed? true)
  (apply observe! args))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} observe-with-short-deadline! [observe! & args]
  (with-redefs [io/remaining-ms (constantly pending-timeout-ms)]
    (apply observe! args)))

(defn ^{:stratum 1} execute-handoff! [execute! fixture pending]
  (let [returned? (atom false)
        observed? (atom false)]
    (with-redefs [effect-http/observe! (partial observe-after-return! returned? observed? effect-http/observe!)]
      (let [execution (execute! fixture pending (partial return-after-launch! returned?))]
        (is @observed?)
        execution))))

(defn ^{:stratum 1} timeout-dispatch! [operation]
  (with-redefs [io/remaining-ms (constantly pending-timeout-ms)] (dispatch/dispatch! operation)))

(defn ^{:stratum 1} check-refusal! [execute mutations reason {:keys [runtime] :as fixture}]
  (let [attempts (atom 0)]
    (with-redefs [effect-http/prepare (partial reject-request! attempts)]
      (let [[record calls] (execute fixture)]
        (is (= 1 @attempts))
        (is (empty? (mutations calls)))
        (is (= :failed (:effect/state record)))
        (is (= (msg/ts reason) (:effect/failure record)))
        (is (= record (effect/read-record (:effects-directory runtime) (:effect/id record))))))))

(defn ^{:stratum 1} execute-response [provider {:keys [runtime pod] :as fixture} pending dispatch]
  (let [directory (:effects-directory runtime)
        calls (atom [])
        operation #(provider (:recovery/runtime fixture) % dispatch)]
    (with-redefs [http/start! (partial respond! calls pod pending) http/response-fields identity]
      [(effect/commit-current! directory (:effect/id (:recovery/record fixture)) (:recovery/issued-id fixture)
                               (partial grant/current (:recovery/grants-directory fixture))
                               (constantly clock/now) operation)
       @calls])))

(defn ^{:stratum 1} with-proposed
  ([prepare f] (with-proposed prepare identity f))
  ([prepare transform f]
   (creation/with-created #(some->> % transform authority/with-stores (proposed! prepare) f))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} execute-timed-observation! [execute! fixture pending]
  (with-redefs [effect-http/observe! (partial observe-with-short-deadline! effect-http/observe!)]
    (execute! fixture pending dispatch/dispatch!)))

(comment
  (fn [fixture] (rebind! fixture (:recovery/proposal fixture))))
