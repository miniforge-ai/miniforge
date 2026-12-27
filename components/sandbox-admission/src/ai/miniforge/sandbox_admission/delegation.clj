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
(ns ai.miniforge.sandbox-admission.delegation
  "One standalone execution under a verified, current lending decision.
   No provision grants or subdelegation."
  (:require [ai.miniforge.sandbox-admission.intent :as intent])
  (:import (java.time Instant)))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} current? [child now]
  (and (not (.isBefore ^Instant now (:issued child)))
       (.isBefore ^Instant now (:expires child))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} contained? [root child now]
  (and (not (.isBefore ^Instant (:issued child) (:issued root)))
       (current? child now)
       (not (.isAfter ^Instant (:expires child) (:expires root)))
       (= 1 (get-in child [:units :slots]) (get-in child [:units :count]))
       (<= (get-in child [:units :microusd]) (get-in root [:units :microusd]))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} allocation [context root child now]
  (let [{:keys [owner recipient order scope]} context]
    (when (and (= (:id root) (:parent child)) (not= (:id root) (:id child))
               (= owner (:holder root)) (= recipient (:holder child))
               (not= (:principal owner) (:principal recipient))
               (not= (:session owner) (:session recipient))
               (= scope (:scope root) (:scope child)) (= order (:order child))
               (contained? root child now))
      (let [pool (assoc (select-keys scope [:tenant :project]) :root (:id root) :units (:units root))]
        {:pool pool
         :claim (assoc pool :grant (:id child) :operation (:operation order)
                       :principal (:principal recipient) :session (:session recipient)
                       :units (:units child) :intent (intent/fingerprint :delegated-exec [root child]))}))))
