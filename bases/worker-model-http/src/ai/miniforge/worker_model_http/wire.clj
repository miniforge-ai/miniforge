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
(ns ai.miniforge.worker-model-http.wire
  "Allowed text and local-tool values for the pinned Codex wire profile.")

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private tool-types
  {"exec_command" "function" "write_stdin" "function" "apply_patch" "custom"})

(defn ^{:stratum 0} only-keys? [value allowed]
  (and (map? value) (every? allowed (keys value))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} text-part? [type part]
  (and (= type (get part "type")) (string? (get part "text"))
       (if (= "output_text" type)
         (and (only-keys? part #{"type" "text" "annotations" "logprobs"})
              (= [] (get part "annotations")) (contains? #{nil []} (get part "logprobs")))
         (only-keys? part #{"type" "text"}))))

(defn ^{:stratum 1} local-tool? [{:strs [type name description parameters strict format] :as tool}]
  (and (contains? tool-types name) (= type (tool-types name)) (string? description)
       (case type
         "function" (and (only-keys? tool #{"type" "name" "description" "parameters" "strict"})
                         (map? parameters) (boolean? strict))
         "custom" (and (only-keys? tool #{"type" "name" "description" "format"}) (map? format))
         false)))

(defn ^{:stratum 1} tool-call? [{:strs [type name call_id arguments input] :as item}]
  (and (string? call_id)
       (case type
         "function_call" (and (only-keys? item #{"type" "id" "name" "call_id" "arguments" "status"})
                              (= "function" (tool-types name)) (string? arguments))
         "custom_tool_call" (and (only-keys? item #{"type" "id" "name" "call_id" "input" "status"})
                                 (= "custom" (tool-types name)) (string? input))
         false)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} input-item? [{:strs [type role id status content call_id output phase] :as item}]
  (case type
    "message" (and (only-keys? item #{"type" "id" "role" "content" "phase" "status"})
                   (vector? content) (seq content)
                   (if (= "assistant" role)
                     (and (string? id) (re-matches #"msg_[A-Za-z0-9_-]+" id) (= "completed" status)
                          (or (nil? phase) (#{"commentary" "final_answer"} phase))
                          (every? (partial text-part? "output_text") content))
                     (and (#{"developer" "system" "user"} role) (nil? phase) (nil? status)
                          (every? (partial text-part? "input_text") content))))
    ("function_call" "custom_tool_call") (tool-call? item)
    ("function_call_output" "custom_tool_call_output")
    (and (only-keys? item #{"type" "id" "call_id" "output"}) (string? call_id) (string? output))
    false))

(comment ::codex-wire-values)
