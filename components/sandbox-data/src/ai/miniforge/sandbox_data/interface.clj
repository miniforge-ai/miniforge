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
(ns ai.miniforge.sandbox-data.interface
  "Reproducible logical rows for the fictional orders example."
  (:require
   [ai.miniforge.sandbox-data.dataset :as dataset]
   [ai.miniforge.sandbox-data.orders :as orders]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} orders-catalog
  "Return fresh canonical data entries to combine with the trusted service catalog."
  []
  (orders/catalog))

(defn ^{:stratum 0} orders-baseline
  "Rebuild the approved recipe from the built-in catalog. The caller must
   revalidate the whole plan and separately authorize seeding or reset.
   The empty profile uses the schema from the pinned service artifact."
  [resolved-plan]
  (if (dataset/valid-plan? resolved-plan)
    (dataset/baseline resolved-plan)
    (dataset/invalid)))
