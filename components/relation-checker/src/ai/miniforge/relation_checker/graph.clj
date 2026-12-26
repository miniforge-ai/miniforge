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

(defn- ^{:stratum 0} role-error [sets width [pin {:keys [kind includes allow own deny]}]]
  (cond
    (> (count includes) width) {:reason :limit :limit :fan-out :pin pin}
    (not-every? #(set/subset? % (get schema/actions kind)) [allow own deny]) {:reason :invalid-action :pin pin}
    :else (some (fn [ref]
                  (cond
                    (not (contains? sets ref)) {:reason :missing-pin :pin ref :included-by pin}
                    (not= kind (:kind (sets ref))) {:reason :incompatible-kind :pin ref :included-by pin}))
                includes)))

(defn- ^{:stratum 0} binding-error [sets index {:keys [project object set]}]
  (cond
    (not (contains? sets set)) {:reason :missing-pin :pin set :binding-index index}
    (and (= :sandbox/project (:kind (sets set))) object (not= project object))
    {:reason :invalid-binding :pin set :binding-index index}))

(defn- ^{:stratum 0} widened [[pin {:keys [allow own]}]]
  (when (seq (set/intersection allow own))
    {:reason :creator-widening :pin pin}))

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
        (empty? pending) (or (some widened resolved) {:resolved resolved})
        (zero? levels) {:reason :limit :limit :depth}
        (> cost budget) {:reason :limit :limit :work}
        (empty? ready) {:reason :cycle :blocked-pin (key (first pending))}
        :else (recur (apply dissoc pending (map key ready))
                     (into resolved (map (fn [[pin role]] [pin (resolve-one resolved role)])) ready)
                     (dec levels) (- budget cost))))))

(defn- ^{:stratum 1} group-error [sets width index bindings]
  (when-let [failure (cond
                       (> (count bindings) width) {:reason :limit :limit :fan-out}
                       (not= (count bindings) (count (set bindings))) {:reason :duplicate-binding}
                       :else (first (keep-indexed (partial binding-error sets) bindings)))]
    (assoc failure :group-index index)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} resolve-sets [{:keys [sets limits bindings]}]
  (let [groups (vals bindings)
        cost (reduce + 0 (map count groups))
        width (:fan-out limits)]
    (or (when (> (+ (count sets) cost) (:work limits)) {:reason :limit :limit :work})
        (some (partial role-error sets width) sets)
        (first (keep-indexed (partial group-error sets width) groups))
        (expand sets (update limits :work - cost)))))
