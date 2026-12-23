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
(ns ai.miniforge.worker-model-http.response
  "Translate a completed provider result into the native Codex SSE events."
  {:miniforge/runtime :jvm-only}
  (:require
   [ai.miniforge.worker-model-http.json :as json]
   [ai.miniforge.worker-model-http.wire :as wire]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} event [type fields]
  (str "event: " type "\ndata: " (json/encode (assoc fields "type" type)) "\n\n"))

(defn- ^{:stratum 0} output-item? [item]
  (case (get item "type")
    "message" (and (= "assistant" (get item "role")) (vector? (get item "content"))
                   (seq (get item "content"))
                   (every? #(case (get % "type")
                              "output_text" (string? (get % "text"))
                              "refusal" (string? (get % "refusal"))
                              false)
                           (get item "content")))
    ("function_call" "custom_tool_call") (wire/tool-call? item)
    false))

(defn- ^{:stratum 0} measured-usage? [usage]
  (every? nat-int? (map #(get usage %) ["input_tokens" "output_tokens" "total_tokens"])))

(defn ^{:stratum 0} error [status code]
  {:status status
   :headers {"content-type" "application/json" "cache-control" "no-store"}
   :body (json/encode {"error" {"type" code "message" code}})})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} provider-result [body]
  (let [{:strs [id status output usage]} body]
    (when (and (string? id) (not (str/blank? id)))
      (cond-> {:model/provider-id id}
        (and (= "completed" status) (vector? output) (seq output)
             (every? output-item? output) (measured-usage? usage))
        (assoc :model/output (json/encode {"output" output "usage" usage}))))))

(defn ^{:stratum 1} codex-response [provider-id output]
  (let [{:strs [output usage]} (json/decode output)
        result {"id" provider-id "status" "completed" "usage" usage}]
    (when (and (vector? output) (seq output) (every? output-item? output) (measured-usage? usage))
      (if (some #(= "refusal" (get % "type")) (mapcat #(get % "content") output))
        ;; The spend has settled. This CLI cannot consume the refusal item.
        (error 422 "model_provider_refused")
        {:status 200
         :headers {"content-type" "text/event-stream" "cache-control" "no-store"}
         :body (str (event "response.created" {"response" (select-keys result ["id"])})
                    (apply str (map-indexed #(event "response.output_item.done" {"output_index" %1 "item" %2}) output))
                    (event "response.completed" {"response" result}))}))))

(comment (error 403 "model_request_refused"))
