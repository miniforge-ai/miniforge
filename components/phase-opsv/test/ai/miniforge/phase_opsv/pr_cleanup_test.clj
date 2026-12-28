;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.pr-cleanup-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.file-durability.interface :as durability]
            [ai.miniforge.opsv-actuation.interface :as actuation]
            [ai.miniforge.phase-opsv.interface :as phase]
            [ai.miniforge.phase-opsv.pr-fixtures :as fixture]
            [clojure.test :refer [deftest is]]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} interrupt-after-first-link! [sync grants refused? directory]
  (if (and (= grants (str directory)) (compare-and-set! refused? false true))
    (do (.interrupt (Thread/currentThread))
        (anomaly/anomaly :unavailable "interrupted post-link durability" {}))
    (sync directory)))

(deftest ^{:stratum 0} pre-dispatch-failure-revokes-newly-issued-authority-test
  (doseq [port [#'actuation/propose-pr! #'actuation/commit-pr!]]
    (let [{:keys [ctx runtime calls]} (fixture/setup)
          refused (anomaly/anomaly :unavailable "proposal store failed" {})
          result (with-redefs-fn {port (constantly refused)} #(phase/actuate ctx))
          issued (grant/current (:authority-directory runtime) (get-in result [:anomaly/data :grant/id]))]
      (is (= (:anomaly/message refused) (:anomaly/message result)))
      (is (= :revocation/superseded (:grant/revocation-reason issued)))
      (when (= port #'actuation/commit-pr!)
        (is (= :proposed (get-in result [:anomaly/data :effect/transaction :effect/state]))))
      (is (empty? @calls)))))

(deftest ^{:stratum 0} uncertain-registration-revokes-any-written-authority-test
  (let [{:keys [ctx runtime calls]} (fixture/setup)
        register grant/register!
        result (with-redefs [grant/register! (fn [directory issued]
                                               (register directory issued)
                                               (anomaly/anomaly :unavailable "registration unconfirmed" {}))]
                 (phase/actuate ctx))
        issued (grant/current (:authority-directory runtime) (get-in result [:anomaly/data :grant/id]))]
    (is (= :unavailable (:anomaly/type result)))
    (is (= :revocation/superseded (:grant/revocation-reason issued)))
    (is (empty? @calls))))

(deftest ^{:stratum 0} cleanup-failure-preserves-both-errors-and-authority-identity-test
  (let [{:keys [ctx calls]} (fixture/setup)
        cleanup (anomaly/anomaly :unavailable "revocation unconfirmed" {})
        result (with-redefs [actuation/propose-pr! (constantly (anomaly/anomaly :fault "proposal failed" {}))
                             grant/revoke-stored! (constantly cleanup)]
                 (phase/actuate ctx))]
    (is (= :fault (:anomaly/type result)))
    (is (uuid? (get-in result [:anomaly/data :grant/id])))
    (is (= cleanup (get-in result [:anomaly/data :grant/revocation-failure])))
    (is (empty? @calls))))

(deftest ^{:stratum 0} stop-cleanup-failure-keeps-actual-provider-disposition-test
  (doseq [[method state url] [["GET" :failed nil] ["POST" :succeeded "https://github.com/example/opsv/pull/17"]]]
    (let [{:keys [ctx runtime calls]} (fixture/setup)
          command (fn [options args]
                    (when (= method (nth args 6)) (actuation/stop-mutations! (:fence runtime)))
                    (fixture/command calls options args))
          result (with-redefs [grant/revoke-stored!
                               (constantly (anomaly/anomaly :unavailable "revocation unconfirmed" {}))]
                   (phase/actuate (assoc-in ctx [:execution/opts :opsv/pr-execution :provider :run-command]
                                            command)))
          transaction (or (first (:opsv/effect-transactions result))
                          (get-in result [:anomaly/data :effect/transaction]))]
      (is (= state (:effect/state transaction)))
      (is (= url (get-in transaction [:effect/observed :pr/url])))
      (is (= "revocation unconfirmed" (get-in transaction [:effect/observed :grant/revocation-failure])))
      (is (string? (:effect/failure transaction))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} interrupted-post-link-registration-revokes-written-authority-without-losing-interrupt-test
  (let [{:keys [ctx runtime calls]} (fixture/setup)
        sync durability/sync-ancestry!
        refused? (atom false)
        grants (str (:authority-directory runtime) "/grants")
        [result interrupted?]
        (try+
          (with-redefs [durability/sync-ancestry! (partial interrupt-after-first-link! sync grants refused?)]
            [(phase/actuate ctx) (.isInterrupted (Thread/currentThread))])
          (finally (Thread/interrupted)))
        issued (grant/current (:authority-directory runtime) (get-in result [:anomaly/data :grant/id]))]
    (is @refused?)
    (is interrupted?)
    (is (anomaly/anomaly? result))
    (is (= :revocation/superseded (:grant/revocation-reason issued)))
    (is (nil? (get-in result [:anomaly/data :grant/revocation-failure])))
    (is (empty? @calls))))

(comment
  (fixture/setup))
