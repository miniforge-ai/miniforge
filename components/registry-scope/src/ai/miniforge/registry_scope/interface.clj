;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.registry-scope.interface
  "API surface class 1 (in-process: protocols and EDN values). Registry
   credentials scoped to one run (hosting-target contract, need 2), used
   through `interface.protocol`."
  (:require
   [ai.miniforge.registry-scope.conformance :as conformance]
   [ai.miniforge.registry-scope.conformance.access :as access]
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

(def ^{:stratum 0} access-granted
  "What a `run-conformance` hook returns when the registry allowed the
   attempt."
  access/granted)

(def ^{:stratum 0} access-refused
  "What a `run-conformance` hook returns when the registry refused the
   attempt."
  access/refused)

(defn ^{:stratum 0} run-conformance
  "Run the checks every registry adapter must pass. `:make-target` makes a
   target for each check, a map. `:registry` is the adapter. `:push!` and
   `:pull` take a credential and a repository, and use the registry itself:
   one pushes a small image there, the other pulls it. They return
   `access-granted` or `access-refused`. Any other return, such as a
   network failure, passes no check. `:other-host`, optional, is the host
   of another registry that the two can reach, such as one in another region.
   Four optional hooks: `:seed!` takes a repository, on either host, and
   puts a small image there as its registry's owner, returning
   `access-granted`. `:await-expiry!` takes a credential and returns once
   it has expired. `:disconnect!` makes the registry unreachable for the
   adapter. `:issue-as-other!` takes a scope and tries to issue a
   credential as an identity that is not miniforge's, returning
   `access-refused` when the target refused it.
   Returns one `{:check/id :check/outcome :check/detail}` per check. Only
   `:check/passed` counts. A check is `:check/unrun` when the target
   lacks the hook or the host it needs. No detail holds a credential."
  [opts]
  (conformance/run opts))
