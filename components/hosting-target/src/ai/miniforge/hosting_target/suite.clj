;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.suite
  "The hosting-target suite as a qualification gate: one criterion for each
   check of each need, whether or not the target meets the need."
  (:require
   [ai.miniforge.hosting-target.local :as local]
   [ai.miniforge.hosting-target.messages :as msg]
   [ai.miniforge.hosting-target.needs :as needs]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} statuses
  "A criterion's status and reason, by the fixture's outcome."
  {:check/passed {:criterion/status :status/pass}
   :check/failed {:criterion/status :status/fail :criterion/reason (msg/t :result/failed)}
   :check/unrun {:criterion/status :status/unrun :criterion/reason (msg/t :result/unrun)}})

(defn ^{:stratum 0} gate
  "The gate that qualifies `target`, named for it."
  [target]
  (let [target-name (name (get-in target [:target/config :target/id]))]
    {:gate/id (keyword "hosting-target" target-name)
     :gate/title (msg/t :gate/title {:target target-name})
     :gate/issue 2734
     :gate/criteria (vec (for [need needs/needs
                               check (:need/checks need)]
                           {:criterion/id (needs/criterion-id need check)
                            :criterion/description (msg/t (keyword "need" (name (:need/id need))))}))}))

(defn- ^{:stratum 0} outcomes
  "What `need`'s fixture found of `adapter`, one result per check. Every
   check fails when the adapter does not open."
  [{:need/keys [run checks]} {:adapter/keys [open settings]} directory]
  (try
    (run (open settings directory))
    (catch Exception e
      (for [check checks]
        {:check/id check :check/outcome :check/failed :check/detail {:thrown (.getName (class e))}}))))

(defn- ^{:stratum 0} observed
  "What the report records beside a check: the adapter, whose it is, and
   what the check saw."
  [{adapter :adapter/name} detail]
  {:adapter/name adapter
   :adapter/owner (if (= local/adapters-namespace (namespace adapter)) :owner/miniforge :owner/target)
   :check/detail detail})

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} results
  "One criterion result for each of `need`'s checks."
  [adapters directory need]
  (let [adapter (get adapters (:need/id need))
        unrun (fn [reason]
                (for [check (:need/checks need)]
                  {:criterion/id (needs/criterion-id need check)
                   :criterion/status :status/unrun
                   :criterion/reason (msg/t reason)}))]
    (cond
      (nil? (:need/run need)) (unrun :result/no-fixture)
      (nil? adapter) (unrun :result/no-adapter)
      :else (for [{:check/keys [id outcome detail]} (outcomes need adapter directory)]
              (assoc (get statuses outcome)
                     :criterion/id (needs/criterion-id need id)
                     :criterion/observed (observed adapter detail))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} scenario
  "Run every need's fixture against `target`: the gate's scenario output.
   Adapters keep their files under `directory`."
  [{:target/keys [config adapters]} directory]
  {:scenario/fixtures (mapv #(select-keys % [:need/id :need/checks]) needs/needs)
   :scenario/config config
   :scenario/results (into [] (mapcat (partial results adapters directory)) needs/needs)})
