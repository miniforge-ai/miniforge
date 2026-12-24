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
(ns ai.miniforge.ledger-store.chain-files
  "Where the journal store keeps each key's chain: a directory per key
   under the store's directory, holding one record file per revision,
   named by the revision. Each read returns its result or the store's
   refusal, as `ledger-store.disk` does."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.chain :as chain]
   [ai.miniforge.ledger-store.disk :as disk]
   [ai.miniforge.ledger-store.refusal :as refusal]
   [ai.miniforge.ledger-store.store-identity :as identity]
   [clojure.java.io :as io])
  (:import
   [java.io File]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} revision-of
  [^File file]
  (chain/revision-of (.getName file)))

(defn- ^{:stratum 0} key-dir
  "The directory holding `k`'s chain, the same in every process."
  ^File [dir k]
  (io/file dir (disk/key-name k)))

(defn- ^{:stratum 0} read-at
  "`[revision read]`: `k`'s record at `revision` read by name with its
   digest, the read's refusal, or nil when no such file exists."
  [dir k revision]
  (let [file (io/file dir (disk/key-name k) (chain/record-name revision))]
    [revision (when (.exists file) (disk/read-digested file))]))

(defn ^{:stratum 0} name-of
  "The directory name for key `k`, or nil for a key the journal refuses
   (`disk/nameable-key?`), such as a damaged record's."
  [k]
  (when (disk/nameable-key? k) (disk/key-name k)))

(defn- ^{:stratum 0} directory? [^File file] (.isDirectory file))

(defn- ^{:stratum 0} lock-file? [^File file] (and (.isFile file) (.endsWith (.getName file) disk/lock-suffix)))

(defn- ^{:stratum 0} unreadable
  "The refusal for `file`, under or naming `k`'s chain, for the reason `detail` names."
  [k detail ^File file]
  (refusal/reason-anomaly :anomalies.agent-environment/ledger-unavailable
                          {:ledger/key k :ledger/detail detail :ledger/path (.getPath file)}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} chain-file
  "The file for `k`'s record at `revision`."
  ^File [dir k revision]
  (io/file (key-dir dir k) (chain/record-name revision)))

(defn ^{:stratum 1} unwritten?
  "Whether `k` has no chain directory, so no acknowledged record
   (`disk/missing?`)."
  [dir k]
  (disk/missing? (key-dir dir k)))

(defn- ^{:stratum 1} numbered
  "`files` as `[revision file]` pairs in order, or the refusal for one not named by a revision."
  [k files]
  (if-let [unnumbered (first (remove revision-of files))]
    (unreadable k :history/stray-file unnumbered)
    (sort-by first (mapv (juxt revision-of identity) files))))

(defn- ^{:stratum 1} chain-key
  "The key the chain in directory `dir` holds, read from its first record;
   nil for a directory with no records yet, or the refusal when the first
   record cannot be read or names a key this directory is not for."
  [^File dir]
  (let [first-file (io/file dir (chain/record-name 1))]
    (anomaly/let-ok [files (disk/record-files dir)
                     first-record (when (seq files) (disk/read-document first-file))]
      (let [k (:ledger/key first-record)
            named (name-of k)]
        (cond
          (empty? files) nil
          (nil? named) (unreadable k :history/broken-chain first-file)
          (= (.getName dir) named) k
          :else (unreadable k :history/misplaced-chain first-file))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} located
  "`answer` about `k`'s chain. A refusal in it that has only the revision
   of the record it is about also gets that record's path."
  [dir k answer]
  (let [{:ledger/keys [revision path]} (when (anomaly/anomaly? answer) (:anomaly/data answer))]
    (cond-> answer
      (and revision (nil? path)) (assoc-in [:anomaly/data :ledger/path] (.getPath (chain-file dir k revision))))))

(defn ^{:stratum 2} listing
  "`k`'s chain as a store verified to revision `after` reads it: the
   revisions listed up to `after`, the record at `after` again (nil at 0),
   and each later revision up to the highest listed, read lazily by name,
   since a listing may omit a file linked while it runs. The refusal when
   the directory cannot be listed or holds a file that is not a record."
  [dir k after]
  (anomaly/let-ok [files (disk/record-files (key-dir dir k))
                   pairs (numbered k files)]
    (let [revisions (mapv first pairs)]
      {:chain/revisions (filterv (partial >= after) revisions)
       :chain/tip (when (pos? after) (disk/read-digested (chain-file dir k after)))
       :chain/records (map (partial read-at dir k) (range (inc after) (inc (or (peek revisions) 0))))})))

(defn ^{:stratum 2} chain-keys
  "The key of every chain under `dir`, or the refusal when `dir` cannot be
   listed, holds anything but chain directories, lock files and the bounded
   probe sidecar (a chain
   that cannot be reached is never skipped), or a chain's first record
   cannot be read or is misplaced."
  [dir]
  (anomaly/let-ok [entries (disk/directory-entries (io/file dir))]
    (if-let [other (first (remove (some-fn directory? lock-file? identity/sidecar?) entries))]
      (unreadable nil :history/stray-file other)
      (let [ks (mapv chain-key (filter directory? entries))]
        (or (first (filter anomaly/anomaly? ks)) (filterv some? ks))))))
