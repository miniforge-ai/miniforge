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
(ns ai.miniforge.artifact.interface.protocols.artifact-store
  "Public protocol for artifact persistence and retrieval.

   This is an extensibility point - users can implement custom artifact stores
   to persist artifacts to different backends (databases, file systems, cloud storage, etc.).")

;------------------------------------------------------------------------------ Layer 0

(defprotocol ^{:stratum 0} ArtifactStore
  "Miniforge's mutable artifacts. An adapter may store a change after it
   returns: `close` says whether all of them were stored."

  (save [this artifact]
    "Store `artifact` under its `:artifact/id` and return the id. It
     replaces the one stored there, except for its links: the parents and
     children already stored are kept, and its own are added to them.")

  (load-artifact [this id]
    "The artifact stored under `id`, or nil when there is none. It equals
     the one saved but for its links: each is listed once, in no promised
     order, and a field without any may be missing.")

  (query [this criteria]
    "A vector of the stored artifacts whose `:artifact/id`,
     `:artifact/type` and `:artifact/version` equal those that `criteria`
     names. An empty map names none, so it finds them all.")

  (link [this parent-id child-id]
    "Add `child-id` to the parent's children and `parent-id` to the child's
     parents, and return true. Linking the two again changes nothing.
     Returns false, and changes nothing, when either is not stored or they
     are the same.")

  (close [this]
    "Finish storing the saves and links made so far, and release the store.
     Returns true when a store opened next has them all, and false when it
     may not."))
