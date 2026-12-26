;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.core
  "Running the suite for one target file."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.hosting-target.needs :as needs]
   [ai.miniforge.hosting-target.suite :as suite]
   [ai.miniforge.hosting-target.target :as target]
   [ai.miniforge.qualification.interface :as qualification]
   [babashka.fs :as fs]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} unusable-target
  "The exit code when there is no target to run the suite against."
  2)

(defn ^{:stratum 0} scenario
  "Run every need's fixture against `target`: the gate's scenario output.
   Adapters keep their files under `directory`."
  [{:target/keys [config adapters]} directory]
  (let [fixtures (mapv #(select-keys % [:need/id :need/checks]) needs/needs)
        results (into [] (mapcat (partial suite/results adapters directory)) needs/needs)]
    {:scenario/fixtures fixtures :scenario/config config :scenario/results results}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} run-gate!
  "Run `target`'s gate, its adapters' files under `directory`, recording
   `command` as the run's repeat command."
  [target directory opts command]
  (let [gate (suite/gate target)
        options (assoc opts :command (vec command))]
    (qualification/run-gate! gate #(scenario target directory) options)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} qualify!
  "See `interface/qualify!`."
  [command opts]
  (let [target (target/read-target (last command))]
    (if (anomaly/anomaly? target)
      (do (binding [*out* *err*] (println (:anomaly/message target)))
          unusable-target)
      (fs/with-temp-dir [directory {}]
        (let [result (run-gate! target directory opts command)]
          (run! println (qualification/summary-lines result))
          (qualification/exit-code result))))))

;------------------------------------------------------------------------------ Rich Comment
(comment (qualify! ["resources/qualification/hosting-targets/local.edn"] {:out-dir "/tmp/hosting-target"}))
