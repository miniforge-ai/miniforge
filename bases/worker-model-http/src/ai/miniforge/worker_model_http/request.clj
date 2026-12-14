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
(ns ai.miniforge.worker-model-http.request
  "The pinned Codex profile may send text and local tool calls over Responses."
  {:miniforge/runtime :jvm-only}
  (:require
   [ai.miniforge.worker-model-http.json :as json]
   [ai.miniforge.worker-model-http.wire :as wire]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private wire-fields
  #{"model" "stream" "input" "instructions" "tools" "tool_choice" "parallel_tool_calls"
    "reasoning" "store" "include" "prompt_cache_key" "client_metadata"})

(defn- ^{:stratum 0} local-notifications? [tool]
  ;; This CLI namespace is for local UI notifications, not an upstream tool.
  (and (= "namespace" (get tool "type")) (= "message_user" (get tool "name"))))

(defn- ^{:stratum 0} normalize-item [item]
  (cond-> (dissoc item "id")
    (= "message" (get item "type"))
    (update "content" #(mapv (fn [part] {"type" "input_text" "text" (get part "text")}) %))))

(defn ^{:stratum 0} credential [header]
  (when (and (string? header) (<= (count header) 8192))
    (second (re-matches #"(?i)Bearer ([A-Za-z0-9._~+/-]+=*)" (str/trim header)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} supported? [profile {:strs [model stream input instructions tools tool_choice
                                                parallel_tool_calls reasoning store include] :as body}]
  (and (wire/only-keys? body wire-fields)
       (= (:model/id profile) model)
       (true? stream) (false? store)
       (vector? input) (seq input) (every? wire/input-item? input)
       (or (nil? instructions) (string? instructions))
       (vector? tools) (every? #(or (wire/local-tool? %) (local-notifications? %)) tools)
       (= "auto" tool_choice) (boolean? parallel_tool_calls)
       (or (nil? reasoning)
           (and (wire/only-keys? reasoning #{"effort" "summary"})
                (every? #(or (nil? %) (string? %)) (vals reasoning))))
       (or (nil? include) (= [] include) (= ["reasoning.encrypted_content"] include))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} provider-input
  "Normalize the exact bytes eligible for provider dispatch. Strip local
   IDs and metadata, disable reasoning, and request a buffered
   upstream result so receipt settlement precedes any sandbox output."
  [profile body]
  (when (supported? profile body)
    (-> body
        (dissoc "client_metadata" "prompt_cache_key" "include")
        (assoc "stream" false "store" false "parallel_tool_calls" false
               "reasoning" {"effort" "none"})
        (update "input" #(mapv normalize-item %))
        (update "tools" #(filterv wire/local-tool? %))
        json/encode)))

(comment (provider-input {} {}))
