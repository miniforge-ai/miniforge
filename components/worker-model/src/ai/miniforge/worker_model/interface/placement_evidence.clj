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
(ns ai.miniforge.worker-model.interface.placement-evidence
  "Read retained hosted attachment evidence through the pinned authority."
  (:require [ai.miniforge.worker-model.placement-evidence :as evidence]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} read-attachment
  "Read one already attached placement by its immutable ID, even after
   settlement. Requires the original environment's authority store. A
   settled marker is acknowledged only after credential withdrawal and
   environment release. Missing or unreadable attachment evidence is an
   anomaly. This read may confirm an exact pending closing or settled
   publication, and does not initiate cleanup."
  evidence/read-attachment)

(comment (read-attachment nil nil))
