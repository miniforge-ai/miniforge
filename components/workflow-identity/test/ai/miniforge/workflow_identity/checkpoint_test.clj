;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow-identity.checkpoint-test
  (:require [ai.miniforge.runtime-signing.interface :as signing]
            [ai.miniforge.workflow-identity.interface :as identity]
            [ai.miniforge.workflow-identity.schema-test :as sample]
            [ai.miniforge.workflow-identity.seal :as seal]
            [ai.miniforge.workflow-identity.seal-test :as vectors]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} fixture []
  (let [controller {:issuer "test" :custody (signing/memory-custody)}
        paths ["spec" "snapshot" "plan" "workspace"]
        files (zipmap paths (map #(.getBytes ^String % "UTF-8") paths))
        claims (assoc (sample/example) :workflow/spec-digest (seal/digest (files "spec")))
        signed (identity/issue controller vectors/issued-at claims)
        expected (vectors/expected signed)
        owner (merge (select-keys expected [:workflow/id :workflow/identity-digest])
                     {:workflow/attempt-id (random-uuid) :authority/fence-generation 2})]
    [{:controller controller :expected expected :envelope signed :owner owner}
     (merge owner
            {:checkpoint/format-version 2 :checkpoint/generation (random-uuid) :workflow/workflow-id :example
             :workflow/workflow-version "1" :workflow/spec-path "spec" :workflow/status :paused
             :workflow/spec-hash (:workflow/spec-digest claims) :execution/mode :governed
             :workflow/started-at vectors/issued-at :workflow/last-checkpoint-at vectors/issued-at
             :workflow/backend "test" :workflow/machine-state :waiting
             :workflow/machine-snapshot-path "snapshot" :workflow/workspace-checkpoints ["workspace"]
             :workflow/phases-completed [:plan] :workflow/phase-checkpoints {:plan "plan"}})
     files]))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} verify-exact-files-and-current-reference
  (let [[context draft files] (fixture)
        {:keys [manifest reference]} (identity/prepare-checkpoint context draft files)
        newer (identity/prepare-checkpoint context (assoc draft :checkpoint/generation (random-uuid)) files)
        verify (partial identity/verify-checkpoint context reference manifest)
        copies (verify files)]
    (is (= :checkpoint/manifest (get-in manifest [:record/binding :binding/record-kind])))
    (is (= (str (:checkpoint/generation draft)) (get-in manifest [:record/binding :binding/record-id])))
    (is (some? (:reference newer)))
    (is (nil? (identity/verify-checkpoint context (:reference newer) manifest files)))
    (is (nil? (identity/verify-checkpoint context (assoc reference :checkpoint/digest "") manifest files)))
    (is (nil? (identity/verify-checkpoint context reference (assoc manifest :workflow/status :running) files)))
    (doseq [[path data] files]
      (is (= (seq data) (seq (get copies path))))
      (is (not (identical? data (get copies path))))
      (is (nil? (verify (dissoc files path))))
      (is (nil? (verify (assoc files path (byte-array 0))))))
    (is (nil? (verify (assoc files "extra" (byte-array 1)))))
    (is (nil? (identity/prepare-checkpoint context manifest files)))
    (doseq [bad [(update-in context [:owner :authority/fence-generation] inc)
                 (assoc-in context [:envelope :identity/claims :execution/mode] :local)
                 (assoc-in context [:expected :workflow/id] (random-uuid))]]
      (is (nil? (identity/verify-checkpoint bad reference manifest files)))
      (is (nil? (identity/prepare-checkpoint bad draft files))))))

(deftest ^{:stratum 1} reject-inconsistent-drafts
  (let [[context draft files] (fixture)]
    (doseq [bad [(assoc draft :execution/mode :local) (assoc draft :workflow/workflow-version "2")
                 (assoc draft :workflow/phases-completed [:plan :plan])
                 (assoc draft :workflow/phase-checkpoints {}) (assoc draft :extra true)
                 (assoc draft :checkpoint/format-version 1)
                 (assoc draft :workflow/workspace-checkpoints ["snapshot"])
                 (dissoc draft :checkpoint/generation) (dissoc draft :workflow/attempt-id)]]
      (is (nil? (identity/prepare-checkpoint context bad files))))
    (is (nil? (identity/prepare-checkpoint context draft (assoc files "spec" (byte-array 0)))))))

(comment (fixture))
