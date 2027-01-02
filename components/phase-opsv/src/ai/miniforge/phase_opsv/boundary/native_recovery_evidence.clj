;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.boundary.native-recovery-evidence
  "API surface class 1: protected publication of native recovery observations."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.artifact.interface :as artifact]
            [ai.miniforge.content-hash.interface :as hash]
            [ai.miniforge.evidence-bundle.interface :as evidence]
            [ai.miniforge.phase-opsv.messages :as msg]
            [ai.miniforge.phase-opsv.protected-material :as protected]
            [ai.miniforge.phase-opsv.retained-preparation :as original]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} refused []
  (anomaly/anomaly :conflict (msg/ts :recovery/native-proof-required) {}))

(defn- ^{:stratum 0} correlated? [input reference report]
  (let [plan (:recovery/plan reference)]
    (and (= (:recovery/artifact-ref input) (:recovery/artifact-ref reference) (:recovery/artifact-ref report))
         (= (:recovery/hash reference) (:recovery/hash report) (hash/content-hash plan))
         (= (:comparison/artifact-ref plan) (:comparison/artifact-ref report))
         (case (:verification/kind report)
           :native-load-quiescence (= (:recovery/binding plan) (:recovery/binding report))
           :baseline-recovery (= (:comparison/hash plan) (get-in report [:comparison/pin :comparison/hash]))
           false))))

(defn- ^{:stratum 0} verified? [ctx [kind type content-key] output value assembly]
  (let [id (:artifact/id value)
        content (:artifact/content value)]
    (and (uuid? id) (= id (get-in output [:opsv/phase-artifact-ids kind]))
         (= kind (get-in value [:artifact/metadata :opsv/material-kind]))
         (= type (:artifact/type value))
         (= kind (:verification/kind content))
         (= [id] (:opsv/phase-produced-artifact-refs output))
         (original/acknowledged? ctx assembly id)
         (= content (get output content-key))
         (some? (get-in value [:artifact/metadata :evidence/content-protection]))
         (protected/valid? ctx value))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} read! [ctx input reference [kind :as material] output]
  (anomaly/let-ok [output output
                   id (get-in output [:opsv/phase-artifact-ids kind])
                   value (artifact/read-published (get-in ctx [:execution/opts :opsv/artifact-directory]) id)
                   assembly (evidence/get-opsv-assembly (:opsv/evidence-assembly-store ctx)
                                                        (get-in ctx [:execution/input :opsv/evidence-bundle-id]))]
    (if (and (verified? ctx material output value assembly)
             (correlated? input reference (:artifact/content value)))
      output
      (refused))))
