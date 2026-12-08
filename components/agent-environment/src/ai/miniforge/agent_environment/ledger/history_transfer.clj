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
(ns ai.miniforge.agent-environment.ledger.history-transfer
  "API surface class 1: only this component's restore reads a history
   export. Export copies every chain of a journal ledger (`ledger.journal`)
   to one file as its records' stored text, with a digest. Restore reads
   and links every record as the journal does and compares each chain with
   the destination's before any write, then appends what the destination
   lacks as the same bytes, so digests and links survive. A record
   missing, changed or out of place, or a destination record that differs,
   is reported by key and revision. The digest finds damage or edits, not
   a forger who recomputes it."
  (:require
   [ai.miniforge.agent-environment.ledger.chain :as chain]
   [ai.miniforge.agent-environment.ledger.chain-files :as chain-files]
   [ai.miniforge.agent-environment.ledger.codec :as codec]
   [ai.miniforge.agent-environment.ledger.disk :as disk]
   [ai.miniforge.agent-environment.ledger.transfer :as transfer]
   [ai.miniforge.agent-environment.refusal :as refusal]
   [ai.miniforge.anomaly.interface :as anomaly]
   [clojure.java.io :as io]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} history-format
  "The history export format this version writes and restores."
  1)

(def ^{:stratum 0} HistoryExport
  "A history export: each key's chain as its records' stored text, oldest
   first, chains in key-name order, and the digest of those texts."
  [:map {:closed true}
   [:ledger-history/format int?]
   [:ledger-history/chains [:vector [:map {:closed true}
                                     [:ledger/key vector?]
                                     [:history/records [:vector {:min 1} string?]]]]]
   [:ledger-history/digest string?]])

(def ^{:stratum 0} nothing-restored
  "What a history restore reports before its first chain is written."
  {:ledger-history/written [] :ledger-history/unchanged []})

(defn ^{:stratum 0} digest-of
  "The SHA-256 of every chain's record texts, in order, encoded as EDN."
  [chains]
  (disk/bytes-digest (codec/encode (mapv :history/records chains))))

;; Plain try: this component has no slingshot dependency (rule 211, exemption 1).
;; The EDN reader throws a plain RuntimeException for text it cannot read.
(defn- ^{:stratum 0} read-text
  "`{:ledger/document r :ledger/digest d}` for record `text` holding the one
   chain record `r`, `d` the SHA-256 of its UTF-8 bytes, as the journal
   reads a record file; nil for text that is not one chain record or has
   no UTF-8 form."
  [text]
  (try
    (let [[value :as values] (codec/read-values text)]
      (when (and (= 1 (count values)) (m/validate chain/ChainRecord value))
        {:ledger/document value :ledger/digest (disk/bytes-digest (codec/utf8-bytes text))}))
    (catch Exception _ nil)))

(defn- ^{:stratum 0} numbered
  "`xs` as `[revision x]` pairs, revisions from 1."
  [xs]
  (map vector (iterate inc 1) xs))

(defn- ^{:stratum 0} misplaced-revision
  "The revision of the first record whose entry a controller would not
   read under the record's key; or nil."
  [records]
  (:ledger/revision (first (filter (every-pred :ledger/entry transfer/misplaced?) records))))

(defn- ^{:stratum 0} chain-refusal
  "The export refusal for the chain refusal `replay`, keeping its detail, key and revision."
  [replay]
  (let [data (:anomaly/data replay)]
    (transfer/invalid (:ledger/detail data) (select-keys data [:ledger/key :ledger/revision]))))

(defn- ^{:stratum 0} first-refusal
  "The first refusal in `results`, else `results`."
  [results]
  (or (first (filter anomaly/anomaly? results)) results))

(defn- ^{:stratum 0} conflict-failure
  "The conflict for the planned chains that conflict with `dir`, naming
   each key and the revision it conflicts at; or nil."
  [plan]
  (when-let [conflicts (seq (filter :restore/conflict plan))]
    (refusal/reason-anomaly :anomalies.agent-environment/ledger-restore-conflict
                            {:ledger/keys (mapv :ledger/key conflicts)
                             :ledger-history/conflicts (mapv (fn [{k :ledger/key revision :restore/conflict}]
                                                               {:ledger/key k :ledger/revision revision})
                                                             conflicts)})))

(defn- ^{:stratum 0} named-apart
  "Each of `chains` whose key equals a held one named apart, as a conflict
   at revision 1: the journal lists equal keys once, hiding a history."
  [chains held-keys]
  (let [names (reduce (fn [m held] (update m held (fnil conj #{}) (chain-files/name-of held))) {} held-keys)]
    (for [{k :ledger/key :as chain} chains
          :when (seq (disj (get names k #{}) (chain-files/name-of k)))]
      (assoc chain :restore/conflict 1))))

(defn- ^{:stratum 0} publish-step
  "Publish `text` as `k`'s record at `revision` under `dir`; a refusal ends the run."
  [dir k _ [revision text]]
  (let [published (disk/publish-text-new! (chain-files/chain-file dir k revision) text)]
    (when (anomaly/anomaly? published) (reduced published))))

(defn- ^{:stratum 0} planned
  "What restoring replayed `chain` into `dir` does, given the chain `dir`
   holds for its key, verified first: append from `:restore/from`, the
   revisions it holds, when each matches the export's; else
   `:restore/conflict`, the first revision that differs, or the one past
   the export's last when `dir` holds more. The refusal when `dir`'s chain
   does not verify."
  [dir {k :ledger/key ours :history/digests :as chain}]
  (anomaly/let-ok [on-disk (chain-files/listing dir k 0)
                   _ (chain/extended k nil on-disk)]
    (let [held (mapv (comp :ledger/digest second) (:chain/records on-disk))
          differing (some (fn [[revision a b]] (when (not= a b) revision)) (map vector (iterate inc 1) held ours))]
      (cond
        differing (assoc chain :restore/conflict differing)
        (< (count ours) (count held)) (assoc chain :restore/conflict (inc (count ours)))
        :else (assoc chain :restore/from (count held))))))

(defn- ^{:stratum 0} reported
  "`restored` with key `k` under `result`, the report `written!` returned;
   a refusal ends the restore, carrying what it restored."
  [restored k result]
  (if (anomaly/anomaly? result)
    (reduced (update result :anomaly/data merge restored))
    (update restored result conj k)))

(defn- ^{:stratum 0} exported-chain
  "`k`'s chain under `dir` as export writes it, the whole chain verified
   first; or the refusal for the first record that does not hold."
  [dir k]
  (anomaly/let-ok [on-disk (chain-files/listing dir k 0)
                   _ (chain/extended k nil on-disk)]
    {:ledger/key k :history/records (mapv (comp :ledger/text second) (:chain/records on-disk))}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} shape-failure
  [doc]
  (let [explained (m/explain HistoryExport doc)
        seen (get doc :ledger-history/format)]
    (cond
      (and (map? doc) (not= history-format seen)) (transfer/invalid :ledger-export/unsupported-format {:ledger-history/format seen})
      explained (transfer/invalid :ledger-export/malformed {:ledger-export/errors (mapv :path (:errors explained))}))))

(defn- ^{:stratum 1} content-failure
  "The refusal for an export whose texts no longer match its digest, or
   that holds two chains for one key or one directory: equal keys can name
   two directories (1 and 1N), and unequal ones one (a Date and an Instant
   for one moment). Run after every text has read and every key has a name."
  [{:ledger-history/keys [chains digest]}]
  (let [ks (map :ledger/key chains)]
    (cond
      (not= digest (digest-of chains)) (transfer/invalid :ledger-export/digest-mismatch {})
      (not= (count chains) (count (set ks)) (count (set (map chain-files/name-of ks))))
      (transfer/invalid :ledger-export/duplicate-key {}))))

(defn- ^{:stratum 1} replayed
  "Export `chain` read and linked as the journal reads it, with each
   record's digest; or the refusal naming its key and first bad revision:
   an unnameable key, or one naming another directory than its first
   record's, an unreadable, missing, unlinked or misplaced record."
  [{k :ledger/key texts :history/records :as chain}]
  (let [reads (mapv read-text texts)
        records (map :ledger/document reads)
        unread (some (fn [[revision read]] (when (nil? read) revision)) (numbered reads))
        gap (chain/first-gap (map :ledger/revision records))
        replay (chain/extended k nil {:chain/revisions [] :chain/records (numbered reads)})
        misplaced (when-not (anomaly/anomaly? replay) (misplaced-revision records))]
    (cond
      (nil? (chain-files/name-of k)) (transfer/invalid :history/broken-chain {:ledger/key k :ledger/revision 1})
      unread (transfer/invalid :history/invalid-record {:ledger/key k :ledger/revision unread})
      gap (transfer/invalid :history/missing-record {:ledger/key k :ledger/revision gap})
      (anomaly/anomaly? replay) (chain-refusal replay)
      (not= (chain-files/name-of k) (chain-files/name-of (:ledger/key (first records))))
      (transfer/invalid :history/misplaced-chain {:ledger/key k :ledger/revision 1})
      misplaced (transfer/invalid :ledger-export/misplaced-entry {:ledger/key k :ledger/revision misplaced})
      :else (assoc chain :history/digests (mapv :ledger/digest reads)))))

(defn- ^{:stratum 1} written!
  "Restore planned `chain` into `dir`, holding its key's lock: plan it
   again, as a writer may have appended since; confirm the records `dir`
   held are on stable storage, as a write failing after its link leaves one
   unconfirmed; append the rest. `:ledger-history/written`, or `unchanged`
   when `dir` held them all, or the refusal or conflict."
  [dir {k :ledger/key texts :history/records :as chain}]
  (anomaly/let-ok [now (planned dir chain)
                   _ (conflict-failure [now])]
    (let [from (:restore/from now)
          held (map (partial chain-files/chain-file dir k) (range 1 (inc from)))
          pending (map vector (iterate inc (inc from)) (drop from texts))]
      (or (some disk/confirm-file! held)
          (reduce (partial publish-step dir k) nil pending)
          (if (seq pending) :ledger-history/written :ledger-history/unchanged)))))

(defn ^{:stratum 1} export!
  [dir file]
  (let [dir (io/file dir)]
    (anomaly/let-ok [ks (chain-files/chain-keys dir)
                     chains (first-refusal (mapv (partial exported-chain dir) (sort-by disk/key-name ks)))
                     digest (digest-of chains)
                     _ (disk/write-document! (io/file file) {:ledger-history/format history-format
                                                             :ledger-history/chains chains
                                                             :ledger-history/digest digest})]
      {:ledger-history/keys (count chains)
       :ledger-history/records (reduce + (map (comp count :history/records) chains))
       :ledger-history/digest digest})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} restore!
  [dir file]
  (let [dir (io/file dir)]
    (anomaly/let-ok [doc (transfer/read-export file)
                     _ (shape-failure doc)
                     chains (first-refusal (mapv replayed (:ledger-history/chains doc)))
                     _ (content-failure doc)
                     held-keys (chain-files/chain-keys dir)
                     _ (first-refusal (mapv (partial exported-chain dir) held-keys))
                     _ (conflict-failure (named-apart chains held-keys))
                     plan (first-refusal (mapv (partial planned dir) chains))
                     _ (conflict-failure plan)]
      (reduce (fn [restored {k :ledger/key :as chain}]
                (reported restored k (disk/with-lock dir k (partial written! dir chain))))
              nothing-restored plan))))
