;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.evidence-bundle.attempt-history-test
  (:require [ai.miniforge.evidence-bundle.artifact-binding :as artifact]
            [ai.miniforge.evidence-bundle.attempt-history :as history]
            [ai.miniforge.runtime-signing.interface :as signing]
            [ai.miniforge.workflow-identity.interface :as identity]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} example []
  (let [hash-value (apply str (repeat 64 "c"))]
    {:workflow/id (random-uuid) :tenant/id (random-uuid) :principal/id (random-uuid)
     :workflow/definition-id :example :workflow/definition-version "1"
     :workflow/definition-digest hash-value :workflow/spec-digest hash-value
     :workflow/contract-digest hash-value :workflow/intent-digest hash-value
     :authority/root-id "alpha" :execution/mode :governed :execution/isolation :capsule
     :execution/allowed-runtime-classes #{:k8s} :execution/constraints-digest hash-value
     :policy/revision "v1" :policy/digest hash-value}))

(defn ^{:stratum 0} observation [claims]
  {:evidence/execution-mode :governed :evidence/runtime-class :k8s
   :evidence/runtime-id (str (random-uuid)) :execution/constraints-digest (:execution/constraints-digest claims)})

(defn- ^{:stratum 0} descriptor [id]
  (let [digest "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        now (java.util.Date.)]
    {:artifact/id (random-uuid) :artifact/type :test-results :artifact/size-bytes 3
     :artifact/content-hash digest :artifact/created-at now
     :artifact/provenance {:provenance/workflow-id id :provenance/phase :verify
                           :provenance/agent :tester :provenance/agent-instance-id (random-uuid)
                           :provenance/created-at now :provenance/created-by-event-id (random-uuid)
                           :provenance/source-artifacts [] :provenance/tool-executions []
                           :provenance/content-hash digest}}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} fixture []
  (let [claims (example)
        controller {:issuer "test" :custody (signing/memory-custody)}
        envelope (identity/issue controller "2026-12-17T00:00:00Z" claims)
        subject {:workflow/id (:workflow/id claims) :workflow/identity-digest (:identity/digest envelope)}
        owners (mapv #(assoc subject :workflow/attempt-id (random-uuid) :authority/fence-generation %) [1 2])]
    {:controller controller :envelope envelope :owners owners
     :expected (merge subject (select-keys claims [:tenant/id :authority/root-id]))
     :observations (mapv #(history/observe controller claims % (observation claims)) owners)}))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} no-attribution-to-the-resuming-attempt
  (let [{:keys [controller owners]} (fixture)
        source (first owners)
        record (descriptor (:workflow/id source))
        data (.getBytes "abc" "UTF-8")
        signed (artifact/bind-artifact controller source record data)
        valid? #(artifact/artifact-valid? controller %1 (:artifact/id record) %2 %3)]
    (is (valid? source signed data))
    (is (not (valid? (second owners) signed data)))
    (is (not (valid? source signed (.getBytes "abd" "UTF-8"))))
    (is (not (valid? source (assoc-in signed [:artifact/provenance :provenance/phase] :plan) data)))
    (is (nil? (artifact/bind-artifact controller source (assoc record :artifact/size-bytes 1) data)))
    (is (nil? (artifact/bind-artifact controller source record (byte-array 3))))))

(deftest ^{:stratum 2} history-is-exact-and-ordered
  (let [{:keys [controller owners envelope observations] :as context} (fixture)
        claims (:identity/claims envelope)]
    (is (= observations (:evidence/attempts (history/verified-fields context))))
    (doseq [bad [(assoc context :owners (vec (reverse owners)))
                 (update context :observations pop)
                 (assoc context :observations (vec (reverse observations)))
                 (assoc-in context [:expected :tenant/id] (random-uuid))
                 (assoc-in context [:observations 1 :evidence/runtime-id] "another")]]
      (is (nil? (history/verified-fields bad))))
    (doseq [field [{:evidence/runtime-class :worktree} {:evidence/execution-mode :local}
                   {:evidence/runtime-id ""} {:execution/constraints-digest "different"}]]
      (is (nil? (history/observe controller claims (first owners) (merge (observation claims) field)))))))

(comment (fixture))
