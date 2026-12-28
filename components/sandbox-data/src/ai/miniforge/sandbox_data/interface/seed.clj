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
(ns ai.miniforge.sandbox-data.interface.seed
  "API surface class 1. One conditional baseline delivery and independent reconciliation."
  (:require
   [ai.miniforge.sandbox-data.delivery :as delivery]
   [ai.miniforge.sandbox-data.seeding :as seeding]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} deliver!
  "Hold the service fence. Supply a new pinned ledger, confirmed ticket,
   revalidated plan and trusted submit! bound to the active lease. Check
   current authority and deadline in authorized? and at handoff. On any
   failure withhold access and reconcile. Never replay the write."
  [ports ticket plan submit!]
  (delivery/invoke! ports ticket plan :seed submit! seeding/deliver!))

(defn ^{:stratum 0} reconcile!
  "Under the same fence confirm the original claim through a fresh,
   authorized application read on that lease. No writes or access grants."
  [ports ticket plan read!]
  (delivery/invoke! ports ticket plan :read read! seeding/reconcile!))
