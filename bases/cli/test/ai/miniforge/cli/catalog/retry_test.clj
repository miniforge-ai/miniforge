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
(ns ai.miniforge.cli.catalog.retry-test
  (:require [clojure.test :refer [deftest is use-fixtures]]
            [ai.miniforge.cli.catalog.attempt :as attempt]
            [ai.miniforge.cli.catalog.cycle :as cycle]
            [ai.miniforge.cli.catalog.fixtures :as f]
            [ai.miniforge.cli.catalog.retry :as sut]
            [ai.miniforge.cli.catalog.runtime :as runtime]
            [ai.miniforge.cli.catalog.state :as state]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} original-run "https://github.com/miniforge-ai/miniforge/actions/runs/1")

(def ^{:stratum 0} retry-run "https://github.com/miniforge-ai/miniforge/actions/runs/2")

(def ^{:stratum 0} started "2026-12-08T04:54:33Z")

(defn ^{:stratum 0} candidate [] {:card (f/card) :assessment (f/assessment)})

(defn ^{:stratum 0} now [] "2026-12-08T06:00:00Z")

(defn ^{:stratum 0} no-pr [_] nil)

(defn ^{:stratum 0} checkpoint! [seen ledger record candidate] (swap! seen conj [:checkpoint ledger record candidate]))

(defn ^{:stratum 0} enqueue! [seen candidate record] (swap! seen conj [:enqueue candidate record]) record)

(defn ^{:stratum 0} fresh-validation-window [test-fn]
  (with-redefs [runtime/expired? (constantly false)] (test-fn)))

(defn ^{:stratum 0} fresh-snapshot [failed]
  (let [[catalog packet] (f/snapshot [(f/card) (f/card :id "other" :key "other")]
                                     [(f/assessment :category "new_capability") (f/assessment :id "other")])]
    {:catalog catalog :packet packet :ledger {:schema_version 1 :attempts [failed]}}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} failed-record []
  (let [context {:id (:id (f/record)) :target_repo "miniforge-ai/miniforge" :base_branch "main"
                 :baseline_commit f/target-sha :branch "mf/idea" :run_url original-run}]
    (assoc (attempt/attempt (candidate) context started) :status "failed" :reason "implementation_job_failed")))

(defn ^{:stratum 1} operations [seen]
  {:now now :find-pr no-pr :checkpoint (partial checkpoint! seen) :execute (partial enqueue! seen)})

(defn ^{:stratum 1} new-plan [_config choice timestamp]
  (attempt/attempt choice {:id "new" :baseline_commit f/merged-sha :branch "mf/new" :run_url retry-run} timestamp))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-replay-preserves-provenance-history-and-daily-budget
  (let [record (failed-record)
        request {:schema_version 1 :record (assoc record :status "running") :candidate (candidate)}
        seen (atom [])
        config (state/configuration)
        ledger {:schema_version 1 :attempts [record]}
        opts {:retry-id (:id record) :source "/tmp/source" :run-url retry-run}]
    (with-redefs [runtime/previous-run-completed? (constantly true) sut/original-request! (constantly request)]
      (let [result (sut/retry! (operations seen) config {:ledger ledger} opts)
            [checkpoint queued] @seen
            updated (second checkpoint)]
        (is (= [:checkpoint :enqueue] (mapv first @seen)))
        (is (= (select-keys record sut/immutable-fields) (select-keys result sut/immutable-fields)))
        (is (= "running" (:status result)))
        (is (= retry-run (:run_url result)))
        (is (= original-run (get-in result [:retry_history 0 :run_url])))
        (is (= "implementation_job_failed" (get-in result [:retry_history 0 :reason])))
        (is (= (candidate) (second queued)))
        (is (= 1 (count (:attempts updated))))
        (is (= (cycle/daily-budget-available? config ledger (now))
               (cycle/daily-budget-available? config updated (now))))))))

(deftest ^{:stratum 2} test-replay-refuses-busy-published-or-nonfailed-attempts-before-enqueue
  (let [failed (failed-record)
        opts {:retry-id (:id failed) :source "/tmp/source" :run-url retry-run}]
    (doseq [records [[(assoc failed :status "adopted")] [(assoc failed :pr_number 9)]
                     [(assoc failed :head_commit f/source-sha)]
                     [failed (f/record :id "other" :status "running")] []]]
      (let [seen (atom [])]
        (with-redefs [runtime/previous-run-completed? (constantly true)]
          (is (thrown? Exception (sut/retry! (operations seen) (state/configuration) {:ledger {:attempts records}} opts)))
          (is (empty? @seen)))))))

(deftest ^{:stratum 2} test-request-must-match-original-identity-and-inputs
  (let [record (failed-record)
        request {:schema_version 1 :record record :candidate (candidate)}]
    (is (sut/same-request? record request))
    (doseq [key sut/immutable-fields]
      (is (not (sut/same-request? record (assoc-in request [:record key] "changed")))))
    (doseq [path [[:candidate :card :key] [:candidate :card :repo] [:candidate :card :commit]
                  [:candidate :assessment :target_commit]]]
      (is (not (sut/same-request? record (assoc-in request path "changed")))))
    (is (= "1" (sut/request-run-id (state/configuration) record)))
    (is (thrown? Exception (sut/request-run-id (state/configuration) (assoc record :run_url "https://github.com/other/repo/actions/runs/1"))))))

(deftest ^{:stratum 2} test-incomplete-expired-published-or-changed-request-cannot-claim-recovery
  (let [record (failed-record)
        request {:schema_version 1 :record record :candidate (candidate)}
        opts {:retry-id (:id record) :source "/tmp/source" :run-url retry-run}]
    (doseq [[complete? pr artifact expired?] [[false nil request false] [true (f/pull-request) request false]
                                              [true nil (assoc-in request [:record :baseline_commit] f/source-sha) false]
                                              [true nil request true]]]
      (let [seen (atom [])
            effects (assoc (operations seen) :find-pr (constantly pr))]
        (with-redefs [runtime/previous-run-completed? (constantly complete?)
                      runtime/expired? (constantly expired?)
                      sut/original-request! (constantly artifact)]
          (is (thrown? Exception (sut/retry! effects (state/configuration) {:ledger {:attempts [record]}} opts)))
          (is (empty? @seen)))))))

(deftest ^{:stratum 2} test-fresh-dispatch-preserves-history-and-uses-new-plan
  (let [failed (failed-record)
        seen (atom [])
        opts {:fresh-after-id (:id failed) :source "/tmp/source" :run-url retry-run}
        effects (assoc (operations seen) :now (constantly "2026-12-14T00:00:00Z") :plan new-plan)]
    (with-redefs [runtime/expired? (constantly true) runtime/previous-run-completed? (constantly true)]
      (let [result (sut/fresh! effects (state/configuration) (fresh-snapshot failed) opts)]
        (is (= [:checkpoint :enqueue :checkpoint] (mapv first @seen)))
        (is (= [failed result] (get-in (last @seen) [1 :attempts])))
        (is (= ["new" "idea" f/merged-sha] ((juxt :id :card_key :baseline_commit) result)))))))

(deftest ^{:stratum 2} test-active-lane-refuses-fresh-plan-with-daily-budget-available
  (let [config (state/configuration)
        failed (failed-record)
        busy (f/record :id "other" :card_key "busy" :branch "mf/busy"
                       :started_at started :baseline_commit f/source-sha)
        snapshot (update-in (fresh-snapshot failed) [:ledger :attempts] conj busy)
        ledger (state/checked state/Ledger (:ledger snapshot))
        today "2026-12-14T00:00:00Z"
        seen (atom [])
        effects (assoc (operations seen) :now (constantly today) :plan new-plan)
        opts {:fresh-after-id (:id failed) :source "/tmp/source" :run-url retry-run}]
    (is (cycle/daily-budget-available? config ledger today))
    (is (= busy (attempt/active-attempt ledger)))
    (is (nil? (sut/fresh-candidate (:policy config) snapshot failed)))
    (with-redefs [runtime/expired? (constantly true) runtime/previous-run-completed? (constantly true)]
      (is (thrown? clojure.lang.ExceptionInfo (sut/fresh! effects config snapshot opts))))
    (is (empty? @seen))))

(deftest ^{:stratum 2} test-fresh-never-falls-back-to-other-work
  (let [failed (failed-record)
        snapshot (fresh-snapshot failed)
        seen (atom [])
        opts {:fresh-after-id (:id failed) :source "/tmp/source" :run-url retry-run}
        effects (assoc (operations seen) :now (constantly "2026-12-14T00:00:00Z") :plan new-plan)
        run (fn [effects snapshot opts] (sut/fresh! effects (state/configuration) snapshot opts))]
    (with-redefs [runtime/previous-run-completed? (constantly true)]
      (is (thrown? Exception (run effects snapshot opts)))
      (with-redefs [runtime/expired? (constantly true)]
        (doseq [change [{:pr_number 1} {:head_commit f/source-sha} {:reason "other"} {:status "tabled"}
                        {:source_commit f/target-sha} {:started_at "2026-12-14T00:00:00Z"}]]
          (is (thrown? Exception (run effects (fresh-snapshot (merge failed change)) opts))))
        (doseq [invalid [(assoc snapshot :decisions {:idea {:decision "table"}})
                         (assoc-in snapshot [:packet :review_ids] ["other"])
                         (assoc-in snapshot [:packet :commit] "old")
                         (assoc-in snapshot [:packet :assessments 0 :stale] true)
                         (assoc-in snapshot [:packet :assessments 0 :category] "already_present")
                         (update-in snapshot [:ledger :attempts] conj (assoc failed :id "later"))]]
          (is (thrown? Exception (run effects invalid opts))))
        (is (thrown? Exception (run effects snapshot (assoc opts :retry-id (:id failed)))))
        (is (thrown? Exception (run (assoc effects :find-pr (constantly (f/pull-request))) snapshot opts)))
        (with-redefs [runtime/previous-run-completed? (constantly false)]
          (is (thrown? Exception (run effects snapshot opts)))))
      (is (empty? @seen)))))

(use-fixtures :each fresh-validation-window)
