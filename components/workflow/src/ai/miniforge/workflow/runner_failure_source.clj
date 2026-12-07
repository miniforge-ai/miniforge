;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow.runner-failure-source
  "Select failure diagnostics without mixing unrelated execution or phase attempts."
  (:require [ai.miniforge.phase.interface :as phase]
            [ai.miniforge.workflow.failure-diagnostic :as diagnostic]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} execution-error [context]
  (last (drop (get context :execution/phase-error-offset 0) (:execution/errors context))))

(defn ^{:stratum 0} as-anomaly [value]
  (diagnostic/as-anomaly value))

(defn ^{:stratum 0} failed-result-message
  "The first non-empty result error message among the failed phases in
   PHASE-RESULTS (phase maps, as `:execution/phase-results` holds them), or
   nil. Release reports an executor failure only there: it sets no phase
   `:error`."
  [phase-results]
  (->> phase-results
       (filter phase/failed?)
       (keep #(get-in % [:result :error :message]))
       (filter string?)
       (filter not-empty)
       first))

(defn ^{:stratum 0} rate-limit-candidates
  "The non-empty phase error messages in PHASE-RESULTS that may be read as a
   rate limit: all but those whose phase judged its error not one
   (`:rate-limited?` false), such as verify's summary of failing tests."
  [phase-results]
  (->> phase-results
       (remove #(false? (get-in % [:error :rate-limited?])))
       (keep #(get-in % [:error :message]))
       (filter not-empty)))

(defn- ^{:stratum 0} matching-summary? [summary diagnostic]
  (and (map? summary) (map? diagnostic) (string? (:message summary))
       (= (:message summary) (:message diagnostic))))

(defn- ^{:stratum 0} retain-diagnostic [summary diagnostic]
  (let [data (merge (:data diagnostic) (:data summary))]
    (cond-> (merge diagnostic summary)
      (seq data) (assoc :data data))))

(defn- ^{:stratum 0} gate-summary? [error phase-result]
  (and (true? (:gate-failed? error)) (phase/result-succeeded? (:result phase-result))))

(defn- ^{:stratum 0} gate-cause [context phase-name phase]
  (let [entries (get-in context [:execution/response-chain :response-chain])
        entry (last (filter #(= phase-name (:operation %)) entries))]
    (when (and (seq (:phase/gate-errors phase))
               (= :anomalies.gate/validation-failed (:anomaly entry)))
      (:anomaly-map entry))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} phase-error [phase]
  (let [summary (:error phase)
        diagnostic (get-in phase [:result :error])]
    (cond
      (or (as-anomaly summary) (as-anomaly (:anomaly summary))) summary
      (matching-summary? summary diagnostic) (retain-diagnostic summary diagnostic)
      :else (or summary diagnostic))))

(defn- ^{:stratum 1} phase-cause [context phase-name phase error]
  (or (as-anomaly (get-in phase [:result :output]))
      (when (or (nil? error) (gate-summary? error phase))
        (gate-cause context phase-name phase))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} select-failure [context phase-name execution-error phase]
  (let [error (or execution-error (phase-error phase))
        cause (or (as-anomaly (:anomaly error)) (as-anomaly error)
                  (when-not execution-error
                    (phase-cause context phase-name phase error)))]
    {:error error :cause cause}))

(comment ::authoritative-failure-diagnostics)
