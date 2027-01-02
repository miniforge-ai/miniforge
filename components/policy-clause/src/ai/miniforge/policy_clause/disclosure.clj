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
(ns ai.miniforge.policy-clause.disclosure
  "Ariadne §13.1. Derivation never consumes a transform assertion."
  (:require
   [clojure.set :as set]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.content-hash.interface :as hash]
   [ai.miniforge.policy-clause.messages :as msg])
  (:import [java.time Instant]
           [java.util Date]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} instant [value]
  (if (instance? Date value) (.toInstant ^Date value) value))

(defn ^{:stratum 0} refusal [category subtype]
  (anomaly/sub-anomaly category subtype (msg/t subtype) {}))

(defn- ^{:stratum 0} obligations [term]
  (dissoc term :allowed-operations :allowed-purposes))

(defn- ^{:stratum 0} subsumes? [a b]
  (and (not= a b)
       (set/subset? (:allowed-operations a) (:allowed-operations b))
       (set/subset? (:allowed-purposes a) (:allowed-purposes b))))

(defn- ^{:stratum 0} expired? [^Instant now {:keys [validity]}]
  (let [end (:valid-until validity)]
    (and (some? end) (not (.isBefore now end)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} snapshot [clause]
  (update-in clause [:validity :valid-until] instant))

(defn- ^{:stratum 1} redundant? [groups candidate]
  ;; A later exception could lift the narrower term while leaving the wider one intact.
  (and (= :none (get-in candidate [:relaxation :mode]))
       (some #(subsumes? % candidate) (get groups (obligations candidate)))))

(defn ^{:stratum 1} active-clauses [clauses now]
  (let [expired (group-by (partial expired? now) clauses)
        ended (get expired true)]
    (if (some #(= :deny (get-in % [:validity :on-expiry])) ended)
      (refusal :unauthorized :anomalies.policy-clause/expired)
      (get expired false []))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} normalize [sources]
  (let [clauses (mapcat :policy-clauses sources)
        terms (into #{} (map snapshot) clauses)
        groups (group-by obligations terms)
        necessary (remove (partial redundant? groups) terms)
        ordered (vec (sort-by hash/canonical-edn necessary))
        policy {:policy-clauses ordered}]
    (assoc policy :policy-digest (hash/content-hash policy))))

(comment
  (instant #inst "2099-01-01"))
