;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.workflow.checkpoint-recovery-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.file-durability.interface :as durability]
            [ai.miniforge.workflow.boundary.checkpoint-file :as file]
            [ai.miniforge.workflow.checkpoint-store :as store]
            [ai.miniforge.workflow.checkpoint-test-support :as fixture]
            [ai.miniforge.workflow.interface.checkpoints :as checkpoints]
            [babashka.fs :as fs]
            [clojure.edn :as edn]
            [clojure.test :refer [deftest is]]))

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

(comment (clojure.test/run-tests 'ai.miniforge.workflow.checkpoint-recovery-test))
