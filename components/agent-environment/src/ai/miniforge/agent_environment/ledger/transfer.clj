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
   [ai.miniforge.agent-environment.ledger.disk :as disk]
   [ai.miniforge.agent-environment.ledger.printing :as printing]
   [ai.miniforge.agent-environment.refusal :as refusal]
   [ai.miniforge.anomaly.interface :as anomaly]
   [clojure.java.io :as io]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} export-format
  "The export format this version writes and restores. A later format may
   add keys, so the format is checked before the shape."
  1)

(def ^{:stratum 0} ExportDocument
  "An export: every entry with its key, in key order, and the digest of those records."
  [:map {:closed true}
   [:ledger-export/format int?]
   [:ledger-export/records [:vector [:map {:closed true} [:ledger/key vector?] [:ledger/entry map?]]]]
   [:ledger-export/digest string?]])

(defn- ^{:stratum 0} invalid
  [detail data]
  (refusal/reason-anomaly :anomalies.agent-environment/ledger-export-invalid
                          (assoc data :ledger-export/detail detail)))

(defn- ^{:stratum 0} exported
  [record]
  (select-keys record [:ledger/key :ledger/entry]))

(defn- ^{:stratum 0} key-order
  "Records sort by their key's content hash, so one ledger exports the same
   bytes whatever order its store lists them in."
  [record]
  (printing/plain-content-hash (:ledger/key record)))

(defn- ^{:stratum 0} misplaced?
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
   `:write` against the key's revision when it holds no entry, `:unchanged`
   when it holds this entry, else `:conflict`."
  [s {:ledger/keys [key entry] :as record}]
  (let [stored (store/read-entry s key)]
    (cond
      (anomaly/anomaly? stored) (ledger/store-failure stored key)
      (nil? (:ledger/entry stored)) (assoc record :restore/action :write :ledger/revision (:ledger/revision stored))
      (= entry (:ledger/entry stored)) (assoc record :restore/action :unchanged)
      :else (assoc record :restore/action :conflict))))

(defn- ^{:stratum 0} write-step
  "Add `record`'s key to those written; a write the store refuses ends the
   restore with its anomaly naming the keys already written."
  [s written {:ledger/keys [key entry revision]}]
  (let [result (store/write-entry! s key revision entry)]
    (if (anomaly/anomaly? result)
      (reduced (assoc-in (ledger/store-failure result key) [:anomaly/data :ledger-restore/written] written))
      (conj written key))))

(defn- ^{:stratum 0} conflict-failure
  [plan]
  (when-let [conflicts (seq (:conflict plan))]
    (refusal/reason-anomaly :anomalies.agent-environment/ledger-restore-conflict
                            {:ledger/keys (mapv :ledger/key conflicts)})))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} document
  [listed]
  (let [records (->> listed (filter :ledger/entry) (map exported) (sort-by key-order) vec)
        digest (printing/plain-content-hash records)]
    {:ledger-export/format export-format
     :ledger-export/records records
     :ledger-export/digest digest}))

(defn- ^{:stratum 1} read-export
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
  (let [misplaced (first (filter misplaced? records))
        distinct-keys (count (set (map :ledger/key records)))]
    (cond
      (not= digest (printing/plain-content-hash records)) (invalid :ledger-export/digest-mismatch {})
      misplaced (invalid :ledger-export/misplaced-entry {:ledger/key (:ledger/key misplaced)})
      (not= (count records) distinct-keys) (invalid :ledger-export/duplicate-key {}))))

(defn- ^{:stratum 1} plan-for
  "Every record's restore action, grouped by action, or the first store anomaly."
  [s records]
  (let [plan (mapv (partial planned s) records)]
    (or (first (filter anomaly/anomaly? plan)) (group-by :restore/action plan))))

(defn- ^{:stratum 1} write-plan!
  [s plan]
  (let [written (reduce (partial write-step s) [] (:write plan))
        unchanged (mapv :ledger/key (:unchanged plan))]
    (if (anomaly/anomaly? written)
      written
      {:ledger-restore/written written :ledger-restore/unchanged unchanged})))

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
