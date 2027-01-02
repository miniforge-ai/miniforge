;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.kubernetes-load-quiescence-retention-fixtures
  (:require [ai.miniforge.artifact.interface :as artifact]
            [ai.miniforge.evidence-bundle.interface :as evidence]
            [ai.miniforge.phase-opsv.boundary.http-transport :as http]
            [ai.miniforge.phase-opsv.interface :as phase]
            [ai.miniforge.phase-opsv.kubernetes-capture-test-support :as wire]
            [ai.miniforge.phase-opsv.kubernetes-load-absence-fixtures :as absence]
            [ai.miniforge.phase-opsv.kubernetes-load-stop-fixtures :as owned]
            [ai.miniforge.phase-opsv.protected-material :as protected]
            [clojure.test :refer [is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} with-created owned/with-created)

(def ^{:stratum 0} secret-sentinel
  "Synthetic sensitive annotation used to pin protected retention and original findings."
  "never-retain-this-quiescence-password")

(defn ^{:stratum 0} unresolved [pod]
  (update pod "spec" dissoc "schedulingGates"))

(defn ^{:stratum 0} foreign [pod]
  (assoc-in pod ["metadata" "uid"] "foreign-replacement"))

(defn ^{:stratum 0} routes [fixture pod]
  (assoc (get-in fixture [:native :routes]) (absence/pod-path fixture) pod))

(defn ^{:stratum 0} retain-with [fixture respond!]
  (let [calls (atom [])
        input (dissoc (:request fixture) :effect/id)]
    (with-redefs [http/start! (partial respond! calls) http/response-fields identity]
      [(phase/retain-kubernetes-load-quiescence! (:ctx fixture) input) @calls])))

(defn- ^{:stratum 0} acknowledged? [ctx id]
  (let [store (:opsv/evidence-assembly-store ctx)
        bundle (get-in ctx [:execution/input :opsv/evidence-bundle-id])
        assembly (evidence/get-opsv-assembly store bundle)]
    (contains? (:opsv/artifact-refs assembly) id)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} secret-bearing [pod]
  (assoc-in pod ["metadata" "annotations" "password"] secret-sentinel))

(defn ^{:stratum 1} retain [fixture routes]
  (retain-with fixture (partial wire/reply! routes)))

(defn ^{:stratum 1} check-lineage [{:keys [ctx plan-id]} result]
  (let [report (:opsv/native-load-quiescence result)
        id (get-in result [:opsv/phase-artifact-ids :native-load-quiescence])
        directory (get-in ctx [:execution/opts :opsv/artifact-directory])
        value (artifact/read-published directory id)]
    (is (uuid? id))
    (is (= [id] (:opsv/phase-produced-artifact-refs result)))
    (is (acknowledged? ctx id))
    (is (= report (:artifact/content value)))
    (is (protected/valid? ctx value))
    (is (= :opsv-verification-report (:artifact/type value)))
    (is (= (:execution/id ctx) (get-in value [:artifact/metadata :workflow/id])))
    (is (= plan-id (:recovery/artifact-ref report)))
    value))

(comment ::real-creation-receipt-admitted-plan-and-evidence-only-native-http-is-simulated)
