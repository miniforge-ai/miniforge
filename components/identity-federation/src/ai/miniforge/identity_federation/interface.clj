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
  "Local operator authentication and isolated Sandbox assignment qualification."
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
  "Authenticate a local signed request using a dedicated key under a
   trusted service-owned directory. Use one process and serialize all
   credential changes with locking on local-credential-lock. Protect the path and its ancestors
   against replacement and inherited ACLs. The server supplies owner,
   path and observed request fields. No relationship grant is implied."
  [owner path material]
  (locking local-credential-lock (core/authenticate-local owner path material)))

(defn ^{:stratum 1} qualify
  "Private isolated qualification only. Trust the harness for enrollment,
   observations, clock and watermarks. Require one unsorted assertion per
   enrolled source with unsorted claims and signature maps. Pin each whole
   signed assertion by its lowercase canonical SHA-256 in :assertion-sha256.
   Generate a fresh evaluation UUID before each check. Only live sources
   carry that :confirmed-for UUID. Elevation requires all sources live.
   Advance observation :revision on any visibility or data change, separately
   from each :watermark. Never publish evidence or reuse stale continuations."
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
