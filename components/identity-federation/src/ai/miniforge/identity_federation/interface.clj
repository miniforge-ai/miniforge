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
(ns ai.miniforge.identity-federation.interface
  "API surface class 1 (internal EDN). Trusted local authentication and isolated Sandbox assignment qualification."
  (:require
   [ai.miniforge.identity-federation.core :as core]
   [ai.miniforge.identity-federation.schema :as schema]
   [malli.core :as m]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} valid? (m/validator schema/Input))

(defonce ^{:stratum 0 :doc "The single service process must hold this monitor throughout local key rotation."}
  local-credential-lock (Object.))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} authenticate-local
  "Verify server-observed request fields for an enrolled local owner.
   Protect the private key path, ancestors and ACLs. Use one process and
   serialize key changes on local-credential-lock. Authorize separately."
  [owner path material]
  (locking local-credential-lock (core/authenticate-local owner path material)))

(defn ^{:stratum 1} qualify
  "Isolated harness only. Trust its clock, enrollment and watermarks.
   Supply one unsorted assertion, claims and signature map per source.
   Pin the signed assertion by lowercase canonical SHA-256 in :assertion-sha256.
   Only live responses carry the fresh evaluation UUID in :confirmed-for.
   Elevation needs all sources live. Advance :revision on every visibility
   or data change. Keep evidence private and invalidate stale continuations."
  [evaluation enrollment observation assertions]
  (try+
    (if (and (vector? assertions) (map? enrollment) (map? (:sources enrollment))
             (= (count assertions) (count (:sources enrollment)))
             (valid? [evaluation enrollment observation assertions]))
      (core/qualify enrollment (assoc observation :evaluation evaluation) assertions)
      (core/refused))
    (catch ClassCastException _ (core/refused))))

(comment
  (qualify (random-uuid) {} {} []))
