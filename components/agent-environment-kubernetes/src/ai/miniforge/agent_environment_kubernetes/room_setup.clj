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
(ns ai.miniforge.agent-environment-kubernetes.room-setup
  "Create a keyed namespace's room resources, before its workload exists."
  (:require
   [ai.miniforge.agent-environment-kubernetes.cluster :as cluster]
   [ai.miniforge.agent-environment-kubernetes.room :as room]
   [ai.miniforge.agent-environment-kubernetes.step :as step]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} bootstrap!
  "Create each of `room/resources` for `target` through `run`, in order. Stop
   at the first failed or uncertain create, retaining each step for cleanup."
  [settings run target]
  (loop [[[tag manifest] & more] (room/resources settings target) steps []]
    (let [result (cluster/create! run manifest)
          attempted (conj steps (step/named tag (cluster/created-outcome result)))]
      (if (and more (cluster/ok? result)) (recur more attempted) attempted))))

(comment
  ;; A runner whose every create exits non-zero: one step, for the room's first resource, and no other create.
  (bootstrap! {} (constantly {:kubectl/exit 1 :kubectl/out "" :kubectl/err ""})
              {:target/namespace "mf-env-room" :target/uid "room-id"})
  :rcf)
