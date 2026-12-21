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
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.file-durability.interface :as durability]
   [ai.miniforge.ledger-store.interface :as ledger-store])
  (:import
   [java.util.concurrent CountDownLatch TimeUnit]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} latch-timeout-ms
  "How long either side of a paused read or write waits, so a broken pause fails rather than hangs."
  5000)

(def ^{:stratum 0} forcing-failed
  "What file-durability returns when it cannot force a file it placed."
  (anomaly/anomaly :unavailable "forcing failed" {}))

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

(defn ^{:stratum 0} journal-ledger [dir] (ledger-store/journal-ledger dir))

(defn ^{:stratum 0} ledger-history [dir k] (ledger-store/ledger-history dir k))

(defn ^{:stratum 0} export-ledger-history!
  [dir file]
  (ledger-store/export-ledger-history! dir file))

(defn ^{:stratum 0} arriving
  "`locked`, shaped like `disk/with-lock` or `disk/with-record-lock`,
   counting down `arrived` before it takes the key's lock. A test then
   knows its callers reached the lock without waiting a fixed time."
  [locked ^CountDownLatch arrived]
  (fn [& args]
    (.countDown arrived)
    (apply locked args)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} arrived?
  "Whether every caller `arrived` counts has reached its key's lock."
  [^CountDownLatch arrived]
  (.await arrived latch-timeout-ms TimeUnit/MILLISECONDS))

(defn ^{:stratum 1} pausing
  "A pause for a write that placed its record: opens `placed`, then waits
   for `resume`, so a test can read while the write holds the lock."
  [^CountDownLatch placed ^CountDownLatch resume]
  (fn []
    (.countDown placed)
    (.await resume latch-timeout-ms TimeUnit/MILLISECONDS)))

(defn ^{:stratum 1} placed-then-failing
  "`real` publish-bytes!, which places and forces the file, reporting a
   forcing failure instead for its first `failures` calls; `on-placed` runs
   before each such report."
  [real failures on-placed]
  (let [left (atom failures)]
    (fn [file bytes publish!]
      (let [published (real file bytes publish!)]
        (if (neg? (swap! left dec)) published (do (on-placed) forcing-failed))))))

(defn ^{:stratum 1} export-ledger!
  [store file]
  (ledger-store/export-ledger! store file misplaced?))

(defn ^{:stratum 1} restore-ledger!
  [store file]
  (ledger-store/restore-ledger! store file misplaced?))

(defn ^{:stratum 1} restore-ledger-history!
  [dir file]
  (ledger-store/restore-ledger-history! dir file misplaced?))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} failing-placements
  "publish-bytes! that places and forces each file, but reports a forcing
   failure for its first `failures` calls."
  [failures]
  (placed-then-failing durability/publish-bytes! failures (fn [])))
