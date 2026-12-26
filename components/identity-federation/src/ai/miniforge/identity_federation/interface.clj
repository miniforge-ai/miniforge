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
   [malli.core :as m]))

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
  "Derive one private snapshot for a trusted isolated test target. The harness
   uses ordinary unsorted maps for assertions, claims and signatures. It
   generates a fresh evaluation UUID before querying sources. Only a live
   source response for that evaluation may carry its :confirmed-for UUID.
   If any assertion carries elevation, all enrolled sources must confirm
   for that evaluation, including sources that ordinarily allow caching.
   Every source observation pins :assertion-sha256 to the lowercase SHA-256
   of the canonical bytes of the complete assertion, including its signature.
   The harness advances observation :revision on every change to visibility
   or data so a stale continuation cannot cross a withdrawal. Each source
   has its own :watermark, independent of this aggregate revision.
   The harness owns enrollment, clock and watermarks. Rebuild from all
   sources at each check. Never publish the returned evidence or accept an
   enrollment or observation from the requester."
  [evaluation enrollment observation assertions]
  (if (valid? [evaluation enrollment observation assertions])
    (core/qualify enrollment (assoc observation :evaluation evaluation) assertions)
    (core/refused)))

(comment
  (qualify (random-uuid) {} {} []))
