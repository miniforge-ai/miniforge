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
(ns ai.miniforge.self-healing.workaround-detector
  "Finds the known workaround for an error. A backend switch is applied. A
   shell command or an environment variable is only ever suggested: it
   changes the host, so the operator runs it."
  (:require
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [ai.miniforge.self-healing.workaround-registry :as registry]))

;------------------------------------------------------------------------------ Layer 0

;; Result predicates
(defn ^{:stratum 0} succeeded?
  "Check if a result map indicates success."
  [result]
  (boolean (:success? result)))

;; Pattern loading with workaround metadata
(def ^{:stratum 0} workaround-patterns
  "Cached workaround patterns from resources: maps with :id, :regex and
   :workaround"
  (let [pattern-files ["backend-setup.edn" "workflow.edn"]]
    (->> pattern-files
         (map #(io/resource (str "error-patterns/" %)))
         (filter some?)
         (map slurp)
         (map edn/read-string)
         (mapcat :patterns)
         (filter :workaround))))

;; Pattern matching
(defn ^{:stratum 0} matches-workaround-pattern?
  "Check if error message matches a workaround pattern.

   Arguments:
     error-msg - String error message
     pattern - Pattern map with :regex

   Returns: Boolean"
  [error-msg pattern]
  (when (and error-msg (:regex pattern))
    (boolean (re-find (re-pattern (:regex pattern)) error-msg))))

;; Workarounds
(defn ^{:stratum 0} suggest-shell-workaround
  "The command of a shell workaround, for the operator to run."
  [workaround]
  {:success? false
   :applied? false
   :message (:description workaround)
   :suggestion (:command workaround)})

(defn ^{:stratum 0} apply-env-var-workaround
  "Apply environment variable workaround.

   Arguments:
     workaround - Map with :env-var

   Returns: Map with :success?, :message"
  [workaround]
  ;; Note: Can't set env vars for parent process, but can suggest
  {:success? false
   :applied? false
   :message (str "Please set environment variable: " (:env-var workaround))
   :suggestion (str "export " (:env-var workaround) "='your-value-here'")})

(defn ^{:stratum 0} apply-backend-switch-workaround
  "Apply backend switch workaround.

   Arguments:
     workaround - Map with :to-backend

   Returns: Map with :success?, :message"
  [workaround]
  {:success? true
   :applied? true
   :message (str "Switching to backend: " (:to-backend workaround))
   :to-backend (:to-backend workaround)})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} apply-workaround
  "Apply or suggest a pattern's workaround, by its type.

   Arguments:
     pattern - Pattern map with :workaround

   Returns: Map with :success?, :message, :applied?"
  [{:keys [workaround]}]
  (case (:type workaround)
    :shell-command (suggest-shell-workaround workaround)
    :env-var (apply-env-var-workaround workaround)
    :backend-switch (apply-backend-switch-workaround workaround)
    {:success? false
     :applied? false
     :message (str "Unknown workaround type: " (:type workaround))}))

(defn ^{:stratum 1} match-error-to-workaround
  "Match error to a workaround pattern.

   Arguments:
     error-result - Map with :message or exception

   Returns: Pattern map with :workaround or nil"
  [error-result]
  (let [error-msg (if (string? error-result)
                    error-result
                    (or (:message error-result)
                        (when (instance? Exception error-result)
                          (ex-message error-result))
                        (str error-result)))]
    (first (filter #(matches-workaround-pattern? error-msg %) workaround-patterns))))

;------------------------------------------------------------------------------ Layer 2

;; High-level API
(defn ^{:stratum 2} detect-and-apply-workaround
  "Detect workaround for error and apply or suggest it.

   Arguments:
     error-result - Error string or exception
     _options - Ignored; the agent executor passes an empty map

   Returns: Map with:
     :workaround-found? - Boolean
     :applied? - Boolean
     :success? - Boolean
     :message - String
     :pattern - Matched pattern (if found)"
  ([error-result]
   (detect-and-apply-workaround error-result {}))
  ([error-result _options]
   (if-let [pattern (match-error-to-workaround error-result)]
     (let [result (apply-workaround pattern)
           pattern-id (:id pattern)]
       ;; Track in registry
       (when pattern-id
         (when-not (registry/get-workaround-by-pattern pattern-id)
           (registry/add-workaround!
            {:error-pattern-id pattern-id
             :description (:description pattern)
             :workaround-type (get-in pattern [:workaround :type])
             :workaround-data (:workaround pattern)}))
         (when (:applied? result)
           (registry/update-workaround-stats! pattern-id (succeeded? result))))

       (merge result
              {:workaround-found? true
               :pattern pattern}))
     {:workaround-found? false
      :applied? false
      :success? false
      :message "No workaround found for this error"})))
