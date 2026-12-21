;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.execution-grant.run-dispatch-integration-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.execution-grant.run-authority-fixtures :as fixture]
            [ai.miniforge.execution-grant.run-authority-native-fixtures :as native]
            [ai.miniforge.file-durability.interface :as durability]
            [ai.miniforge.file-durability.qualification-fixtures :as qualification]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} owner [{:keys [workflow-run/id workflow/identity-digest authority/attempt]}]
  (assoc attempt :workflow/id id :workflow/identity-digest identity-digest))

(defn- ^{:stratum 0} advance! [root id prior]
  (grant/advance-run-attempt! root id fixture/identity-digest prior))

(defn- ^{:stratum 0} stop! [root id]
  (grant/full-stop-identified-run-authority! root (assoc (fixture/stop-request id)
                                                         :workflow/identity-digest fixture/identity-digest)))

(defn- ^{:stratum 0} unexpected! [] (throw (AssertionError.)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} check-exclusion! [root initial stopped?]
  ;; Each competing operation starts an independent storage worker. Give
  ;; each its own handoff, and inspect its actual reply on the test thread.
  (let [id (:workflow-run/id initial)
        transfer! (partial advance! root id (:authority/attempt initial))
        stop-run! (partial stop! root id)]
    (doseq [compete! [transfer! stop-run!]]
      (let [submit! #(vector ::launched (:anomaly/type (compete!)))]
        (is (= [::launched :conflict]
               (grant/with-run-attempt! root (owner initial) stopped? (constantly submit!))))))))

(defn- ^{:stratum 1} check-local-stop! [root current stopped?]
  (let [prepare! (fn [] (dosync (ref-set stopped? true)) unexpected!)
        result (grant/with-run-attempt! root current stopped? prepare!)]
    (is (= :withdrawn (get-in result [:anomaly/data :launch/outcome])))
    (is (true? @stopped?))
    (is (anomaly/anomaly? (grant/with-run-attempt! root current stopped? unexpected!)))))

(defn- ^{:stratum 1} verify-restart! [root current]
  (let [directory (native/directory root)]
    (is (= :qualified-root-released (durability/release-qualified-root! root)))
    (let [reopened (qualification/qualify! directory)]
      (is (not (anomaly/anomaly? reopened)))
      (is (= :unauthorized (:anomaly/type (grant/with-run-attempt! reopened current (ref false) unexpected!)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2 :integration true} test-transfer-and-full-stop-serialize-against-dispatch
  (native/call-with-root
    (fn [root]
      (let [id (random-uuid)
            stopped? (ref false)
            registration (grant/register-identified-run-authority! root id fixture/identity-digest fixture/now)
            initial (advance! root id :authority/unowned)
            prior (:authority/attempt initial)]
        (is (= :active (:authority/state registration)))
        (check-exclusion! root initial stopped?)
        (let [next-owner (owner (advance! root id prior))]
          (is (= :conflict (:anomaly/type (grant/with-run-attempt! root (owner initial) stopped? unexpected!))))
          (is (= ::launched (grant/with-run-attempt! root next-owner stopped? #(constantly ::launched))))
          (check-local-stop! root next-owner stopped?)
          (is (= :full-stop (:authority/state (stop! root id))))
          (verify-restart! root next-owner))))))

(comment (clojure.test/run-tests 'ai.miniforge.execution-grant.run-dispatch-integration-test))
