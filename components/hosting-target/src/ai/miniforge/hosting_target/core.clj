;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.core
  "Running the suite for one target file."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.hosting-target.suite :as suite]
   [ai.miniforge.hosting-target.target :as target]
   [ai.miniforge.qualification.interface :as qualification]
   [babashka.fs :as fs]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} unusable-target
  "The exit code when there is no target to run the suite against."
  2)

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} qualify!
  "See `interface/qualify!`."
  [command opts]
  (let [target (target/read-target (last command))]
    (if (anomaly/anomaly? target)
      (do (binding [*out* *err*] (println (:anomaly/message target)))
          unusable-target)
      (fs/with-temp-dir [directory {}]
        (let [result (qualification/run-gate! (suite/gate target)
                                              #(suite/scenario target directory)
                                              (assoc opts :command (vec command)))]
          (run! println (qualification/summary-lines result))
          (qualification/exit-code result))))))
