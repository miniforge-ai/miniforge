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
(ns ai.miniforge.relation-checker.graph
  "Resolve a finite registry before it can serve decisions."
  (:require
   [ai.miniforge.relation-checker.schema :as schema]
   [clojure.set :as set]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} compatible? [sets width {:keys [kind includes allow own deny]}]
  (and (<= (count includes) width)
       (every? #(= kind (:kind (get sets %))) includes)
       (every? #(set/subset? % (get schema/actions kind)) [allow own deny])))

(defn- ^{:stratum 0} valid-binding? [sets {:keys [project object set]}]
  (and (contains? sets set)
       (or (not= :sandbox/project (:kind (get sets set))) (nil? object) (= project object))))

(defn- ^{:stratum 0} resolve-one [resolved role]
  (reduce (partial merge-with set/union)
          (select-keys role [:allow :own :deny])
          (map resolved (:includes role))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} expand [sets {:keys [depth work]}]
  ;; Resolve only against the preceding round so map iteration order cannot change the depth.
  (loop [pending sets resolved {} levels depth budget work]
    (let [cost (reduce + (count pending) (map (comp count :includes val) pending))
          ready (filter #(every? resolved (:includes (val %))) pending)]
      (cond
        (empty? pending) resolved
        (or (zero? levels) (> cost budget)) nil
        (empty? ready) nil
        :else (recur (apply dissoc pending (map key ready))
                     (into resolved (map (fn [[pin role]] [pin (resolve-one resolved role)])) ready)
                     (dec levels) (- budget cost))))))

(defn- ^{:stratum 1} valid-group? [sets width bindings]
  (and (<= (count bindings) width)
       (= (count bindings) (count (set bindings)))
       (every? (partial valid-binding? sets) bindings)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} resolve-sets [{:keys [sets limits bindings]}]
  (let [groups (vals bindings)
        cost (reduce + 0 (map count groups))]
    (when (and (<= (+ (count sets) cost) (:work limits))
               (every? (partial compatible? sets (:fan-out limits)) (vals sets))
               (every? (partial valid-group? sets (:fan-out limits)) groups))
      (when-let [resolved (expand sets (update limits :work - cost))]
        (when (every? (fn [{:keys [allow own]}] (empty? (set/intersection allow own))) (vals resolved))
          resolved)))))
