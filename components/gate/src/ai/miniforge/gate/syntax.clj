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
(ns ai.miniforge.gate.syntax
  "Syntax gate: every Clojure-family source the artifact carries must read,
   as `edited-forms/form-spans` reads it."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.gate.edited-forms :as edited-forms]
            [ai.miniforge.gate.messages :as messages]
            [ai.miniforge.gate.registry :as registry]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} clojure-source?
  "True for content with no path or a path `edited-forms/form-file?` names."
  [[path]]
  (or (nil? path) (edited-forms/form-file? path)))

(defn- ^{:stratum 0} read-error
  "The :syntax-error for TEXT, PATH's content (nil for the artifact's own),
   with the reader's message and position; nil when TEXT reads."
  [[path text]]
  (let [result (edited-forms/form-spans text false)]
    (when (anomaly/anomaly? result)
      (let [{:anomaly/keys [ex-message ex-data]} (:anomaly/data result)
            line   (or (:row ex-data) (:line ex-data))
            column (:col ex-data)
            where  (or path (messages/t :syntax/artifact-content))]
        {:type     :syntax-error
         :message  (messages/t :syntax/unreadable
                               {:location (str/join ":" (remove nil? [where line column]))
                                :error    ex-message})
         :location {:file path :line line :column column}}))))

(defn- ^{:stratum 0} artifact-sources
  "[path text] for each text the artifact carries: :content or
   :artifact/content under :artifact/path, and each :code/files entry's
   string :content."
  [artifact]
  (let [content (or (:content artifact) (:artifact/content artifact))]
    (concat (when (some? content)
              [[(:artifact/path artifact) (if (string? content) content (pr-str content))]])
            (for [{:keys [path content]} (:code/files artifact)
                  :when (string? content)]
              [path content]))))

(defn ^{:stratum 0} repair-syntax
  "Attempt to repair syntax errors.

   Currently returns failure - syntax repair requires LLM."
  [artifact errors _ctx]
  {:success? false
   :artifact artifact
   :errors errors
   :message (messages/t :syntax/repair-requires-llm)})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} check-syntax
  "Gate check (see ns docstring): {:passed? true}, or {:passed? false
   :errors [...]} with every source that does not read."
  [artifact _ctx]
  (let [errors (distinct (keep read-error (filter clojure-source? (artifact-sources artifact))))]
    (if (seq errors)
      {:passed? false :errors (vec errors)}
      {:passed? true})))

;------------------------------------------------------------------------------ Layer 2

(defmethod ^{:stratum 2} registry/get-gate :syntax
  [_]
  {:name :syntax
   :description (messages/t :syntax/description)
   :check check-syntax
   :repair repair-syntax})

(registry/register-gate! :syntax)

;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; Valid syntax
  (check-syntax {:content "(defn foo [] 42)"} {})
  ;; => {:passed? true}

  ;; Invalid syntax, with the reader's position
  (check-syntax {:content "(defn foo [] 42"} {})
  ;; => {:passed? false :errors [{:type :syntax-error :location {:file nil :line 1 :column 15} ...}]}

  :leave-this-here)
