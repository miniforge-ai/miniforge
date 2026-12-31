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
(ns ai.miniforge.agent.meta.context-cycle
  "Meta-loop cycles over the metrics a meta-loop context accumulates in its
   own :metrics-store.

   Layer 0: run-cycle-from-context!"
  (:require
   [ai.miniforge.agent.meta.loop :as meta-loop]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} run-cycle-from-context!
  "Run one meta-loop cycle using the accumulated metrics in `ctx`."
  [ctx & [training-examples]]
  ;; Timeouts leave the runner's future alive. Serialize snapshots of the
  ;; same store, while allowing producers to keep appending via swap!.
  (let [store (:metrics-store ctx)]
    (when-not (Thread/holdsLock store)
      (locking store
        (meta-loop/run-meta-loop-cycle!
         (assoc ctx :metrics @store :pending-store store :training-examples training-examples))))))

(comment ::context-cycle)
