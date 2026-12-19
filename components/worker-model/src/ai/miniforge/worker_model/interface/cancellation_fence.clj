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
(ns ai.miniforge.worker-model.interface.cancellation-fence
  "Trusted successor-aware cancellation target selection."
  (:require [ai.miniforge.worker-model.hosted-cancellation-fence :as fence]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} fence!
  "Resolve the exact root job scope/run/attempt and follow its immutable
   successors. Acknowledge a stop fence at its currently attached leaf,
   serialized against any further successor reservation and terminal outcome
   publication. Root includes the control ID and intent hash. Return the
   exact leaf, stop fence and new/replay admission, or an anomaly. Traversal is bounded;
   unattached or unresolved targets are refused. An optional root attachment
   must match the durable index and the placement under its lock."
  ([environment root] (fence! environment root nil))
  ([environment root attachment]
   (fence/resolve! environment root :fence true attachment)))

(defn ^{:stratum 0} read-fence!
  "Read or recover an existing cancellation admission. A durable winning
   outcome may publish its missing stop marker; no fresh stop is admitted.
   Return the exact attachment, nil before active admission, typed non-dispatch
   for confirmed missing index or competing outcome, or an anomaly for uncertainty."
  [environment root]
  (fence/resolve! environment root :read true nil))

(defn ^{:stratum 0} fence-root!
  "Admit cancellation for a single supervised root. Refuse any successor.
   An optional attachment must match the durable root before admission."
  ([environment root] (fence-root! environment root nil))
  ([environment root attachment]
   (fence/resolve! environment root :fence false attachment)))

(defn ^{:stratum 0} read-root-fence!
  "Read or recover the exact single-root cancellation admission. A durable
   winning outcome may publish its missing stop marker without new dispatch.
   Confirmed missing index or competing outcome returns typed non-dispatch."
  [environment root]
  (fence/resolve! environment root :read false nil))

(comment (read-fence! nil {}))
