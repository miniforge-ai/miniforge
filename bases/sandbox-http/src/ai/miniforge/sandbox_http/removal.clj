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
(ns ai.miniforge.sandbox-http.removal
  "API surface class 1. Match independent inventory to the pinned local orders allocation."
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.sandbox-http.response :as response]
   [clojure.string :as str]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} lease? (m/validator env/Lease))

(defn- ^{:stratum 0} status [state counts]
  (when (and (response/plain? counts)
             (= #{:kubernetes :sandboxes :containers :volumes} (set (keys counts)))
             (every? nat-int? (vals counts)))
    (case state
      :present (when (pos? (:kubernetes counts)) :withdrawn)
      :absent (when (every? zero? (vals counts)) :absent)
      nil)))

(defn- ^{:stratum 0} allocation? [uid]
  (when (and (string? uid) (= 73 (count uid)))
    (let [[cluster namespace] (str/split uid #"/" -1)]
      (= uid (str (parse-uuid cluster) "/" (some-> namespace parse-uuid))))))

(defn- ^{:stratum 0} requested? [{:keys [object node workload]} {:keys [target challenge] :as query}]
  (and (response/plain? query) (= #{:target :challenge} (set (keys query))) (uuid? challenge)
       (response/plain? target) (= target object) (uuid? workload)
       (string? node) (<= (count node) 253)
       (every? #(re-matches #"[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?" %) (str/split node #"\." -1))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} target? [{:keys [lease] :as object}]
  (let [ids [:operation :installation :environment :owner]]
    (and (response/plain? object) (= (set (conj ids :lease)) (set (keys object)))
         (every? uuid? (map object ids)) (response/plain? lease) (lease? lease)
         (allocation? (:lease/environment-uid lease))
         (= 1 (:lease/generation lease)) (= (:environment object) (:lease/task-id lease)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} observe!
  "Supply only as the observer for an independently authorized cleanup.
   The trusted reader must confirm the generation, inventory the entire
   namespace and node, and reject partial or stale results. A present
   namespace must match the original UID. Withhold absence while runtime
   records or volumes remain."
  [installation read! query]
  (when (and (response/plain? installation) (response/plain? query) (target? (:object installation)) (requested? installation query))
    (let [{:keys [object workload node]} installation
          result (read! query)
          {:keys [cluster namespace observation inventory namespace-state]} (when (response/plain? result) result)]
      (when (and (uuid? observation) (not= observation (:challenge query))
                 (uuid? cluster) (uuid? namespace)
                 (= (str cluster "/" namespace) (get-in object [:lease :lease/environment-uid]))
                 (= {:query query :workload workload :node node :cluster cluster :namespace namespace
                     :namespace-state namespace-state :observation observation :inventory inventory
                     :execution :withdrawn :preview :withdrawn}
                    result))
        (when-let [verified (status namespace-state inventory)]
          (assoc query :observation observation :status verified))))))

(comment (status :absent {}))
