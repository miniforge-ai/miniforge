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

(defn- ^{:stratum 0} refusal-to-create
  "The conflict for a claim held with another digest, or for a run id
   another claim holds; else nil."
  [claim digest stored claim-key run-id]
  (or (history/claim-refusal claim digest)
      (when (and stored (not= claim-key (:job-store/claim stored))) (history/taken run-id))))

(defn- ^{:stratum 0} with-run
  "`state` holding `claim` under `claim-key`, its run `admitted`, and the run
   listed under each prefix of its scope."
  [state claim-key {:submission/keys [scope request] :as claim} admitted]
  (let [run-id (:run/id admitted)
        stored (cond-> {:job-store/claim claim-key :job-store/scope scope :job-store/run admitted :job-store/events []}
                 request (assoc :job-store/request request))
        held (-> state (assoc-in [:claims claim-key] claim) (assoc-in [:runs run-id] stored))]
    (reduce #(update-in %1 [:scopes %2] (fnil conj []) run-id) held (history/prefixes scope))))

(defn- ^{:stratum 0} advanced
  "The stored run after `event` when it is at `revision`, else the refusal."
  [{:job-store/keys [run] :as stored} run-id revision event]
  (or (when-not stored (history/not-found run-id))
      (history/unless-at run revision)
      (job-run/transition run event)))

(defn- ^{:stratum 0} with-event
  [state run-id next-run event]
  (update-in state [:runs run-id] #(-> % (assoc :job-store/run next-run) (update :job-store/events conj event))))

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

(defn- ^{:stratum 1} created
  "`[state' result]` for admitting `submission` as `admitted`."
  [state admitted {:submission/keys [scope idempotency-key request-digest] :as submission}]
  (let [claim-key [scope idempotency-key]
        claim (get-in state [:claims claim-key] submission)
        run-id (get-in claim [:submission/admission :run/id])
        stored (get-in state [:runs run-id])
        refused (refusal-to-create claim request-digest stored claim-key run-id)]
    (cond
      refused [state refused]
      stored [state {:job-store/run (:job-store/run stored) :job-store/created? false}]
      :else [(with-run state claim-key claim admitted) {:job-store/run admitted :job-store/created? true}])))

(defn- ^{:stratum 1} appended
  "`[state' result]` for appending `event` to the run at `revision`."
  [state run-id revision event]
  (let [next-run (advanced (get-in state [:runs run-id]) run-id revision event)]
    (if (anomaly/anomaly? next-run)
      [state next-run]
      [(with-event state run-id next-run event) {:job-store/run next-run}])))

;------------------------------------------------------------------------------ Layer 2

(defrecord ^{:stratum 2} MemoryJobStore [state]
  protocol/JobStore
  (create-run! [_ submission]
    (anomaly/let-ok [admitted (job-run/admit (:submission/admission submission))]
      (swapped! state created admitted submission)))
  (read-run [_ run-id]
    (if-let [stored (get-in @state [:runs run-id])]
      (select-keys stored [:job-store/run :job-store/scope :job-store/request])
      (history/not-found run-id)))
  (list-runs [_ scope]
    (let [now @state]
      (history/oldest-first (map #(get-in now [:runs % :job-store/run]) (get-in now [:scopes scope] [])))))
  (append-event! [_ run-id revision event]
    (swapped! state appended run-id revision event))
  (run-history [_ run-id]
    (if-let [{:job-store/keys [run events]} (get-in @state [:runs run-id])]
      (history/verified run events)
      (history/not-found run-id)))
  (uncommitted-events [_ run-id]
    (if (get-in @state [:runs run-id]) [] (history/not-found run-id)))
  protocol/AdmissionLookup
  (admitted-run [_ scope idempotency-key request-digest]
    (let [snapshot @state
          k [scope idempotency-key]
          claim (get-in snapshot [:claims k])
          row (get-in snapshot [:runs (get-in claim [:submission/admission :run/id])])]
      (when (= k (:job-store/claim row))
        (or (history/claim-refusal claim request-digest)
            {:job-store/run (:job-store/run row) :job-store/created? false})))))
