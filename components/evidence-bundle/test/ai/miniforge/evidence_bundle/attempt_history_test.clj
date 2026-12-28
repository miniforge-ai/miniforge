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

(defn- ^{:stratum 0} tool-record []
  {:tool/name :test :tool/version "v1" :tool/args {} :tool/invoked-at (java.util.Date.)
   :tool/duration-ms 1 :tool/exit-code 0})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} fixture []
  (let [claims (example)
        controller {:issuer "test" :custody (signing/memory-custody)}
        envelope (identity/issue controller "2026-12-17T00:00:00Z" claims)
        subject {:workflow/id (:workflow/id claims) :workflow/identity-digest (:identity/digest envelope)}
        owners (mapv #(assoc subject :workflow/attempt-id (random-uuid) :authority/fence-generation %) [1 2])
        expected (merge subject (select-keys claims [:tenant/id :authority/root-id]))
        context {:controller controller :envelope envelope :owners owners :expected expected}]
    (assoc context :observations (mapv #(history/observe context % (observation claims)) owners))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} no-attribution-to-the-resuming-attempt
  (let [{:keys [controller owners]} (fixture)
        source (first owners)
        record (descriptor (:workflow/id source))
        data (.getBytes "abc" "UTF-8")
        signed (artifact/bind-artifact controller source record data)
        valid? #(artifact/artifact-valid? controller %1 (:artifact/id record) %2 %3)]
    (is (valid? source signed data))
    (let [path [:artifact/metadata :steps]
          typed (artifact/bind-artifact controller source (assoc-in record path [:first :second]) data)
          list-steps (list :first :second)]
      (is (valid? source typed data))
      (is (not (valid? source (assoc-in typed path list-steps) data)))
      (is (nil? (artifact/bind-artifact controller source (assoc-in record path list-steps) data))))
    (is (not (valid? (second owners) signed data)))
    (is (not (valid? source signed (.getBytes "abd" "UTF-8"))))
    (is (not (valid? source (assoc-in signed [:artifact/provenance :provenance/phase] :plan) data)))
    (is (nil? (artifact/bind-artifact controller source (assoc record :artifact/size-bytes 1) data)))
    (is (nil? (artifact/bind-artifact controller source record (byte-array 3))))))

(deftest ^{:stratum 2} history-is-exact-and-ordered
  (let [{:keys [owners envelope observations] :as context} (fixture)
        claims (:identity/claims envelope)]
    (is (nil? (history/observe context (assoc (first owners) :workflow/identity-digest (:policy/digest claims))
                               (observation claims))))
    (is (nil? (history/observe (assoc-in context [:envelope :identity/claims :policy/revision] "edited")
                               (first owners) (observation claims))))
    (is (= observations (:evidence/attempts (history/verified-fields context))))
    (doseq [bad [(assoc context :owners (vec (reverse owners)))
                 (update context :observations pop)
                 (assoc context :observations (vec (reverse observations)))
                 (assoc-in context [:expected :tenant/id] (random-uuid))
                 (assoc-in context [:observations 1 :evidence/runtime-id] "another")]]
      (is (nil? (history/verified-fields bad))))
    (doseq [field [{:evidence/runtime-class :worktree} {:evidence/execution-mode :local}
                   {:evidence/runtime-id ""} {:execution/constraints-digest "different"}]]
      (is (nil? (history/observe context (first owners) (merge (observation claims) field)))))))

(deftest ^{:stratum 2} only-canonical-provenance-can-be-attested
  (let [{:keys [controller owners]} (fixture)
        source (first owners)
        path [:artifact/provenance :provenance/tool-executions]
        record (assoc-in (descriptor (:workflow/id source)) path [(tool-record)])
        data (.getBytes "abc" "UTF-8")
        bind #(artifact/bind-artifact controller source % data)]
    (is (some? (bind record)))
    (doseq [bad [(assoc record :artifact/content "abc")
                 (assoc record :unknown true)
                 (assoc-in record path [nil])
                 (assoc-in record path [(dissoc (tool-record) :tool/name)])
                 (assoc-in record path [(assoc (tool-record) :extra true)])
                 (update record :artifact/provenance dissoc :provenance/created-by-event-id)
                 (assoc-in record [:artifact/provenance :provenance/unknown] true)]]
      (is (nil? (bind bad))))))

(deftest ^{:stratum 2} descriptor-bounds-precede-record-processing
  (let [{:keys [controller owners]} (fixture)
        owner (first owners)
        record (descriptor (:workflow/id owner))
        data (.getBytes "abc" "UTF-8")
        signed (artifact/bind-artifact controller owner record data)]
    (doseq [value [(repeat nil) (nth (iterate vector nil) 256)]
            edit [#(assoc % :artifact/metadata {:data value})
                  #(with-meta % {:extra value})
                  #(assoc-in % [:artifact/provenance :provenance/tool-executions]
                             [(assoc (tool-record) :tool/args {:data value})])]]
      (is (nil? (artifact/bind-artifact controller owner (edit record) data)))
      (is (not (artifact/artifact-valid? controller owner (:artifact/id record) (edit signed) data))))))

(deftest ^{:stratum 2} protected-generations-may-have-gaps
  (let [{:keys [owners envelope] :as context} (fixture)
        runtime (observation (:identity/claims envelope))]
    (doseq [[generations valid?] [[[1 3] true] [[2 4] true] [[2 2] false] [[3 1] false]]]
      (let [attempts (mapv #(assoc %1 :authority/fence-generation %2) owners generations)
            records (mapv #(history/observe context % runtime) attempts)]
        (is (every? some? records))
        (is (= valid? (some? (history/verified-fields
                              (assoc context :owners attempts :observations records)))))))))

(comment (fixture))
