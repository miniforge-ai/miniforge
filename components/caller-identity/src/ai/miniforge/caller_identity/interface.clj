;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester
;; Line: Founder, Miniforge.ai (project)
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;;
;; Licensed under the Apache License, Version 2.0 (the "License");
;; you may not use this file except in compliance with the License.
;; You may obtain a copy of the License at
;;
;;     http://www.apache.org/licenses/LICENSE-2.0
;;
;; Unless required by applicable law or agreed to in writing, software
;; distributed under the License is distributed on an "AS IS" BASIS,
;; WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
;; See the License for the specific language governing permissions and
;; limitations under the License.
(ns ai.miniforge.caller-identity.interface
  "API surface class 1 (internal EDN). The identity ports (`interface.protocol`): which
   caller is calling and which principal, in which tenant, it acts for; and whether an
   acting context may take a run action. An identity adapter supplies the identity model,
   and `check-adapter` checks one against the conformance scenario; the reference
   adapter, for local use and tests, reads a static directory, and the signed reference
   adapter also checks that each request is signed by its caller. Functions return a
   value or an anomaly; none throws."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.caller-identity.conformance :as conformance]
   [ai.miniforge.caller-identity.conformance-scenario :as scenario]
   [ai.miniforge.caller-identity.port :as port]
   [ai.miniforge.caller-identity.reference.adapter :as adapter]
   [ai.miniforge.caller-identity.reference.directory :as directory]
   [ai.miniforge.caller-identity.reference.request :as request]
   [ai.miniforge.caller-identity.reference.secret-file :as secret-file]
   [ai.miniforge.caller-identity.reference.signed :as signed]
   [ai.miniforge.caller-identity.schema :as schema]
   [malli.util :as mu]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} actions
  "Miniforge's run actions: `:run/submit`, `read`, `control`, `approve` and `accept`."
  schema/actions)

(def ^{:stratum 0} PolicyRevision
  "Malli schema for a decision's `:decision/policy-revision`. Opaque to miniforge: visible
   ASCII only, 1 to 256 characters. The job API carries it and binds approvals to it."
  schema/PolicyRevision)

(defn ^{:stratum 0} authenticate
  "`{:identity/caller id :identity/tenant t :identity/principal p}` from `authenticator`
   for `material`, which asserts `:material/principal-id`; else an anomaly. The answer is
   a tenancy Identity plus the caller, so `establish-acting` takes it as is. An answer for
   another principal, or one placed outside that principal's tenant, is refused as invalid
   adapter output."
  [authenticator material]
  (port/authenticate authenticator material))

(defn ^{:stratum 0} authorize
  "`{:decision/allowed? b :decision/reason kw :decision/policy-revision s}` from
   `authorizer` for the tenancy ActingContext `acting` taking `action`, one of `actions`,
   on `resource` (`:resource/tenant-id`, `:resource/owner-id`, and `:resource/workflow`,
   `{:workflow/id :workflow/version}`); else an anomaly. A resource without a workflow is
   invalid input. `s` is a `PolicyRevision`. An adapter that allows an action on another
   tenant's run, or names a revision outside `PolicyRevision`, is refused as invalid
   adapter output."
  [authorizer acting action resource]
  (port/authorize authorizer acting action resource))

(def ^{:stratum 0} conformance-scenario
  "The world `check-adapter` runs in: tenants, members with their grants and the workflows
   those cover, and the principals each caller acts for."
  scenario/scenario)

(defn ^{:stratum 0} check-adapter
  "Every conformance check against the adapter `harness` builds, as a vector of
   `{:check/id kw :check/passed? b :check/expected x :check/actual y}`; the adapter
   conforms when every check passed. `harness` is `{:build f :material g}`:
   `(f conformance-scenario)` returns one value implementing both ports, and
   `(g caller-id principal-id)` returns that caller's authentication material."
  [harness]
  (conformance/check-adapter harness))

(defn ^{:stratum 0} reference-adapter
  "The reference adapter over a static `directory`, or an anomaly naming each problem in
   it. Its material is `:material/caller-id` and `:material/principal-id`, and it trusts
   the caller id as given."
  [directory]
  (adapter/reference-adapter directory))

(defn ^{:stratum 0} signed-reference-adapter
  "Authenticate `signed/Material` using `:directory/signing-keys` and the
   configured timestamp skew, then check the directory's grants.
   `options` may supply a zero-argument `:now` function returning an Instant."
  ([directory] (signed-reference-adapter directory {}))
  ([directory options] (signed/signed-adapter directory options)))

(def ^{:stratum 0} UnsignedMaterial
  "Closed request material for local signing, before attaching the signature."
  (mu/dissoc signed/Material :material/signature))

(defn ^{:stratum 0} request-signature
  "Sign `signed/Material` using a 32-byte lowercase hexadecimal key.
   Returns lowercase HMAC-SHA256 hex or an invalid-input anomaly."
  [signing-key material]
  (request/signature signing-key material))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} load-reference-adapter
  "`reference-adapter` over the directory in the EDN file at `path`."
  [path]
  (anomaly/let-ok [directory (directory/read-edn path)]
    (reference-adapter directory)))

(defn ^{:stratum 1} load-signed-reference-adapter
  "`signed-reference-adapter` over the directory in the EDN file at `path`. The file
   holds signing keys, so one that any user but its owner may read, write or run is
   refused before it is read."
  ([path] (load-signed-reference-adapter path {}))
  ([path options]
   (anomaly/let-ok [directory (secret-file/read-edn path)]
     (signed-reference-adapter directory options))))

(comment
  (let [adapter (reference-adapter conformance-scenario)
        material (fn [caller-id principal-id] {:material/caller-id caller-id :material/principal-id principal-id})]
    [(remove :check/passed? (check-adapter {:build reference-adapter :material material}))
     (authenticate adapter (material "app-a" (scenario/id "alice")))]))
