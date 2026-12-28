;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.workflow.checkpoint-recovery-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.file-durability.interface :as durability]
            [ai.miniforge.workflow.boundary.checkpoint-file :as file]
            [ai.miniforge.workflow.boundary.checkpoint-recovery-files :as files]
            [ai.miniforge.workflow.checkpoint-store :as store]
            [ai.miniforge.workflow.checkpoint-store-lock :as lock]
            [ai.miniforge.workflow.checkpoint-test-support :as fixture]
            [ai.miniforge.workflow.interface.checkpoints :as checkpoints]
            [babashka.fs :as fs]
            [clojure.edn :as edn]
            [clojure.test :refer [deftest is]]
            [slingshot.slingshot :refer [throw+ try+]])
  (:import [java.nio.file Files OpenOption StandardOpenOption]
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

(defn- ^{:stratum 0} directory-key [path]
  (:fileKey (fs/read-attributes path "basic:fileKey" {:nofollow-links true})))

(defn- ^{:stratum 0} append-truncated-utf8! [path]
  ;; An unfinished two-byte character in a comment would pass a replacing decoder.
  (with-open [out (Files/newOutputStream (fs/path path) (into-array OpenOption [StandardOpenOption/APPEND]))]
    (.write out (byte-array [10 59 -61]))))

(defn- ^{:stratum 0} pad-to-limit! [path]
  (let [remaining (- files/max-record-bytes (Files/size (fs/path path)))]
    (spit path (.repeat " " (int remaining)) :append true)))

(defn- ^{:stratum 0} swap-before-inspection! [acquire! saved path id inspect!]
  (acquire! path id
            (fn []
              (fs/move path saved)
              (fs/create-dir path)
              (inspect!))))

(deftest ^{:stratum 0} structured-storage-refusal-never-escapes-inspection
  (with-redefs [durability/resolve-qualified-root (fn [_] (throw+ (files/refused :conflict)))]
    (let [result (checkpoints/inspect-current-checkpoint-reference! ::qualified-root (random-uuid))]
      (is (= :unavailable (:anomaly/type result)))
      (is (not (contains? result :checkpoint/content-hash))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} checkpoint-byte-limit-is-inclusive-and-counts-even-trailing-whitespace
  (fixture/call-with-temp-checkpoint-root
    (fn [root]
      (let [{id :workflow/id phase :checkpoint/phase-path} (committed! root)]
        (pad-to-limit! phase)
        (is (= files/max-record-bytes (Files/size (fs/path phase))))
        (is (= id (:workflow/id (read-reference! root id))))
        (spit phase " " :append true)
        (is (= :invalid-input (:anomaly/type (read-reference! root id))))))))

(deftest ^{:stratum 1} malformed-utf8-in-any-committed-record-prevents-a-reference
  (fixture/call-with-temp-checkpoint-root
    (fn [root]
      (doseq [key [:checkpoint/manifest-path :checkpoint/machine-snapshot-path :checkpoint/phase-path]]
        (let [{id :workflow/id :as checkpoint} (committed! root)]
          (is (= id (:workflow/id (read-reference! root id))))
          (append-truncated-utf8! (get checkpoint key))
          (is (= :unavailable (:anomaly/type (read-reference! root id))) (str key)))))))

(deftest ^{:stratum 1} a-root-replaced-during-lock-acquisition-is-never-read
  (fixture/call-with-temp-checkpoint-root
    (fn [parent]
      (let [root (fs/create-dir (fs/path parent "current"))
            saved (fs/path parent "original")
            {id :workflow/id} (committed! root)
            original (directory-key root)
            failure (files/refused :unavailable)]
        (is (some? original))
        (with-redefs [durability/resolve-qualified-root (fn [_] (if (= original (directory-key root)) root failure))
                      lock/with-run-lock (partial swap-before-inspection! lock/with-run-lock saved)
                      files/read! (fn [_] (throw (AssertionError.)))]
          (is (identical? failure (checkpoints/inspect-current-checkpoint-reference! ::qualified-root id)))
          (is (= original (directory-key saved))))))))

(deftest ^{:stratum 1} losing-the-root-while-reading-suppresses-the-reference
  (fixture/call-with-temp-checkpoint-root
    (fn [root]
      (let [{id :workflow/id} (committed! root)
            actual-read! files/read!
            failure (files/refused :unavailable)
            current (atom (fs/path root))]
        (with-redefs [durability/resolve-qualified-root (fn [_] @current)
                      files/read! (fn [path] (reset! current failure) (actual-read! path))]
          (is (identical? failure (checkpoints/inspect-current-checkpoint-reference! ::qualified-root id))))))))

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
        (try+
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
