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
  "Authenticate an explicitly enrolled local Sandbox operator."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.identity-federation.local :as local]
   [ai.miniforge.messages.interface :as messages]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} translate
  (messages/create-translator "config/identity-federation/messages/system.edn" :identity-federation/messages))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} authenticate-local
  "Authenticate a local signed request using a dedicated key under a
   trusted service-owned directory. Protect the path and its ancestors
   against replacement and inherited ACLs. The server supplies owner,
   path and observed request fields. No relationship grant is implied."
  [owner path material]
  (let [result (local/authenticate owner path material)]
    (if (and (some? result) (not (anomaly/anomaly? result)) (= owner result))
      result
      (anomaly/anomaly :unauthorized (translate :refused) {}))))
