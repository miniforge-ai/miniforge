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
(ns ai.miniforge.model-gateway.limits
  "Bounds the gateway's configuration must stay within, defined once for
   the gateway, which checks its config against them, and for the host,
   which refuses a declaration past them before it builds anything
   (N11-delta-2 §5.8.1, §5.8.4).")

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} max-drain-ms
  "The longest `:drain-ms` a gateway takes: Integer/MAX_VALUE milliseconds,
   about 24.8 days. A technical ceiling, with no meaning for a backend:
   under it the runtime's stop grace in whole seconds stays a 32-bit
   count, and the drain's deadline in nanoseconds stays a long."
  (long Integer/MAX_VALUE))
