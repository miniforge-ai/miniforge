;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.workflow.checkpoint-recovery-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.file-durability.interface :as durability]
            [ai.miniforge.workflow.boundary.checkpoint-file :as file]
            [ai.miniforge.workflow.checkpoint-store :as store]
            [ai.miniforge.workflow.checkpoint-store-lock :as lock]
            [ai.miniforge.workflow.checkpoint-test-support :as fixture]
            [ai.miniforge.workflow.interface.checkpoints :as checkpoints]
            [babashka.fs :as fs]
            [clojure.edn :as edn]
            [clojure.test :refer [deftest is]])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} committed! [root]
  (let [ctx (fixture/plan-completed-context root {})
        written (store/persist-execution-state! ctx)]
    (assoc written :workflow/id (:execution/id ctx))))

(defn- ^{:stratum 0} read-reference! [root id]
  (with-redefs [durability/resolve-qualified-root (constantly (fs/path root))]
    (checkpoints/inspect-current-checkpoint-reference! ::qualified-root id)))

(defn- ^{:stratum 0} rewrite! [path transform]
  (file/write! path (transform (edn/read-string (slurp path)))))

(defn- ^{:stratum 0} alias-directory! [alias target]
  (Files/createSymbolicLink (fs/path alias) (fs/path target) (make-array FileAttribute 0)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} published-reference-excludes-execution-state-and-changes-with-the-content
  (fixture/call-with-temp-checkpoint-root
    (fn [root]
      (let [{id :workflow/id snapshot :checkpoint/machine-snapshot-path} (committed! root)
            reference (read-reference! root id)]
        (is (not (anomaly/anomaly? reference)))
        (is (= id (:workflow/id reference)))
        (is (= (str (fs/file-name (fs/parent snapshot))) (:checkpoint/generation reference)))
        (is (= #{:workflow/id :checkpoint/generation :checkpoint/content-hash :checkpoint/recorded-at}
               (set (keys reference))))
        (is (= reference (read-reference! root id)))
        (rewrite! snapshot #(assoc % :execution/output {:changed true}))
        (let [changed (read-reference! root id)]
          (is (not (anomaly/anomaly? changed)))
          (is (not= (:checkpoint/content-hash reference) (:checkpoint/content-hash changed))))))))

(defn- ^{:stratum 1} check-persisted-bytes! [root]
  (let [{id :workflow/id phase :checkpoint/phase-path} (committed! root)
        delimiter [:phase/result :delimiter]]
    (rewrite! phase #(assoc-in % delimiter \,))
    (let [reference (read-reference! root id)
          truncated (binding [*print-level* 0 *print-length* 0] (read-reference! root id))]
      (is (= id (:workflow/id reference)))
      (is (= reference truncated))
      (rewrite! phase #(assoc-in % delimiter ","))
      (let [changed (read-reference! root id)]
        (is (= id (:workflow/id changed)))
        (is (not= (:checkpoint/content-hash reference) (:checkpoint/content-hash changed)))))))

(deftest ^{:stratum 1} manifest-cannot-name-the-phase-of-another-run
  (fixture/call-with-temp-checkpoint-root
    (fn [root]
      (let [{id :workflow/id manifest :checkpoint/manifest-path} (committed! root)
            {foreign-phase :checkpoint/phase-path} (committed! root)]
        (rewrite! manifest #(assoc-in % [:workflow/phase-checkpoints :plan] foreign-phase))
        (is (= :conflict (:anomaly/type (read-reference! root id))))))))

(deftest ^{:stratum 1} phase-identity-and-manifest-completeness-are-checked-independently
  (fixture/call-with-temp-checkpoint-root
    (fn [root]
      (let [{id :workflow/id phase :checkpoint/phase-path manifest :checkpoint/manifest-path} (committed! root)]
        (rewrite! phase #(assoc % :workflow/id (random-uuid)))
        (is (= :conflict (:anomaly/type (read-reference! root id))))
        (rewrite! manifest #(assoc % :workflow/phase-checkpoints {}))
        (is (= :conflict (:anomaly/type (read-reference! root id))))))))

(deftest ^{:stratum 1} an-alias-to-protected-generation-files-cannot-satisfy-the-manifest
  (fixture/call-with-temp-checkpoint-root
    (fn [root]
      (let [{id :workflow/id manifest :checkpoint/manifest-path snapshot :checkpoint/machine-snapshot-path} (committed! root)
            generation (fs/parent snapshot)
            alias (alias-directory! (fs/path (fs/parent generation) "0000000000000-aaaaaaaa") generation)]
        (rewrite! manifest #(assoc % :workflow/machine-snapshot-path (str (fs/path alias (fs/file-name snapshot)))))
        (is (= :unavailable (:anomaly/type (read-reference! root id))))))))

(deftest ^{:stratum 1} an-edn-value-cannot-impersonate-end-of-file
  (fixture/call-with-temp-checkpoint-root
    (fn [root]
      (let [{id :workflow/id manifest :checkpoint/manifest-path} (committed! root)]
        (spit manifest " :ai.miniforge.workflow.boundary.checkpoint-recovery-files/end {}" :append true)
        (is (= :invalid-input (:anomaly/type (read-reference! root id))))))))

(deftest ^{:stratum 1} an-interrupted-process-lock-wait-returns-unavailable
  (fixture/call-with-temp-checkpoint-root
    (fn [root]
      (let [{id :workflow/id} (committed! root)]
        (try
          (.interrupt (Thread/currentThread))
          (let [result (read-reference! root id)
                interrupted? (Thread/interrupted)]
            (is (= :unavailable (:anomaly/type result)))
            (is (true? interrupted?)))
          (finally (Thread/interrupted)))))))

(deftest ^{:stratum 1} an-interrupted-file-lock-wait-preserves-cancellation
  (fixture/call-with-temp-checkpoint-root
    (fn [root]
      (let [failure (anomaly/exception-anomaly :unavailable "interrupted" (InterruptedException.))
            result (with-redefs [lock/with-run-lock (constantly failure)]
                     (read-reference! root (random-uuid)))
            interrupted? (Thread/interrupted)]
        (is (= failure result))
        (is (true? interrupted?))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} checkpoint-bytes-preserve-character-types-independently-of-printer-settings
  (fixture/call-with-temp-checkpoint-root check-persisted-bytes!))

(comment (clojure.test/run-tests 'ai.miniforge.workflow.checkpoint-recovery-test))
