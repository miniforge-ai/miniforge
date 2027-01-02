;; Title: Miniforge.ai
;; Subtitle: LLM message catalog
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
(ns ai.miniforge.llm.messages
  "Message catalog for the LLM component."
  (:require [ai.miniforge.messages.interface :as messages]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} t
  "Look up an LLM message by key, with optional param substitution."
  (messages/create-translator "config/llm/messages/en-US.edn" :llm/messages))

(def ^{:stratum 0} system
  "Translate a diagnostic for the host without exposing model input."
  (messages/create-translator "config/llm/messages/system.edn" :llm/system))

(comment
  (system :anomaly/ineligible-destination {:reason :stale}))
