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
(ns ai.miniforge.model-gateway.messages
  "The model gateway's message catalogs: `t` for text the capsule's agent
   reads, `system` for text only the operator sees."
  (:require
   [ai.miniforge.messages.interface :as messages]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} t
  "Look up a user-locale gateway message by key, with optional params."
  (messages/create-translator "config/model-gateway/messages/en-US.edn"
                              :model-gateway/messages))

(def ^{:stratum 0} system
  "Look up a system-locale gateway message by key, with optional params."
  (messages/create-translator "config/model-gateway/messages/system.edn"
                              :model-gateway/system))
