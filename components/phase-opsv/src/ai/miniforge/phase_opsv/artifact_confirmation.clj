;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.artifact-confirmation
  "Publish one immutable artifact and attach only its acknowledged reference."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.artifact.interface :as artifact]
            [ai.miniforge.evidence-bundle.interface :as evidence]
            [ai.miniforge.phase-opsv.artifact-model :as model]
            [ai.miniforge.phase-opsv.evidence-acknowledgment :as acknowledgment]
            [ai.miniforge.phase-opsv.messages :as msg]
            [ai.miniforge.phase-opsv.exception-policy :as exceptions]
            [ai.miniforge.phase-opsv.runtime-context :as context]
            [ai.miniforge.resource-cleanup.interface :as cleanup]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} failure [output]
  (anomaly/anomaly :unavailable (msg/t :evidence/artifact-publication-failed)
                   {:opsv/phase-output (model/confirmed-output output)}))

(defn- ^{:stratum 0} acknowledged! [ctx id]
  (let [bundle-id (get-in ctx [:execution/input :opsv/evidence-bundle-id])
        store (:opsv/evidence-assembly-store ctx)
        assembly (evidence/accumulate-opsv-evidence! store bundle-id {:opsv/artifact-refs [id]})]
    (acknowledgment/matches? assembly (context/workflow-id ctx) bundle-id id)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} confirm! [ctx value output]
  (let [directory (get-in ctx [:execution/opts :opsv/artifact-directory])
        published (if (anomaly/anomaly? value) value (artifact/publish! directory value))
        id (:artifact/id published)]
    (cond
      (anomaly/anomaly? published) (assoc-in published [:anomaly/data :opsv/phase-output] output)
      (acknowledged! ctx id) (model/attach output published)
      :else (assoc-in (failure output) [:anomaly/data :artifact/id] id))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} publish-native!
  "Preserve thrown critical causes for native effect settlement. Ordinary failures remain unconfirmed."
  [ctx value output]
  (try+ (cleanup/preserving-critical (partial confirm! ctx value output))
        (catch Object _
          (exceptions/propagate-critical! (:throwable &throw-context))
          (failure output))))

(defn ^{:stratum 2} publish-with-exception-handling [ctx value output]
  (try
    (confirm! ctx value output)
    (catch InterruptedException _
      (let [result (failure output)] (.interrupt (Thread/currentThread)) result))
    (catch Error _ (assoc (failure output) :anomaly/type :fatal))
    (catch Throwable _ (failure output))))

(comment
  (failure {}))
