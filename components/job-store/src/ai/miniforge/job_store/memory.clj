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
(ns ai.miniforge.job-store.memory
  "The job store in one atom, for tests and fakes: each operation is one
   compare-and-set of the whole state, so no write is ever half done."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-run.interface :as job-run]
   [ai.miniforge.job-store.history :as history]
   [ai.miniforge.job-store.interface.protocol :as protocol]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} created
  "`[state' result]` for admitting `submission` as `admitted`."
  [state admitted {:submission/keys [scope idempotency-key request-digest] :as submission}]
  (let [claim-key [scope idempotency-key]
        claim (get-in state [:claims claim-key] submission)
        run-id (get-in claim [:submission/admission :run/id])
        stored (get-in state [:runs run-id])
        refused (or (history/claim-refusal claim request-digest)
                    (when (and stored (not= claim-key (:job-store/claim stored))) (history/taken run-id)))]
    (cond
      refused [state refused]
      stored [state {:job-store/run (:job-store/run stored) :job-store/created? false}]
      :else [(reduce #(update-in %1 [:scopes %2] (fnil conj []) run-id)
                     (-> state
                         (assoc-in [:claims claim-key] claim)
                         (assoc-in [:runs run-id] {:job-store/claim claim-key :job-store/scope scope
                                                   :job-store/run admitted :job-store/events []}))
                     (history/prefixes scope))
             {:job-store/run admitted :job-store/created? true}])))

(defn- ^{:stratum 0} appended
  "`[state' result]` for appending `event` to the run at `revision`."
  [state run-id revision event]
  (let [{:job-store/keys [run] :as stored} (get-in state [:runs run-id])
        next-run (or (when-not stored (history/not-found run-id))
                     (history/unless-at run revision)
                     (job-run/transition run event))]
    (if (anomaly/anomaly? next-run)
      [state next-run]
      [(update-in state [:runs run-id] #(-> % (assoc :job-store/run next-run) (update :job-store/events conj event)))
       {:job-store/run next-run}])))

(defn- ^{:stratum 0} swapped!
  "The result of `(f state & args)`, its new state set by compare-and-set."
  [state f & args]
  (loop []
    (let [before @state
          [after result] (apply f before args)]
      (if (or (identical? before after) (compare-and-set! state before after))
        result
        (recur)))))

;------------------------------------------------------------------------------ Layer 1

(defrecord ^{:stratum 1} MemoryJobStore [state]
  protocol/JobStore
  (create-run! [_ submission]
    (anomaly/let-ok [admitted (job-run/admit (:submission/admission submission))]
      (swapped! state created admitted submission)))
  (read-run [_ run-id]
    (if-let [stored (get-in @state [:runs run-id])]
      (select-keys stored [:job-store/run :job-store/scope])
      (history/not-found run-id)))
  (list-runs [_ scope]
    (let [now @state]
      (mapv #(get-in now [:runs % :job-store/run]) (get-in now [:scopes scope] []))))
  (append-event! [_ run-id revision event]
    (swapped! state appended run-id revision event))
  (run-history [_ run-id]
    (if-let [{:job-store/keys [run events]} (get-in @state [:runs run-id])]
      (history/verified run events)
      (history/not-found run-id)))
  (uncommitted-events [_ run-id]
    (if (get-in @state [:runs run-id]) [] (history/not-found run-id))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} create
  []
  (->MemoryJobStore (atom {})))
