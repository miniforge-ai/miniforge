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
(ns ai.miniforge.job-store.ledger
  "The job store on a `LedgerStore`, one fact per key, each written by
   compare-and-set: a submission's claim, each scope's run ids, the run,
   and each event under the history hash it leads to. A create writes the
   claim, then the scope lists, then the run; an append writes its event,
   then the run. The run's write is the commit point: a listed id with no
   run is not listed, and an event on no path back from the run's history
   hash was never committed."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-run.interface :as job-run]
   [ai.miniforge.job-store.history :as history]
   [ai.miniforge.job-store.interface.protocol :as protocol]
   [ai.miniforge.job-store.ledger.entries :as e]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} listed-everywhere!
  "List `run-id` under each prefix of `scope`: nil, or the first refusal."
  [store scope run-id]
  (loop [[prefix & more] (history/prefixes scope)]
    (when prefix
      (let [result (e/listed! store prefix run-id)]
        (if (anomaly/anomaly? result) result (recur more))))))

(defn- ^{:stratum 0} run-entry
  [claim-key {:submission/keys [request-digest scope request]} run]
  (cond-> {:job-store/claim claim-key :job-store/request-digest request-digest
           :job-store/scope scope :job-store/run run}
    request (assoc :job-store/request request)))

(defn- ^{:stratum 0} kept-result
  "The create's result from the run entry `[stored written?]`: the run when
   it was written for `claim-key` and request `digest`, which name its scope,
   key and submission; else `run-id-taken`, so a create never returns
   another submission's run."
  [[stored written?] claim-key digest run-id]
  (if (= [claim-key digest] [(:job-store/claim stored) (:job-store/request-digest stored)])
    {:job-store/run (:job-store/run stored) :job-store/created? written?}
    (history/taken run-id)))

(defn- ^{:stratum 0} committed
  "`{:job-store/run next-run}` once the run's entry moves from `stored` to
   `next-run`; `stale-revision` when another write moved it first."
  [store run-id revision stored next-run]
  (let [entry (-> stored (dissoc :ledger/revision) (assoc :job-store/run next-run))
        written (e/written! store (e/run-key run-id) (:ledger/revision stored) entry)]
    (cond (e/lost-race? written) (history/stale run-id revision)
          (anomaly/anomaly? written) written
          :else {:job-store/run next-run})))

(defn- ^{:stratum 0} with-listed-run
  "`runs` and the run `run-id` names when its scope is within `scope`. An id
   claimed and listed whose run is not written yet is left out."
  [store scope runs run-id]
  (let [stored (e/stored-run store run-id)]
    (cond (= :not-found (:anomaly/type stored)) runs
          (anomaly/anomaly? stored) (reduced stored)
          (history/within? scope (:job-store/scope stored)) (conj runs (:job-store/run stored))
          :else runs)))

(defn- ^{:stratum 0} replayed-history
  [store run-id]
  (anomaly/let-ok [stored (e/stored-run store run-id)
                   links (e/chain store (:job-store/run stored))]
    (history/verified (:job-store/run stored) (map second links))))

(defn- ^{:stratum 0} orphans
  "History hashes of `run-id`'s event keys in `listed` that are not `committed`."
  [listed run-id committed]
  (vec (sort (for [{[kind id h] :ledger/key} listed
                   :when (and (= :job-store/event kind) (= run-id id) (not (committed h)))]
               h))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} created
  [store {:submission/keys [scope idempotency-key request-digest] :as submission}]
  (let [claim-key (e/claim-key scope idempotency-key)]
    (anomaly/let-ok [_ (job-run/admit (:submission/admission submission))
                     claim (e/claimed! store claim-key submission)
                     _ (history/claim-refusal claim request-digest)
                     run-id (get-in claim [:submission/admission :run/id])
                     _ (listed-everywhere! store scope run-id)
                     run (job-run/admit (:submission/admission claim))
                     kept (e/held store (e/run-key run-id) (run-entry claim-key claim run))]
      (kept-result kept claim-key request-digest run-id))))

(defn- ^{:stratum 1} admitted [store scope idempotency-key request-digest]
  (let [k (e/claim-key scope idempotency-key)]
    (anomaly/let-ok [found (e/read! store k)
                     claim (:ledger/entry found)
                     run-id (get-in claim [:submission/admission :run/id])
                     answer (when run-id (e/read! store (e/run-key run-id)))]
      (let [row (:ledger/entry answer)]
        (when (= k (:job-store/claim row))
          (or (history/claim-refusal claim request-digest)
              (kept-result [row false] k request-digest run-id)))))))

(defn- ^{:stratum 1} appended
  [store run-id revision event]
  (anomaly/let-ok [stored (e/stored-run store run-id)
                   run (:job-store/run stored)
                   next-run (or (history/unless-at run revision) (job-run/transition run event))
                   record {:job-store/previous (:run/history-hash run) :job-store/event event}
                   _ (e/held store (e/event-key run-id (:run/history-hash next-run)) record)]
    (committed store run-id revision stored next-run)))

(defn- ^{:stratum 1} listed-runs
  "The runs `scope` lists, in `history/oldest-first` order. Each scope's list
   takes ids in the order its writes land, and two creates that interleave
   can land them in different orders in two scopes."
  [store scope]
  (anomaly/let-ok [found (e/read! store (e/scope-key scope))
                   runs (reduce (partial with-listed-run store scope) [] (get-in found [:ledger/entry :job-store/runs] []))]
    (history/oldest-first runs)))

(defn- ^{:stratum 1} uncommitted
  "The keys are listed before the run is read: an event committed by then is
   on the chain of the run read after, so none is reported in error."
  [store run-id]
  (anomaly/let-ok [listed (e/listing store)
                   stored (e/stored-run store run-id)
                   links (e/chain store (:job-store/run stored))]
    (orphans listed run-id (set (map first links)))))

;------------------------------------------------------------------------------ Layer 2

(defrecord ^{:stratum 2} LedgerJobStore [store]
  protocol/JobStore
  (create-run! [_ submission] (created store submission))
  (read-run [_ run-id]
    (anomaly/let-ok [stored (e/stored-run store run-id)]
      (select-keys stored [:job-store/run :job-store/scope :job-store/request])))
  (list-runs [_ scope] (listed-runs store scope))
  (append-event! [_ run-id revision event] (appended store run-id revision event))
  (run-history [_ run-id] (replayed-history store run-id))
  (uncommitted-events [_ run-id] (uncommitted store run-id))
  protocol/AdmissionLookup
  (admitted-run [_ scope idempotency-key request-digest]
    (admitted store scope idempotency-key request-digest)))
