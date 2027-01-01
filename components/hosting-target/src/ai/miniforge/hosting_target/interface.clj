;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.interface
  "API surface class 1 (in-process: EDN values). The conformance suite a
   hosting target's owner runs against their target, and miniforge against
   its local adapters (docs/architecture/hosting-target-contract.md)."
  (:require
   [ai.miniforge.hosting-target.core :as core]
   [ai.miniforge.hosting-target.target :as target]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} Target
  "The Malli schema of a target file: for each need the target meets, the
   function that opens its adapter and that function's settings."
  target/Target)

(defn ^{:stratum 0} qualify!
  "Run the suite against the target the file `(last command)` describes,
   print the result, and write its qualification report. `command` is the
   argv that repeats the run. Returns the exit code: 0 when every check of
   every need passed, 2 when the file cannot be used, 1 otherwise. `opts`
   are `qualification/run-gate!`'s, such as `:out-dir`."
  ([command] (qualify! command {}))
  ([command opts] (core/qualify! command opts)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} -main
  "`bb qualify hosting-target/conformance <target-file>` runs this."
  [& command]
  (let [exit-code (qualify! command)]
    (shutdown-agents)
    (System/exit exit-code)))

;------------------------------------------------------------------------------ Rich Comment
(comment (qualify! ["resources/qualification/hosting-targets/local.edn"]))
