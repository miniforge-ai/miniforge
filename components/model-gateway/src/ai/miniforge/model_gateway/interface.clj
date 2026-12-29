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
(ns ai.miniforge.model-gateway.interface
  "The model gateway's contract with the host (N11-delta-2 §5.8).

   The gateway runs in its own sidecar under babashka, with only the files
   `program-files` lists on its classpath. The OCI executor copies them
   from its own classpath into the sidecar. Every namespace the program
   loads is therefore either listed here or bundled in babashka."
  (:require
   [ai.miniforge.model-gateway.limits :as limits]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} program-files
  "Classpath paths of the gateway program's files: its sources, the shared
   message loader they use, and its message catalogs."
  ["ai/miniforge/model_gateway/limits.clj"
   "ai/miniforge/model_gateway/main.clj"
   "ai/miniforge/model_gateway/messages.clj"
   "ai/miniforge/model_gateway/redact.clj"
   "ai/miniforge/model_gateway/request.clj"
   "ai/miniforge/model_gateway/response.clj"
   "ai/miniforge/model_gateway/sse.clj"
   "ai/miniforge/model_gateway/http/relay.clj"
   "ai/miniforge/model_gateway/http/server.clj"
   "ai/miniforge/messages/interface.clj"
   "ai/miniforge/messages/core.clj"
   "config/model-gateway/messages/en-US.edn"
   "config/model-gateway/messages/system.edn"])

(def ^{:stratum 0} max-drain-ms
  "The longest `:drain-ms` the gateway takes (`limits/max-drain-ms`), so
   the host refuses a declaration past it before it builds anything."
  limits/max-drain-ms)
