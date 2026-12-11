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
(ns ai.miniforge.job-store.conformance-test
  "Both adapters pass the conformance checks: the memory adapter, and the
   ledger adapter on a memory, a file and a journal ledger. The checks catch
   an adapter that breaks the port's guarantees."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-run.interface :as job-run]
   [ai.miniforge.job-store.interface :as job-store]
   [ai.miniforge.job-store.interface.protocol :as protocol]
   [ai.miniforge.job-store.ledger.entries :as entries]
   [ai.miniforge.ledger-store.interface :as ledger-store]
   [ai.miniforge.ledger-store.interface.protocol :as ledger]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.nio.file Files]
   [java.nio.file.attribute FileAttribute]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} core-checks
  #{:create/admits :create/replay-returns-the-run :create/replay-after-appends-returns-the-current-run
    :create/replay-with-another-digest
    :create/conflict-changes-nothing :create/same-key-in-another-scope :create/run-id-taken
    :create/retry-after-a-taken-run-id :create/at-once-admits-each-key-once
    :read/run-and-scope :read/unknown-run :update/applies :update/stale-revision :update/model-refusal-changes-nothing
    :update/one-of-two-racing-writers :history/replays-to-the-hash
    :history/refusals-leave-nothing-uncommitted :list/scoped :list/oldest-first-in-every-scope
    :list/every-prefix-of-a-deep-scope})

(def ^{:stratum 0} crash-checks
  #{:crash/run-unchanged-and-event-uncommitted :crash/orphan-does-not-block-the-winner
    :crash/history-still-replays :crash/create-cut-off-at-each-write :contention/create-gives-up})

(defn ^{:stratum 0} temp-dir []
  (str (Files/createTempDirectory "job-store" (make-array FileAttribute 0))))

(defn ^{:stratum 0} crash!
  "Write `event`'s record for `run`, as an append does, and stop there."
  [s run event]
  (let [k (entries/event-key (:run/id run) (:run/history-hash (job-run/transition run event)))]
    (ledger/write-entry! (:store s) k nil {:job-store/previous (:run/history-hash run) :job-store/event event})))

(defn ^{:stratum 0} failing-nth
  "Ledger `inner`, except that its `n`th write fails as unavailable."
  [inner n]
  (let [writes (atom 0)
        down (anomaly/sub-anomaly :unavailable :anomalies.agent-environment/ledger-unavailable "down" {})]
    (reify ledger/LedgerStore
      (read-entry [_ k] (ledger/read-entry inner k))
      (write-entry! [_ k revision entry] (if (= n (swap! writes inc)) down (ledger/write-entry! inner k revision entry)))
      (entries [_] (ledger/entries inner)))))

(defn ^{:stratum 0} conflicting
  "A memory ledger whose every write loses a race."
  []
  (let [inner (ledger-store/memory-ledger)
        lost (anomaly/sub-anomaly :conflict :anomalies.agent-environment/ledger-conflict "lost" {})]
    (reify ledger/LedgerStore
      (read-entry [_ k] (ledger/read-entry inner k))
      (write-entry! [_ _ _ _] lost)
      (entries [_] (ledger/entries inner)))))

(defn ^{:stratum 0} cut-off-windows
  "The outcomes the create cut-off check saw, one per write it cut off."
  [checks]
  (:check/actual (first (filter #(= :crash/create-cut-off-at-each-write (:check/id %)) checks))))

(defn ^{:stratum 0} failed [checks]
  (set (map :check/id (remove :check/passed? checks))))

(defn ^{:stratum 0} forgetful
  "The memory adapter, except that it keeps no history, knows every run id
   in `run-history` and `uncommitted-events`, and lists a caller's runs as
   its whole tenant's."
  []
  (let [inner (job-store/memory-store)]
    (reify protocol/JobStore
      (create-run! [_ submission] (protocol/create-run! inner submission))
      (read-run [_ run-id] (protocol/read-run inner run-id))
      (list-runs [_ scope] (protocol/list-runs inner (subvec scope 0 1)))
      (append-event! [_ run-id revision event] (protocol/append-event! inner run-id revision event))
      (run-history [_ _] {:job-store/admission {} :job-store/events []})
      (uncommitted-events [_ _] []))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} harness
  "Build a ledger adapter on `(open-ledger dir)` with every fault the
   conformance checks can cause; `dir` is a temp directory, ignored by a
   memory ledger. With `reopen?`, also reopen it over the same directory."
  [open-ledger reopen?]
  (let [dir (temp-dir)
        open #(job-store/ledger-backed-store (open-ledger dir))
        cut-off-at #(job-store/ledger-backed-store (failing-nth (open-ledger (temp-dir)) %))]
    (cond-> {:build open :crash! crash! :cut-off-at cut-off-at
             :contended #(job-store/ledger-backed-store (conflicting))}
      reopen? (assoc :reopen (fn [_] (open))))))

(deftest ^{:stratum 1} memory-adapter-conforms-test
  (let [checks (job-store/check-adapter {:build job-store/memory-store})]
    (is (= core-checks (set (map :check/id checks))))
    (is (empty? (failed checks)))))

(deftest ^{:stratum 1} checks-catch-a-broken-adapter-test
  (testing "a store that loses history and widens scopes fails those checks"
    (is (= #{:history/replays-to-the-hash :update/one-of-two-racing-writers :read/unknown-run :list/scoped
             :list/oldest-first-in-every-scope :list/every-prefix-of-a-deep-scope}
           (failed (job-store/check-adapter {:build forgetful}))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} ledger-adapter-conforms-test
  (doseq [[label open-ledger reopen?] [["memory" (fn [_] (ledger-store/memory-ledger)) false]
                                       ["file" ledger-store/file-ledger true]
                                       ["journal" ledger-store/journal-ledger true]]
          :let [checks (job-store/check-adapter (harness open-ledger reopen?))]]
    (testing (str "on a " label " ledger")
      (is (= (cond-> (into core-checks crash-checks) reopen? (conj :durable/survives-a-reopen))
             (set (map :check/id checks))))
      (is (empty? (failed checks)))
      (is (= 4 (count (cut-off-windows checks))) "claim, two scope lists, run"))))
