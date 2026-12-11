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
(ns ai.miniforge.ledger-store.interface.faults
  "Test support: the few operations a caller's tests need to tamper with a
   ledger export the way an operator or a damaged disk might, so they can
   check that restore refuses it, and to watch a journal writer's progress.
   Not for production use."
  (:require
   [ai.miniforge.ledger-store.chain-files :as chain-files]
   [ai.miniforge.ledger-store.disk :as disk]
   [ai.miniforge.ledger-store.transfer :as transfer]
   [clojure.java.io :as io]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} export-format
  "The export format this version writes; a test marks an export as a
   later one with a higher number."
  transfer/export-format)

(defn ^{:stratum 0} export-digest
  "The digest an export carries for `records`, as a forger who recomputes
   it after editing them would write it."
  [records]
  (transfer/digest-of records))

(defn ^{:stratum 0} rewrite-export!
  "Replace the export document in `file` with `(f document)`."
  [file f]
  (disk/write-document! (io/file file) (f (disk/read-document (io/file file)))))

(defn ^{:stratum 0} journal-record-file
  "The file that holds revision `revision` of key `k`'s chain in the journal
   ledger under `dir`, for a test that waits for a writer to publish it."
  [dir k revision]
  (chain-files/chain-file dir k revision))
