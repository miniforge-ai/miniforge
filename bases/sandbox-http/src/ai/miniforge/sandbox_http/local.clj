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
(ns ai.miniforge.sandbox-http.local
  "API surface class 2. Signed requests for the first-party local client.
   Browser session bootstrap and resource authorization are separate."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.identity-federation.interface :as identity]
   [ai.miniforge.sandbox-http.request :as request]
   [ai.miniforge.sandbox-lifecycle.interface :as lifecycle]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} read-view [target version]
  (let [[path query] (str/split target #"\?" 2)
        token (when query (second (re-matches #"\Acursor=([A-Za-z0-9_-]{1,256})\z" query)))
        snapshot (re-matches #"/v1/(?:environments/[a-zA-Z0-9_-]{1,256}|operations/[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12})(/events)?" path)
        listing (#{"/v1/capabilities" "/v1/definitions" "/v1/environments"} path)]
    (cond
      (not (or snapshot listing)) 404
      (and query (not (and token (or (= path "/v1/environments") (second snapshot))))) 400
      (and (or snapshot version) (not= "1.0" version)) 406
      :else {:read (cond-> {:path path} version (assoc :version version) token (assoc :cursor token))})))

(defn- ^{:stratum 0} mutation [limit bytes {:request/keys [target content-type idempotency-key]}]
  (if (and content-type (re-matches #"(?i)application/json(?:[ \t]*;[ \t]*charset=(?:utf-8|\"utf-8\"))?" content-type))
    (let [result (lifecycle/decode-mutation target [idempotency-key] limit bytes)]
      (if (anomaly/anomaly? result) 400 {:mutation result}))
    415))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} receive
  "Use a trusted verifier. Route only after authentication, and never pass
   the proof, credentials or raw header values to the operation layer."
  [verify limit input]
  (if-let [{:keys [proof body version]} (request/capture limit input)]
    (let [verified (verify proof)
          {:request/keys [method target idempotency-key content-type] :as observed} (:material/request proof)]
      (if (and (map? verified) (not (record? verified)) (not (sorted? verified))
               (= verified {:principal (:material/principal-id proof)}))
        (let [result (cond
                       (= "POST" method) (mutation limit body observed)
                       (or idempotency-key content-type (pos? (alength ^bytes body))) 400
                       :else (read-view target version))]
          (if (map? result) (assoc result :principal (:material/principal-id proof)) result))
        401))
    401))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} read-local
  "Bind a request to the enrolled operator. Supply the trusted identity,
   protected credential path and deployed byte limit. The result is an
   internal request or an HTTP refusal status. Recheck current scope and
   session before delivery or dispatch. Never use this as a login grant."
  [owner path limit input]
  (let [verify (fn [proof]
                 (let [who (identity/authenticate-local owner path proof)]
                   (when (and (not (anomaly/anomaly? who)) (= owner who))
                     {:principal (get-in who [:identity/principal :principal/id])})))
        result (receive verify limit input)]
    (if (map? result)
      (assoc result :caller (:identity/caller owner) :tenant (get-in owner [:identity/tenant :tenant/id]))
      result)))
