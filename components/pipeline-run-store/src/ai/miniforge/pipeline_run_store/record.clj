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
(ns ai.miniforge.pipeline-run-store.record
  "One run's state on disk: read whole and checked, and replaced only by
   its successor. Both directions refuse a state that does not match the
   schema, so nothing goes on from a state this code would misread."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface.protocol :as ledger]
   [ai.miniforge.pipeline-run-store.refusal :refer [explained refusal]]
   [ai.miniforge.pipeline-run-store.schema :as schema]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} stored
  "{:state :revision} of run `run-id` in ledger `runs`, :state nil when it
   has none; or an anomaly when what it has cannot be read, is not a run's
   state, or was written in another format."
  [runs run-id]
  (anomaly/let-ok [found (explained :record/unreadable {:run run-id} (ledger/read-entry runs [run-id]))]
    (let [{:ledger/keys [entry revision]} found
          version  (:run/state-version entry)
          absent?  (and (nil? entry) (nil? revision))]
      (cond
        (or absent? (schema/valid-state? entry))
        {:state entry :revision revision}

        (and version (not= schema/state-version version))
        (refusal :unsupported :record/other-version
                 {:run run-id :version version :supported schema/state-version})

        :else
        (refusal :unavailable :record/not-a-state {:run run-id})))))

(defn ^{:stratum 0} write!
  "Store `state` as the successor of `revision`, and return {:state
   :revision} once it is on disk. Returns an anomaly, and writes nothing,
   when `state` does not match the schema, or when `revision` is no longer
   the last: another owner has written since."
  [runs run-id revision state]
  (if (schema/valid-state? state)
    (let [written (ledger/write-entry! runs [run-id] revision state)]
      (cond
        (not (anomaly/anomaly? written))    {:state state :revision (:ledger/revision written)}
        (= :conflict (:anomaly/type written)) (refusal :conflict :record/owner-replaced {:run run-id})
        :else                               (explained :record/not-written {:run run-id} written)))
    (refusal :invalid-input :record/not-a-state {:run run-id})))

(comment
  (schema/valid-state? {}))
