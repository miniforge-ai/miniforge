;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.registry-admission.interface
  "API surface class 1 (in-process: EDN values). Which requests a registry
   credential admits (hosting-target contract, need 2). The credentials are
   held in an atom the caller keeps, and nothing here uses the network."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.registry-admission.core :as core]
   [ai.miniforge.registry-admission.credentials :as credentials]
   [ai.miniforge.registry-admission.messages :as msg]
   [ai.miniforge.registry-scope.interface :as registry-scope]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} scope? (m/validator registry-scope/Scope))

(def ^{:stratum 0} version-path
  "Where a client asks whether its credential is taken before it uses it."
  core/version-path)

(defn ^{:stratum 0} revoke!
  "Take the credential `id` out of `issued`. No later request is admitted
   with it."
  [issued id]
  (credentials/revoke! issued id))

(defn ^{:stratum 0} admit
  "What becomes of a request, a map of `:request/method`, its still encoded
   `:request/path` and `:request/query`, and `:request/authorization`, the
   header's value. `{:admission/target target}` is the path and query to ask
   the registry for, written again from what was read. `{:admission/answer
   answer}` answers it without the registry: a refusal, or the version check."
  [issued request now]
  (core/admit issued request now))

(defn ^{:stratum 0} refusal
  "The answer, a map of `:answer/status`, `:answer/headers` and
   `:answer/body`, that refuses a request for `reason`, such as
   `:refusal/unreachable` when the registry did not answer."
  [reason]
  (core/refusal reason))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} issue!
  "Add to `issued`, an atom that starts as an empty map, a credential for the
   run `scope` names on `host`, and return it: a `registry-scope` Credential.
   Returns an `:invalid-input` anomaly when `scope` is not a `registry-scope`
   Scope or has expired by `now`, an Instant. The atom holds no secret."
  [issued host scope now]
  (if (scope? scope)
    (credentials/issue! issued host scope now)
    (anomaly/anomaly :invalid-input (msg/t :scope/invalid) {})))
