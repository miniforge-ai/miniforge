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
(ns ai.miniforge.identity-federation.evidence
  "Check all enrolled sources, including those which may supply denials."
  (:require
   [ai.miniforge.runtime-signing.interface :as signing]
   [clojure.set :as set]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} source-id [{{:keys [issuer subject]} :claims}]
  [issuer subject])

(defn- ^{:stratum 0} verify-source
  [tenant now {:keys [custody audience allowed max-age require-current? require-elevation?]}
   {:keys [confirmed-at watermark]} {:keys [claims signature]}]
  (let [{:keys [issued expires elevated-until revision groups]} claims
        end (min expires (or elevated-until expires) (+' issued max-age))]
    (when (and (= tenant (:tenant claims)) (= audience (:audience claims))
               (= watermark revision) (<= issued confirmed-at now) (< now end)
               (or (not require-current?) (= now confirmed-at))
               (or (not require-elevation?) (some? elevated-until))
               (set/subset? groups allowed)
               (signing/signed? custody [:sandbox/assignment-v1 claims] signature))
      {:revision revision :watermark watermark :issued issued :expires end
       :confirmed-at confirmed-at :complete? true :groups groups})))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} verify-all [config observation assertions]
  (let [expected (:sources config)
        actual (into {} (map (juxt source-id identity)) assertions)
        tenant (get-in config [:identity :identity/tenant :tenant/id])]
    (when (and (= (count assertions) (count actual))
               (= (set (keys expected)) (set (keys actual)) (set (keys (:sources observation)))))
      (let [basis (into {} (map (fn [[id trust]]
                                  [id (verify-source tenant (:now observation) trust
                                                     (get-in observation [:sources id]) (actual id))]))
                        expected)]
        (when (every? some? (vals basis)) basis)))))
