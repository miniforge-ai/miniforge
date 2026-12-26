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
(ns ai.miniforge.relation-checker.decision
  "Evaluate an immutable set of relationships against one authoritative object."
  (:require
   [ai.miniforge.relation-checker.schema :as schema]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} subject-for [snapshot {:principal/keys [id kind]}]
  (if (= :human kind)
    (when-let [person (get-in snapshot [:controllers id])]
      [:tenant person])
    [kind id]))

(defn- ^{:stratum 0} applicable? [{:keys [sets]} target {:keys [project object set]}]
  (and (= project (:project target))
       (or (nil? object) (= object (:id target)))
       (= (:kind target) (get-in sets [set :kind]))))

(defn- ^{:stratum 0} verdict [roles action creator?]
  (cond
    (some #(contains? (:deny %) action) roles) :deny
    (some #(contains? (:allow %) action) roles) :allow
    (and creator? (some #(contains? (:own %) action) roles)) :allow
    :else :deny))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} decide [policy resolved snapshot principal action target]
  (let [actor (subject-for snapshot principal)
        tenant (:tenant snapshot)
        groups (get-in snapshot [:assignments actor])
        bindings (map #(get (:bindings policy) (into [tenant] %)) groups)]
    (cond
      (not= (:revision policy) (:mapping-revision snapshot)) :indeterminate
      (not= tenant (:principal/tenant-id principal)) :deny
      (not= tenant (:tenant target)) :deny
      (and (= :sandbox/project (:kind target)) (not= (:id target) (:project target))) :deny
      (not (contains? (get schema/actions (:kind target)) action)) :deny
      (or (nil? actor) (empty? groups)) :deny
      (some nil? bindings) :indeterminate
      :else (verdict (map #(resolved (:set %)) (filter (partial applicable? policy target) (mapcat identity bindings)))
                     action (= actor (:creator target))))))
