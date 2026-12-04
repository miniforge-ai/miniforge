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
(ns ai.miniforge.agent-environment.ledger.chain
  "A key's history as a chain of records, one per revision, each naming
   the SHA-256 of the stored bytes of the record before it, so a record
   changed in any byte breaks its successor's link and one dropped or
   moved breaks the run of revisions. Pure: reading, writing and digesting
   are the journal store's."
  (:require
   [ai.miniforge.agent-environment.refusal :as refusal]
   [ai.miniforge.anomaly.interface :as anomaly]
   [malli.core :as m])
  (:import
   [java.util Locale]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ChainRecord
  "What a chain record must hold to link; anything else breaks the chain."
  [:map {:closed true}
   [:ledger/key vector?]
   [:ledger/revision pos-int?]
   [:ledger/entry [:maybe map?]]
   [:history/previous [:maybe string?]]])

(def ^{:stratum 0} record-name-format
  "A record's file name: its revision zero-padded to twelve digits, so a
   listing sorts in revision order. `record-name-pattern` reads it back."
  "%012d.edn")

(def ^{:stratum 0} record-name-pattern
  "The names `record-name-format` writes, capturing the revision."
  #"([0-9]{12})\.edn")

(defn ^{:stratum 0} head-of
  "The chain head `record`, stored as bytes with SHA-256 `digest`, makes:
   its revision, digest and entry."
  [record digest]
  {:chain/revision (:ledger/revision record)
   :chain/hash digest
   :chain/entry (:ledger/entry record)})

(defn ^{:stratum 0} hashed
  "A record as read with its digest, `{:ledger/document :ledger/digest}`,
   as history returns it: the record with its digest as `:history/hash`."
  [{:ledger/keys [document digest]}]
  (assoc document :history/hash digest))

(defn ^{:stratum 0} later
  "Whichever of two verified heads of one chain is further along, so a
   reader that verified an older head never replaces a newer one."
  [cached fresh]
  (if (< (get cached :chain/revision 0) (get fresh :chain/revision 0)) fresh cached))

(defn- ^{:stratum 0} first-gap
  "The first revision missing from `revisions`, which run 1, 2, 3 and on
   in an intact chain; nil when none is missing."
  [revisions]
  (ffirst (remove (partial apply =) (map vector (iterate inc 1) revisions))))

(defn- ^{:stratum 0} broken
  "The refusal for `k`'s chain at `revision`: the key's ledger is
   unavailable, for the reason `detail` names."
  [k detail revision]
  (refusal/reason-anomaly :anomalies.agent-environment/ledger-unavailable
                          {:ledger/key k :ledger/detail detail :ledger/revision revision}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} record-name
  "The file name of the record at `revision`."
  [revision]
  (String/format Locale/ROOT record-name-format (to-array [revision])))

(defn ^{:stratum 1} revision-of
  "The revision a record file's name carries, or nil for any other name."
  [file-name]
  (some->> (re-matches record-name-pattern file-name) second parse-long))

(defn- ^{:stratum 1} links?
  "True when `record` is `k`'s record at `revision` and follows the record
   whose digest is `previous`."
  [k previous revision record]
  (and (m/validate ChainRecord record)
       (= [k revision previous] ((juxt :ledger/key :ledger/revision :history/previous) record))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} next-record
  "The record that appends `entry` to `k`'s chain after `head`, nil for a
   chain with no records yet; or the refusal when no reader would accept
   it, as for an entry that is not a map."
  [k head entry]
  (let [revision (inc (get head :chain/revision 0))
        previous (:chain/hash head)
        record {:ledger/key k :ledger/revision revision :ledger/entry entry :history/previous previous}]
    (if (links? k previous revision record)
      record
      (broken k :history/invalid-record revision))))

(defn ^{:stratum 2} extended
  "`head` extended over `listing`, the chain as found on disk: the new
   head, nil while the chain has no records, or the refusal. Every
   revision from 1 to the last must be present, the last must not be older
   than `head`, the record at `head`'s revision must still have the digest
   `head` was verified with, and each record after it must link. Records
   come as `{:ledger/document :ledger/digest}` or their read's refusal.
   The head returned holds the entry as read now, never `head`'s."
  [k head {revisions :chain/revisions tip :chain/tip records :chain/records}]
  (let [gap (first-gap revisions)
        last-revision (or (peek revisions) 0)]
    (cond
      gap (broken k :history/missing-record gap)
      (< last-revision (get head :chain/revision 0)) (broken k :history/missing-record (inc last-revision))
      (anomaly/anomaly? tip) tip
      (and head (not= (:chain/hash head) (:ledger/digest tip))) (broken k :history/broken-chain (:chain/revision head))
      :else (loop [head (when tip (head-of (:ledger/document tip) (:ledger/digest tip)))
                   [[revision {record :ledger/document digest :ledger/digest :as read}] & more :as remaining] records]
              (cond
                (empty? remaining) head
                (nil? read) (broken k :history/missing-record revision)
                (anomaly/anomaly? read) read
                (links? k (:chain/hash head) revision record) (recur (head-of record digest) more)
                :else (broken k :history/broken-chain revision))))))
