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
(ns ai.miniforge.agent-environment.ledger.transfer
  "API surface class 1: only this component's restore reads an export.
   Export writes every entry to one file with a digest; restore writes it
   into a store, overwriting nothing. Revisions are the source store's and
   are not exported. The digest finds a damaged or edited file, not a
   forger who recomputes it, so guard an export as you guard the ledger."
  (:require
   [ai.miniforge.agent-environment.interface.ledger :as store]
   [ai.miniforge.agent-environment.lease :as lease]
   [ai.miniforge.agent-environment.ledger :as ledger]
   [ai.miniforge.agent-environment.ledger.codec :as codec]
   [ai.miniforge.agent-environment.ledger.disk :as disk]
   [ai.miniforge.agent-environment.ledger.printing :as printing]
   [ai.miniforge.agent-environment.refusal :as refusal]
   [ai.miniforge.anomaly.interface :as anomaly]
   [clojure.java.io :as io]
   [clojure.walk :as walk]
   [malli.core :as m])
  (:import
   [java.nio.charset CharacterCodingException StandardCharsets]
   [java.util Date]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} export-format
  "The export format this version writes and restores. A later format may
   add keys, so the format is checked before the shape. Format 1 digested
   its records with the content hash and is refused as unsupported."
  2)

(def ^{:stratum 0} ExportDocument
  "An export: every entry with its key, in key order, and the digest of those records."
  [:map {:closed true}
   [:ledger-export/format int?]
   [:ledger-export/records [:vector [:map {:closed true} [:ledger/key vector?] [:ledger/entry map?]]]]
   [:ledger-export/digest string?]])

(defn ^{:stratum 0} invalid
  "The refusal of an export restore cannot trust, for the reason `detail` names."
  [detail data]
  (refusal/reason-anomaly :anomalies.agent-environment/ledger-export-invalid
                          (assoc data :ledger-export/detail detail)))

(defn- ^{:stratum 0} exported
  [record]
  (select-keys record [:ledger/key :ledger/entry]))

(defn- ^{:stratum 0} key-order
  "Records sort by a hash of their key's ids as strings, then by the printed
   key, which keeps their types: a UUID and its string tie on the first. So
   one ledger exports the same bytes whatever order its store lists them in."
  [{k :ledger/key}]
  [(printing/plain-content-hash (mapv str k)) (printing/plain-pr-str k)])

(defn- ^{:stratum 0} plain-date
  "Any `Date` as a new `java.util.Date` at the same time. The export then
   shares no mutable Date with the store, so one changed while export runs
   cannot leave the file unlike its digest, and a subclass such as
   `java.sql.Date` exports as the Date restore reads. A
   `java.sql.Timestamp` is kept, as a plain Date drops its nanoseconds;
   the lossless write check refuses it."
  [x]
  (if (and (instance? Date x) (not (instance? java.sql.Timestamp x)))
    (Date. (.getTime ^Date x))
    x))

;; Plain try: this component has no slingshot dependency (rule 211, exemption 1).
(defn ^{:stratum 0} digest-of
  "The SHA-256 of `records` encoded as EDN, or nil for a string with no
   UTF-8 form. Over the bytes, so every change counts: the content hash
   reads a set of 1 and 1.0 like one of 1.0, and throws for `Instant/MAX`."
  [records]
  (try
    (disk/bytes-digest (codec/encode records))
    (catch CharacterCodingException _ nil)))

;; Plain try, as for `digest-of`. The EDN reader throws a plain
;; RuntimeException for a value it cannot read, such as an `#object`.
(defn- ^{:stratum 0} as-restored
  "`records` as restore reads them from the export: printed, then read
   again, so `digest-of` gives the digest restore computes. A sorted set,
   for one, reads back as a hash set that prints in another order. Nil when
   they cannot be printed or read back."
  [records]
  (try
    (first (codec/read-values (String. ^bytes (codec/encode records) StandardCharsets/UTF_8)))
    (catch Exception _ nil)))

(defn ^{:stratum 0} misplaced?
  "True when a controller would not read `record`'s entry under its key:
   the entry's request, or its environment's lease, names another tenant,
   run or task."
  [{:ledger/keys [key entry]}]
  (let [current (lease/current-lease entry)]
    (or (not= key (lease/request-key (:entry/request entry)))
        (and (some? current) (not= key (lease/lease-key current))))))

(defn- ^{:stratum 0} listing
  [s]
  (let [listed (store/entries s)]
    (if (anomaly/anomaly? listed) (ledger/store-failure listed nil) listed)))

(defn- ^{:stratum 0} export-summary
  [doc]
  (let [records (:ledger-export/records doc)]
    {:ledger-export/count (count records)
     :ledger-export/digest (:ledger-export/digest doc)}))

(defn- ^{:stratum 0} planned
  "What restoring `record` into `s` does, given what its key holds now:
   `:write` when it holds no entry, `:unchanged` when it holds this entry,
   else `:conflict`. Both of the first are written against the key's
   revision: a write that failed after its record became visible may not
   be durable, so an entry is reported only once the store acknowledges it."
  [s {:ledger/keys [key entry] :as record}]
  (let [stored (store/read-entry s key)
        revision (:ledger/revision stored)]
    (cond
      (anomaly/anomaly? stored) (ledger/store-failure stored key)
      (nil? (:ledger/entry stored)) (assoc record :restore/action :write :ledger/revision revision)
      (= entry (:ledger/entry stored)) (assoc record :restore/action :unchanged :ledger/revision revision)
      :else (assoc record :restore/action :conflict))))

(def ^{:stratum 0} nothing-restored
  "What a restore reports before its first acknowledged write."
  {:ledger-restore/written [] :ledger-restore/unchanged []})

(defn- ^{:stratum 0} write-step
  "Write `record` and report its key under its action; a write the store
   refuses ends the restore with its anomaly carrying what was restored."
  [s restored {:ledger/keys [key entry revision] :restore/keys [action]}]
  (let [result (store/write-entry! s key revision entry)
        reported (case action :write :ledger-restore/written :unchanged :ledger-restore/unchanged)]
    (if (anomaly/anomaly? result)
      (reduced (update (ledger/store-failure result key) :anomaly/data merge restored))
      (update restored reported conj key))))

(defn- ^{:stratum 0} conflict-failure
  [plan]
  (when-let [conflicts (seq (:conflict plan))]
    (refusal/reason-anomaly :anomalies.agent-environment/ledger-restore-conflict
                            {:ledger/keys (mapv :ledger/key conflicts)})))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} document
  [listed]
  (let [records (->> listed (filter :ledger/entry) (map exported) (map (partial walk/postwalk plain-date)) (sort-by key-order) vec)
        misplaced (first (filter misplaced? records))
        digest (some-> records as-restored digest-of)
        doc {:ledger-export/format export-format
             :ledger-export/records records
             :ledger-export/digest digest}]
    (cond
      misplaced (refusal/reason-anomaly :anomalies.agent-environment/ledger-unavailable
                                        {:ledger/key (:ledger/key misplaced) :ledger/detail :ledger/misplaced-entry})
      (nil? digest) (refusal/reason-anomaly :anomalies.agent-environment/ledger-unavailable {:ledger/detail :ledger/unencodable})
      :else doc)))

(defn ^{:stratum 1} read-export
  "The one EDN value export `file` holds, or the refusal for a file that is
   missing, unreadable, or holds anything else."
  [file]
  (let [doc (disk/read-document (io/file file))]
    (if (anomaly/anomaly? doc)
      (invalid :ledger-export/unreadable (select-keys (:anomaly/data doc) [:ledger/path :ledger/detail]))
      doc)))

(defn- ^{:stratum 1} shape-failure
  [doc]
  (let [explained (m/explain ExportDocument doc)
        errors (mapv :path (:errors explained))
        seen (get doc :ledger-export/format)]
    (cond
      (and (map? doc) (not= export-format seen)) (invalid :ledger-export/unsupported-format {:ledger-export/format seen})
      explained (invalid :ledger-export/malformed {:ledger-export/errors errors}))))

(defn- ^{:stratum 1} content-failure
  [{:ledger-export/keys [records digest]}]
  (let [computed (digest-of records)
        misplaced (first (filter misplaced? records))
        distinct-keys (count (set (map :ledger/key records)))]
    (cond
      (nil? computed) (invalid :ledger-export/unencodable {})
      (not= digest computed) (invalid :ledger-export/digest-mismatch {})
      misplaced (invalid :ledger-export/misplaced-entry {:ledger/key (:ledger/key misplaced)})
      (not= (count records) distinct-keys) (invalid :ledger-export/duplicate-key {}))))

(defn- ^{:stratum 1} plan-for
  [s records]
  (let [plan (mapv (partial planned s) records)]
    (or (first (filter anomaly/anomaly? plan)) (group-by :restore/action plan))))

(defn- ^{:stratum 1} write-plan!
  [s plan]
  (reduce (partial write-step s) nothing-restored (concat (:write plan) (:unchanged plan))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} export!
  [s file]
  (anomaly/let-ok [listed (listing s)
                   doc (document listed)
                   _ (disk/write-document! (io/file file) doc)]
    (export-summary doc)))

(defn ^{:stratum 2} restore!
  [s file]
  (anomaly/let-ok [doc (read-export file)
                   _ (shape-failure doc)
                   _ (content-failure doc)
                   plan (plan-for s (:ledger-export/records doc))
                   _ (conflict-failure plan)]
    (write-plan! s plan)))
