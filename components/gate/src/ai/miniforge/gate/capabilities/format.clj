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
(ns ai.miniforge.gate.capabilities.format
  "The :format capability: a pure format-drift check against an injected
   `:format-check-fn` or the artifact's expected formatted content."
  (:require
   [ai.miniforge.gate.capabilities.violation :as violation]
   [ai.miniforge.gate.messages :as messages]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} artifact-content
  [artifact]
  (cond
    (contains? artifact :artifact/content) (get artifact :artifact/content)
    (contains? artifact :content)          (get artifact :content)
    :else                                  ""))

(defn- ^{:stratum 0} expected-formatted-content
  [artifact]
  (or (get artifact :artifact/formatted-content)
      (get artifact :formatted-content)))

(defn- ^{:stratum 0} format-drift-violation
  [artifact message]
  {:type          :capability
   :capability    :format
   :artifact-path (or (:artifact/path artifact) (:path artifact))
   :message       message})

(defn- ^{:stratum 0} injected-format-result
  [artifact context]
  (when-let [check-fn (:format-check-fn context)]
    (check-fn artifact context)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} artifact-format-result
  [artifact]
  (when-let [formatted (expected-formatted-content artifact)]
    {:passed? (= formatted (artifact-content artifact))
     :errors  [{:message (messages/t :format/not-formatted)}]}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} check-format
  "Format capability — performs a pure formatting check.

   The existing :format gate repairs via LSP and intentionally reports pass for
   check-only mode. Policy enforcement needs a check that cannot silently pass,
   so this capability accepts either an injected pure `:format-check-fn` in the
   context or an artifact-provided `:artifact/formatted-content` expectation.
   Without either, the capability returns a violation naming the missing check
   contract."
  [artifact context]
  (let [result (or (injected-format-result artifact context)
                   (artifact-format-result artifact))]
    (if result
      (violation/gate-result->violation :format result artifact)
      (format-drift-violation artifact (messages/t :capability/format-check-missing)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (check-format {:artifact/content "a" :artifact/formatted-content "a"} {})
  :leave-this-here)
