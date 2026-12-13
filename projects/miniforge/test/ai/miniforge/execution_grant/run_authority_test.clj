;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.execution-grant.run-authority-test
  "Durable authority scenarios with actual filesystem effects."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.execution-grant.run-authority-fixtures :as fixture]
            [ai.miniforge.execution-grant.run-authority-native-fixtures :as native]
            [ai.miniforge.file-durability.interface :as durability]
            [clojure.test :refer [deftest is]])
  (:import [java.nio.file Files]
           [java.nio.file.attribute PosixFilePermissions]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} private-mode
  "Authority files remain owner-only even when ancestor directories permit reads."
  "rw-------")

;; Full stop can perform two native round trips, including their cleanup.
(def ^{:stratum 0 :private true} parallel-call-wait-ms 15000)

(defn- ^{:stratum 0} verify-grant-lookup [root]
  (let [issued (fixture/issued-grant)
        directory (str (native/directory root))]
    (is (= issued (grant/register! directory issued)))
    (is (= issued (grant/current directory (:grant/id issued))))))

(defn- ^{:stratum 0} verify-early-stop [root]
  (let [id (random-uuid)
        stopped (grant/full-stop-run-authority! root (fixture/stop-request id))]
    (is (= :full-stop (:authority/state stopped)))
    (is (anomaly/anomaly? (grant/register-run-authority! root id fixture/now)))
    (is (= stopped (grant/read-run-authority root id)))))

(defn- ^{:stratum 0} verify-missing-state [root]
  (let [id (random-uuid)]
    (is (anomaly/anomaly? (grant/read-run-authority root id)))
    (is (= :active (:authority/state (grant/register-run-authority! root id fixture/now))))
    (is (.delete (native/state-file root id)))
    (is (anomaly/anomaly? (grant/read-run-authority root id)))
    (is (anomaly/anomaly? (grant/register-run-authority! root id fixture/now)))
    (is (= :full-stop (:authority/state (grant/full-stop-run-authority! root (fixture/stop-request id)))))))

(defn- ^{:stratum 0} verify-corruption [root]
  (let [id (random-uuid)
        foreign (random-uuid)]
    (grant/register-run-authority! root id fixture/now)
    (grant/register-run-authority! root foreign fixture/now)
    (let [file (native/state-file root id)
          original (slurp file)
          wrong-id (slurp (native/state-file root foreign))]
      (doseq [corrupt [wrong-id (str original " {}")]]
        (spit file corrupt)
        (is (anomaly/anomaly? (grant/read-run-authority root id)))
        (is (anomaly/anomaly? (grant/register-run-authority! root id fixture/now)))
        (is (anomaly/anomaly? (grant/full-stop-run-authority! root (fixture/stop-request id))))
        (is (= corrupt (slurp file)))))))

(defn- ^{:stratum 0} verify-uncertain-publication [root]
  (let [id (random-uuid)
        operate! durability/operate-record!]
    (grant/register-run-authority! root id fixture/now)
    (with-redefs [durability/operate-record! (partial native/lose-write-reply operate!)]
      (is (anomaly/anomaly? (grant/full-stop-run-authority! root (fixture/stop-request id)))))
    (is (= :full-stop (:authority/state (grant/read-run-authority root id))))
    (is (anomaly/anomaly? (grant/register-run-authority! root id fixture/now)))))

(defn- ^{:stratum 0} verify-unqualified-profile [root]
  (let [id (random-uuid)
        directory (native/directory root)]
    (is (= :invalid-input (:anomaly/type (grant/register-run-authority! directory id fixture/now))))
    (is (= :qualified-root-released (durability/release-qualified-root! root)))
    (is (anomaly/anomaly? (grant/register-run-authority! root id fixture/now)))
    (is (anomaly/anomaly? (grant/read-run-authority root id)))
    (is (anomaly/anomaly? (grant/full-stop-run-authority! root (fixture/stop-request id))))
    (is (not (.exists (fixture/state-file directory id))))))

(defn- ^{:stratum 0} verify-linked-state [root]
  (let [id (random-uuid)
        foreign (random-uuid)]
    (grant/register-run-authority! root id fixture/now)
    (grant/register-run-authority! root foreign fixture/now)
    (let [file (native/state-file root id)]
      (is (.delete file))
      (Files/createSymbolicLink (.toPath file) (.toPath (native/state-file root foreign))
                                (make-array java.nio.file.attribute.FileAttribute 0)))
    (is (anomaly/anomaly? (grant/read-run-authority root id)))
    (is (anomaly/anomaly? (grant/register-run-authority! root id fixture/now)))
    (is (anomaly/anomaly? (grant/full-stop-run-authority! root (fixture/stop-request id))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} verify-parallel-admission [root]
  (let [id (random-uuid)
        ready (promise)
        registration (future @ready (grant/register-run-authority! root id fixture/now))
        stopped (future @ready (grant/full-stop-run-authority! root (fixture/stop-request id)))]
    (try
      (deliver ready true)
      (doseq [attempt [registration stopped]]
        (is (map? (deref attempt parallel-call-wait-ms nil))))
      (finally
        (doseq [attempt [registration stopped]] (future-cancel attempt))))
    (is (= :full-stop (:authority/state (grant/full-stop-run-authority! root (fixture/stop-request id)))))
    (is (= :full-stop (:authority/state (grant/read-run-authority root id))))))

(defn- ^{:stratum 1} verify-durable-stop [root]
  (let [id (random-uuid)
        request (fixture/stop-request id)
        active (grant/register-run-authority! root id fixture/now)
        stopped (grant/full-stop-run-authority! root request)]
    (is (= :active (:authority/state active)))
    (is (= fixture/now (:authority/created-at active)))
    (is (= (assoc request :authority/state :full-stop) stopped))
    (is (= stopped (grant/read-run-authority root id)))
    (is (= stopped (grant/full-stop-run-authority! root (fixture/stop-request id))))
    (is (= :unauthorized (:anomaly/type (grant/register-run-authority! root id fixture/now))))
    (is (= private-mode (PosixFilePermissions/toString
                        (Files/getPosixFilePermissions (.toPath (native/state-file root id))
                                                      (make-array java.nio.file.LinkOption 0)))))))

(deftest ^{:stratum 1} existing-grant-records-retain-their-own-identity (native/call-with-root verify-grant-lookup))

(deftest ^{:stratum 1} stop-dominates-late-registration (native/call-with-root verify-early-stop))

(deftest ^{:stratum 1} missing-reserved-state-never-means-permission (native/call-with-root verify-missing-state))

(deftest ^{:stratum 1} corrupt-or-mismatched-state-fails-closed (native/call-with-root verify-corruption))

(deftest ^{:stratum 1} failed-post-publication-confirmation-never-reactivates (native/call-with-root verify-uncertain-publication))

(deftest ^{:stratum 1} bare-paths-and-released-roots-cannot-access-authority (native/call-with-root verify-unqualified-profile))

(deftest ^{:stratum 1} linked-state-cannot-be-used-or-overwritten (native/call-with-root verify-linked-state))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} simultaneous-stop-and-admission-cannot-reopen (native/call-with-root verify-parallel-admission))

(deftest ^{:stratum 2} durable-stop-is-idempotent-and-cannot-reopen (native/call-with-root verify-durable-stop))

(comment (clojure.test/run-tests 'ai.miniforge.execution-grant.run-authority-test))
