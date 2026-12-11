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
(ns ai.miniforge.ledger-store.fixtures
  "The ledger-store interface as the store tests call it: export and restore
   take the placement check agent-environment gives them, so these tests
   exercise the same refusals they did before the store moved."
  (:require
   [ai.miniforge.ledger-store.interface :as ledger-store]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} misplaced?
  "agent-environment's lease placement check: the entry's request, or its
   environment's lease, names another tenant, run or task than its key."
  [{:ledger/keys [key entry]}]
  (let [request (:entry/request entry)
        current (get-in entry [:entry/environment :environment/lease])]
    (or (not= key [(:environment/tenant-id request) (:environment/run-id request) (:environment/task-id request)])
        (and (some? current)
             (not= key [(:lease/tenant-id current) (:lease/run-id current) (:lease/task-id current)])))))

(defn ^{:stratum 0} memory-ledger [] (ledger-store/memory-ledger))

(defn ^{:stratum 0} file-ledger [dir] (ledger-store/file-ledger dir))

(defn ^{:stratum 0} journal-ledger [dir] (ledger-store/journal-ledger dir))

(defn ^{:stratum 0} ledger-history [dir k] (ledger-store/ledger-history dir k))

(defn ^{:stratum 0} export-ledger-history!
  [dir file]
  (ledger-store/export-ledger-history! dir file))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} export-ledger!
  [store file]
  (ledger-store/export-ledger! store file misplaced?))

(defn ^{:stratum 1} restore-ledger!
  [store file]
  (ledger-store/restore-ledger! store file misplaced?))

(defn ^{:stratum 1} restore-ledger-history!
  [dir file]
  (ledger-store/restore-ledger-history! dir file misplaced?))
