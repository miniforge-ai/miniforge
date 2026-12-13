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
(ns ai.miniforge.job-store.ledger.entries
  "The ledger adapter's keys and the reads and compare-and-set writes it
   makes on them. A lost race comes back as the ledger's conflict and is
   retried up to `max-tries` times; any other ledger refusal, or a write
   that keeps losing, is `store-unavailable`."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-run.interface :as job-run]
   [ai.miniforge.job-store.history :as history]
   [ai.miniforge.job-store.refusal :as refusal]
   [ai.miniforge.ledger-store.interface.protocol :as ledger]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} write-probe-key
  "Reserved for the service's store write probe and outside every run index."
  [:job-store/write-probe])

(def ^{:stratum 0} max-tries
  "How many times a write that keeps losing a race is tried before the store
   gives up as unavailable, so a ledger that always conflicts cannot hold a
   request forever."
  64)

(defn ^{:stratum 0} claim-key [scope idempotency-key] (into [:job-store/claim idempotency-key] scope))

(defn ^{:stratum 0} scope-key [scope] (into [:job-store/scope] scope))

(defn ^{:stratum 0} run-key [run-id] [:job-store/run run-id])

(defn ^{:stratum 0} event-key [run-id history-hash] [:job-store/event run-id history-hash])

(defn ^{:stratum 0} lost-race?
  [result]
  (= :anomalies.agent-environment/ledger-conflict (anomaly/subtype result)))

(defn- ^{:stratum 0} answered
  "`result` from the ledger, with any refusal but a lost race as unavailable."
  [result]
  (let [refused? (anomaly/anomaly? result)
        lost? (= :anomalies.agent-environment/ledger-conflict (anomaly/subtype result))]
    (if (and refused? (not lost?)) (refusal/unavailable result) result)))

(defn- ^{:stratum 0} open?
  "True for a read that found no entry."
  [found]
  (not (or (anomaly/anomaly? found) (:ledger/entry found))))

(defn- ^{:stratum 0} replaceable?
  "True when a claim read as `found` may be written over: there is none, or
   the run it names, read as `owner`, is held by another claim. Run entries
   never change claim, so such a claim can never be kept."
  [found owner claim-key]
  (let [holder (get-in owner [:ledger/entry :job-store/claim])]
    (and (not-any? anomaly/anomaly? [found owner])
         (or (nil? (:ledger/entry found)) (and (some? holder) (not= holder claim-key))))))

(defn- ^{:stratum 0} unlisted?
  "True for a read of a scope's run ids that lacks `run-id`."
  [found run-id]
  (not (or (anomaly/anomaly? found) (some #{run-id} (get-in found [:ledger/entry :job-store/runs])))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} read!
  [store k]
  (answered (ledger/read-entry store k)))

(defn ^{:stratum 1} written!
  [store k revision entry]
  (answered (ledger/write-entry! store k revision entry)))

(defn ^{:stratum 1} probe-write!
  "Confirm the ledger acknowledges a new revision of its reserved entry."
  [store]
  (anomaly/let-ok [before (ledger/read-entry store write-probe-key)
                   after (ledger/write-entry! store write-probe-key (:ledger/revision before) {})]
    (= (inc (or (:ledger/revision before) 0)) (:ledger/revision after))))

(defn ^{:stratum 1} listing
  [store]
  (answered (ledger/entries store)))

(defn- ^{:stratum 1} contended
  "`store-unavailable` for a write to `k` that lost `max-tries` races in a
   row. It names the key's kind only, not the values in the key."
  [k]
  (refusal/refusal :unavailable :anomalies.job-store/store-unavailable {:job-store/key-kind (first k)
                                                                         :job-store/tries max-tries}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} held
  "`[entry written?]`: the entry `k` holds once `entry` is written there when
   it held none. Of two writers, the loser gets the winner's entry; a write
   that loses `max-tries` races gives up as `store-unavailable`."
  [store k entry]
  (loop [tries max-tries]
    (let [found (read! store k)
          written (when (open? found) (written! store k (:ledger/revision found) entry))]
      (cond (anomaly/anomaly? found) found
            (:ledger/entry found) [(:ledger/entry found) false]
            (and (lost-race? written) (< 1 tries)) (recur (dec tries))
            (lost-race? written) (contended k)
            (anomaly/anomaly? written) written
            :else [entry true]))))

(defn ^{:stratum 2} claimed!
  "The claim `claim-key` holds: the one found, unless the run it names is
   another claim's, or else `submission` once written in its place. Of two
   writers, the loser gets the winner's claim; past `max-tries` lost races,
   `store-unavailable`."
  [store claim-key submission]
  (loop [tries max-tries]
    (let [found (read! store claim-key)
          claim (:ledger/entry found)
          owner (when claim (read! store (run-key (get-in claim [:submission/admission :run/id]))))
          written (when (replaceable? found owner claim-key) (written! store claim-key (:ledger/revision found) submission))]
      (cond (anomaly/anomaly? found) found
            (anomaly/anomaly? owner) owner
            (and (lost-race? written) (< 1 tries)) (recur (dec tries))
            (lost-race? written) (contended claim-key)
            (anomaly/anomaly? written) written
            written submission
            :else claim))))

(defn ^{:stratum 2} listed!
  "Add `run-id` to the run ids listed under `scope`, unless they hold it;
   past `max-tries` lost races, `store-unavailable`."
  [store scope run-id]
  (loop [tries max-tries]
    (let [k (scope-key scope)
          found (read! store k)
          ids (conj (get-in found [:ledger/entry :job-store/runs] []) run-id)
          written (when (unlisted? found run-id) (written! store k (:ledger/revision found) {:job-store/runs ids}))]
      (cond (anomaly/anomaly? found) found
            (and (lost-race? written) (< 1 tries)) (recur (dec tries))
            (lost-race? written) (contended (scope-key scope))
            :else written))))

(defn ^{:stratum 2} stored-run
  "The run's entry with its ledger revision, or `run-not-found`."
  [store run-id]
  (let [{:ledger/keys [entry revision] :as found} (read! store (run-key run-id))]
    (cond (anomaly/anomaly? found) found
          entry (assoc entry :ledger/revision revision)
          :else (history/not-found run-id))))

(defn ^{:stratum 2} chain
  "`[[history-hash event]]` from the admission to `run`, oldest first, read
   back along each event's previous hash. `history-broken` for a missing
   event, or `:job-store/link-mismatch` for a record whose key is not
   `job-run/next-history-hash` of its previous hash and event, or a walk
   that ends anywhere but the admission's history hash. So a changed
   previous hash is caught, not only a changed event. A stored revision
   that is not a natural number is `:job-store/malformed-revision`, and an
   admission that no longer admits gives no hash to end at."
  [store {:run/keys [id revision history-hash] :as run}]
  (if-not (nat-int? revision)
    (history/broken id :job-store/malformed-revision)
    (loop [h history-hash links () n revision]
      (let [{:ledger/keys [entry] :as found} (when (pos? n) (read! store (event-key id h)))
            {:job-store/keys [previous event]} entry]
        (cond (zero? n) (if (some-> (history/admitted-hash run) (= h))
                          (vec links)
                          (history/broken id :job-store/link-mismatch))
              (anomaly/anomaly? found) found
              (nil? entry) (history/broken id :job-store/missing-event)
              (not= h (job-run/next-history-hash previous event)) (history/broken id :job-store/link-mismatch)
              :else (recur previous (conj links [h event]) (dec n)))))))
