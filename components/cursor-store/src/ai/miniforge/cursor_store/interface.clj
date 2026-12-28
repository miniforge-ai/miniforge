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
(ns ai.miniforge.cursor-store.interface
  "Public API for file-based cursor persistence.

   Cursors are stored as EDN at:
     <pipeline-dir>/.cursors/<pipeline-filename>

   The on-disk map is keyed by [stage-name schema-name] — the only
   identity of a stage that a cursor entry carries and that depends on
   the pipeline alone (see `store/normalize-for-storage`).

   That key is this store's own; nothing downstream reads it directly.
   `pipeline-runner`'s prior-cursor resolves a stage's cursor by the
   `:stage/id` it was scheduled with, so a caller translates between
   the two — `etl.cursors/by-stage-id` is the one that does today."
  (:require [ai.miniforge.cursor-store.store :as store]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} save-cursors
  "Persist connector cursors after a pipeline run.
   logger         — logger instance (or nil)
   pipeline-path  — path to the pipeline EDN file (cursor path is derived from it)
   cursor-map     — {stage-uuid → cursor-entry} as returned in :pipeline-run/connector-cursors
   Returns schema/success with :cursors — the full persisted map, this
   run's entries merged over what was already on disk, so it includes
   stages that reported no cursor this run — or schema/failure."
  [logger pipeline-path cursor-map]
  (store/save-cursors logger pipeline-path cursor-map))

(defn ^{:stratum 0} load-cursors
  "Load persisted cursors for a pipeline.
   logger         — logger instance (or nil)
   pipeline-path  — path to the pipeline EDN file
   Returns schema/success with :cursors key ({[stage-name schema-name] → cursor-entry}).
   Returns schema/success with empty map on first run (no file yet).
   Returns schema/failure when a file that does exist cannot be read —
   a parse error, but equally a permissions or other I/O failure."
  [logger pipeline-path]
  (store/load-cursors logger pipeline-path))
