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
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.caller-identity.interface :as caller]
   [ai.miniforge.caller-identity.interface.protocol :as protocol]
   [ai.miniforge.identity-federation.evidence :as evidence]
   [ai.miniforge.identity-federation.local :as local]
   [ai.miniforge.identity-federation.schema :as schema]
   [ai.miniforge.messages.interface :as messages]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} translate
  (messages/create-translator "config/identity-federation/messages/system.edn" :identity-federation/messages))

(def ^{:private true :stratum 0} valid? (m/validator schema/Input))

(defn- ^{:stratum 0} snapshot [config observation basis]
  (let [{:keys [identity person mapping-revision]} config
        principal (:identity/principal identity)
        assignments (for [[[issuer _] {:keys [groups]}] basis group groups] [issuer group])]
    {:tenant (:principal/tenant-id principal) :revision (:revision observation)
     :mapping-revision mapping-revision :controllers {(:principal/id principal) person}
     :assignments {[:tenant person] (set assignments)}}))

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

(defn- ^{:stratum 1} authenticated [config observation assertions]
  (let [enrollment (:identity config)
        principal (:identity/principal enrollment)]
    (when (= :human (:principal/kind principal))
      (when-let [basis (evidence/verify-all config observation assertions)]
        (let [adapter (reify protocol/Authenticator (authenticate [_ _] enrollment))
              identity (caller/authenticate adapter {:material/principal-id (:principal/id principal)})]
          (when-not (anomaly/anomaly? identity)
            {:identity identity :snapshot (snapshot config observation basis) :basis basis}))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} qualify
  "Derive one private snapshot for a trusted isolated test target. The harness
   owns config, epoch-second clock and source watermarks. Rebuild from all
   sources at each check. Never publish the returned evidence or accept an
   enrollment or observation from the requester."
  [config observation assertions]
  (or (when (valid? [config observation assertions])
        (authenticated config observation assertions))
      (anomaly/anomaly :unauthorized (translate :refused) {})))
