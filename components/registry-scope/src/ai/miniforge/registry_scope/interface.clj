;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.registry-scope.interface
  "API surface class 1 (in-process: protocols and EDN values). Registry
   credentials scoped to one run (hosting-target contract, need 2), used
   through `interface.protocol`."
  (:require
   [ai.miniforge.registry-scope.memory :as memory]
   [ai.miniforge.registry-scope.schema :as schema])
  (:import
   [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} Scope
  "Malli schema of what `issue!` takes."
  schema/Scope)

(def ^{:stratum 0} Credential
  "Malli schema of what `issue!` returns. `:credential/secret` is a secret."
  schema/Credential)

(defn ^{:stratum 0} run-prefix
  "The repository prefix of the run `scope` names on `host`:
   `<host>/<tenant>/<run>/`. Every adapter scopes its credentials to it."
  [host scope]
  (schema/run-prefix host scope))

(defn ^{:stratum 0} memory-registry
  "An empty registry held in memory, for tests and fake-backed runs."
  []
  (memory/create #(Instant/now)))
