;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.execution-grant.run-attempt-integration-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.execution-grant.run-authority-fixtures :as fixture]
            [ai.miniforge.execution-grant.run-authority-native-fixtures :as native]
            [ai.miniforge.file-durability.interface :as durability]
            [ai.miniforge.file-durability.qualification-fixtures :as qualification]
            [babashka.fs :as fs]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} register! [root id]
  (grant/register-identified-run-authority! root id fixture/identity-digest fixture/now))

(defn- ^{:stratum 0} advance! [root id expected]
  (grant/advance-run-attempt! root id fixture/identity-digest expected))

(defn- ^{:stratum 0} current [root id]
  (grant/read-identified-run-authority root id fixture/identity-digest))

(defn- ^{:stratum 0} stop! [root id]
  (let [request (assoc (fixture/stop-request id) :workflow/identity-digest fixture/identity-digest)]
    (grant/full-stop-identified-run-authority! root request)))

(defn- ^{:stratum 0} publish-first! [operate! winner competing! root request budget]
  (when (and (= :compare-bound (:record/operation request))
             (compare-and-set! winner nil :publishing))
    (reset! winner (competing!)))
  (operate! root request budget))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} check-race! [stop-wins? root]
  (let [id (random-uuid)
        _ (is (= :active (:authority/state (register! root id))))
        prior (:authority/attempt (advance! root id :authority/unowned))
        winner (atom nil)
        competing! (if stop-wins? #(stop! root id) #(advance! root id prior))]
    (with-redefs [durability/operate-record!
                  (partial publish-first! durability/operate-record! winner competing!)]
      (is (= :conflict (:anomaly/type (advance! root id prior)))))
    (is (= @winner (current root id)))
    (if stop-wins?
      (do (is (= :full-stop (:authority/state @winner)))
          (is (= prior (:authority/fenced-attempt @winner))))
      (do (is (= :active (:authority/state @winner)))
          (is (= 2 (get-in @winner [:authority/attempt :authority/fence-generation])))))))

(defn- ^{:stratum 1} check-transfer! [root]
  (let [id (random-uuid)
        registered (register! root id)
        initial (advance! root id :authority/unowned)
        prior (:authority/attempt initial)
        successor (advance! root id prior)
        owner (:authority/attempt successor)]
    (is (= registered (dissoc initial :authority/attempt) (dissoc successor :authority/attempt)))
    (is (every? uuid? (map :workflow/attempt-id [prior owner])))
    (is (not= (:workflow/attempt-id prior) (:workflow/attempt-id owner)))
    (is (= [1 2] (mapv :authority/fence-generation [prior owner])))
    (doseq [stale [:authority/unowned prior (assoc owner :workflow/attempt-id (random-uuid))]]
      (is (= :conflict (:anomaly/type (advance! root id stale)))))
    (is (= successor (register! root id)))
    (let [stopped (stop! root id)]
      (is (= :full-stop (:authority/state stopped)))
      (is (= owner (:authority/fenced-attempt stopped)))
      (is (not (contains? stopped :authority/attempt)))
      (is (= stopped (stop! root id))))
    (is (= :unauthorized (:anomaly/type (advance! root id owner))))
    (is (= :full-stop (:authority/state (current root id))))))

(defn- ^{:stratum 1} check-legacy! [root]
  (let [id (random-uuid)
        active (register! root id)
        receipt (native/unbind-for-legacy-test! root id)]
    (is (= :active (:authority/state active)))
    (is (anomaly/anomaly? (advance! root id :authority/unowned)))
    (is (= active (current root id)))
    (is (= :full-stop (:authority/state (stop! root id))))
    (is (not (fs/exists? receipt)))))

(defn- ^{:stratum 1} check-uncertain! [root]
  (let [id (random-uuid)
        directory (native/directory root)]
    (is (= :active (:authority/state (register! root id))))
    (with-redefs [durability/operate-record! (partial native/lose-write-reply durability/operate-record!)]
      (is (anomaly/anomaly? (advance! root id :authority/unowned))))
    (is (= :qualified-root-released (durability/release-qualified-root! root)))
    (let [reopened (qualification/qualify! directory)
          retained (current reopened id)]
      (is (= 1 (get-in retained [:authority/attempt :authority/fence-generation])))
      (is (= :conflict (:anomaly/type (advance! reopened id :authority/unowned))))
      (is (= retained (current reopened id))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2 :integration true} test-exact-owner-transfer-and-stop-dominance
  (native/call-with-root check-transfer!))

(deftest ^{:stratum 2 :integration true} test-legacy-authority-cannot-acquire-an-attempt
  (native/call-with-root check-legacy!))

(deftest ^{:stratum 2 :integration true} test-reconcile-a-lost-acknowledgment-after-reopen
  (native/call-with-root check-uncertain!))

(deftest ^{:stratum 2 :integration true} test-transfer-cannot-overwrite-a-concurrent-owner-or-stop
  (doseq [stop-wins? [false true]]
    (native/call-with-root (partial check-race! stop-wins?))))

(comment (clojure.test/run-tests 'ai.miniforge.execution-grant.run-attempt-integration-test))
