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
  "A key's history as a chain of records, one per revision. Each record
   holds the entry its revision wrote and names the hash of the record
   before it, and its own hash covers both, so a record rewritten, dropped
   or moved to another position no longer links. Pure: reading and
   writing the records is the journal store's."
  (:require
   [ai.miniforge.agent-environment.ledger.printing :as printing]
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
   [:history/previous [:maybe string?]]
   [:history/hash string?]])

(def ^{:stratum 0} record-name-format
  "A record's file name: its revision zero-padded to twelve digits, so a
   listing sorts in revision order. `record-name-pattern` reads it back."
  "%012d.edn")

(def ^{:stratum 0} record-name-pattern
  "The names `record-name-format` writes, capturing the revision."
  #"([0-9]{12})\.edn")

;; Plain try: this component has no slingshot dependency (rule 211, exemption 1).
(defn- ^{:stratum 0} hash-of
  "The content hash of `x`, or nil where the hash throws for a set or map
   holding a Date and an Instant for one moment: the catch site for it."
  [x]
  (try
    (printing/plain-content-hash x)
    (catch IllegalArgumentException _ nil)))

(defn ^{:stratum 0} head-of
  "The chain head `record` makes: its revision, hash and entry."
  [record]
  {:chain/revision (:ledger/revision record)
   :chain/hash (:history/hash record)
   :chain/entry (:ledger/entry record)})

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

(defn- ^{:stratum 1} sealed
  "`record` with its hash, computed over everything else in it."
  [record]
  (assoc record :history/hash (hash-of record)))

(defn- ^{:stratum 1} links?
  "True when `record` is `k`'s record at `revision`, follows the record
   hashed `previous`, and its hash matches its content."
  [k previous revision record]
  (and (m/validate ChainRecord record)
       (= [k revision previous] ((juxt :ledger/key :ledger/revision :history/previous) record))
       (= (:history/hash record) (hash-of (dissoc record :history/hash)))))

(defn- ^{:stratum 1} tip-intact?
  "True when `tip`, the record at `head`'s revision read again, is still
   the one `head` was verified from: the same hash, still matching its
   content."
  [head tip]
  (and (map? tip)
       (= (:chain/hash head) (:history/hash tip))
       (= (:history/hash tip) (hash-of (dissoc tip :history/hash)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} next-record
  "The record that appends `entry` to `k`'s chain after `head`, nil for a
   chain with no records yet; or the refusal when no reader would accept
   it, as for an entry that is not a map or that the hash cannot
   canonicalize."
  [k head entry]
  (let [revision (inc (get head :chain/revision 0))
        previous (:chain/hash head)
        record (sealed {:ledger/key k :ledger/revision revision :ledger/entry entry :history/previous previous})]
    (if (links? k previous revision record)
      record
      (broken k :history/invalid-record revision))))

(defn ^{:stratum 2} extended
  "`head` extended over `listing`, the chain as found on disk: the new
   head, nil while the chain has no records, or the refusal. Every
   revision from 1 to the last must be present, the last must not be older
   than `head`, the record at `head`'s revision must still be the one it
   was verified from, and each record after it must link."
  [k head {revisions :chain/revisions tip :chain/tip records :chain/records}]
  (let [gap (first-gap revisions)
        last-revision (or (peek revisions) 0)]
    (cond
      gap (broken k :history/missing-record gap)
      (< last-revision (get head :chain/revision 0)) (broken k :history/missing-record (inc last-revision))
      (anomaly/anomaly? tip) tip
      (and head (not (tip-intact? head tip))) (broken k :history/broken-chain (:chain/revision head))
      :else (loop [head head
                   [[revision record] & more :as remaining] records]
              (cond
                (empty? remaining) head
                (anomaly/anomaly? record) record
                (links? k (:chain/hash head) revision record) (recur (head-of record) more)
                :else (broken k :history/broken-chain revision))))))
