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
(ns ai.miniforge.phase.guidance.catalog
  "The approved implementer contract is separate from both the live pack
   and the words offered to the formatter."
  (:require [ai.miniforge.content-hash.interface :as hash]
            [ai.miniforge.policy-pack.interface :as policy]
            [clojure.string :as str]
            [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private Digest [:re #"\A[0-9a-f]{64}\z"])

(def ^{:stratum 0} ^:private ClauseId [:re #"\A[0-9]{3}\.[a-z0-9-]+\z"])

(defn- ^{:stratum 0} uncertain-path? [path]
  (or (not (string? path)) (str/blank? path)
      (not= path (str/trim path))
      (re-find #"[?*{\[\\]|^/|//|/$|(?:^|/)\.{1,2}(?:/|$)|^[A-Za-z]:/" path)
      (not (re-find #"\.[^/]+$" path))))

(defn- ^{:stratum 0} source-error [rules {:keys [sources]}]
  (cond
    (empty? rules) :missing-rule
    (next rules) :ambiguous-rule
    (not (contains? sources (hash/content-hash (first rules)))) :stale-rule))

(defn- ^{:stratum 0} enabled-entry? [disabled [_ entry]]
  (not (contains? disabled (:pack entry))))

(defn- ^{:stratum 0} all-pins [entries]
  (mapcat :pins (vals entries)))

(defn- ^{:stratum 0} guidance-scope [rule]
  ;; 210 covers tests as well as source. Keep its enforcement globs intact.
  (let [clojure-files ["**/*.clj" "**/*.cljc"]
        globs (get-in rule [:rule/applies-to :file-globs])]
    (if (and (= :std/clojure (:rule/id rule)) (seq globs))
      (update-in rule [:rule/applies-to :file-globs] into clojure-files)
      rule)))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private Manifest
  [:map-of {:min 1} keyword?
   [:map {:closed true}
    [:pack [:string {:min 1}]]
    [:sources [:set {:min 1} Digest]]
    [:pins [:map-of {:min 1} ClauseId Digest]]]])

(def ^{:stratum 1} ^:private Instructions
  [:map-of {:min 1} ClauseId [:re #"(?U)\A\S(?:.*\S)?\z"]])

(defn- ^{:stratum 1} source-problem [by-id [id entry]]
  (when-let [cause (source-error (by-id id) entry)]
    [id cause]))

(defn- ^{:stratum 1} applicable-ids [rules {:keys [artifact] :as context}]
  (let [paths (:artifact/paths artifact)
        broad? (or (not (sequential? paths)) (empty? paths) (some uncertain-path? paths))
        scoped (mapv guidance-scope rules)
        candidates (if broad? scoped (policy/filter-applicable-rules scoped context))]
    (into #{} (map :rule/id) candidates)))

(defn- ^{:stratum 1} valid-index? [manifest texts]
  (let [ids (map first (all-pins manifest))]
    (and (= (count ids) (count texts))
         (= (set ids) (set (keys texts))))))

(defn- ^{:stratum 1} selection [active sources context texts ids]
  (let [pins (into {} (all-pins (select-keys active ids)))
        instructions (select-keys texts (keys pins))
        scope (hash/content-hash context)
        revision (hash/content-hash [active sources])]
    {:pins pins :instructions instructions :scope scope :revision revision}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} read-catalog
  "Check the two EDN maps once at load time. Report the offending key paths."
  [manifest texts]
  (let [bad-source (m/explain Manifest manifest)
        bad-text (m/explain Instructions texts)
        errors (concat (:errors bad-source) (:errors bad-text))
        paths (mapv :in errors)]
    (cond
      (seq paths) {:refusal :invalid-catalog :paths paths}
      (not (valid-index? manifest texts)) {:refusal :invalid-index}
      :else {:manifest manifest :texts texts})))

(defn ^{:stratum 2} resolve-clauses
  "Select from reviewed sources only. Unknown scope reserves every enrolled
   instruction. A disabled pack contributes no obligations."
  [{:keys [manifest texts refusal] :as catalog} rules disabled context]
  (let [active (into {} (filter (partial enabled-entry? disabled)) manifest)
        by-id (select-keys (group-by :rule/id rules) (keys active))
        problems (into {} (keep (partial source-problem by-id)) active)
        ids (when (empty? problems) (applicable-ids (mapv first (vals by-id)) context))]
    (cond
      refusal catalog
      (seq problems) {:refusal :invalid-source :problems problems}
      :else (selection active by-id context texts ids))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (read-catalog {} {}))
