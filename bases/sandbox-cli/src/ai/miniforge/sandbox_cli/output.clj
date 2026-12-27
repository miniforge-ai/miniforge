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
(ns ai.miniforge.sandbox-cli.output
  "API surface class 2. Render one already validated, authorized client result.
   Never pass transport responses, credential material or raw errors here."
  (:require
   [ai.miniforge.sandbox-cli.locale :as locale]
   [cheshire.core :as json]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} exits
  {:input 1 :resync 1 :failed 1 :uncertain 1 :unavailable 1 :conflict 1 :invalid 2 :configuration 3
   :unauthenticated 4 :refused 4 :missing 5 :interrupted 130})

(defn- ^{:stratum 0} document [status data]
  {:exit status :stdout (str (json/generate-string data) "\n")})

(defn- ^{:stratum 0} public-value? [value]
  (and (map? value)
       (every? (fn [v]
                 (cond
                   (map? v) (and (not (record? v)) (every? string? (keys v)))
                   (vector? v) true
                   :else (or (nil? v) (string? v) (boolean? v) (int? v) (decimal? v)
                             (and (float? v) (Double/isFinite (double v))))))
               (tree-seq coll? #(if (map? %) (vals %) %) value))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} failure [translate code {:keys [operation-id cursor position]}]
  (let [known (if (contains? exits code) code :uncertain)
        details (when (and (uuid? operation-id) (#{:failed :uncertain :conflict :resync} code))
                  (cond-> {:operationId (str operation-id)}
                    (and (#{:failed :uncertain} code)
                         (string? cursor) (re-matches #"[A-Za-z0-9_-]{1,256}" cursor)
                         (nat-int? position) (<= position 9007199254740991))
                    (assoc :cursor cursor :position position)))]
    (document (exits known)
              {:error (cond-> {:code (name known) :message (translate known)}
                        details (assoc :details details))})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} render
  ([result] (render (locale/translator nil nil) result))
  ([translate result]
   (let [{:keys [outcome value] :as reply}
         (when (and (map? result) (not (record? result)) (not (sorted? result))) result)]
     (if (and (#{:accepted :pending :verified :read} outcome) (public-value? value))
       (document 0 {:outcome (name outcome) :result value})
       (failure translate outcome reply)))))

(comment (render {:outcome :missing}))
