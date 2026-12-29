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
(ns ai.miniforge.pr-lifecycle.monitor-batch-head-test
  "The record each handler of one poll's batch gets: the head a handler
   before it pushed, or the record as polled. Drives the monitor through
   run-cycle against a temporary miniforge home, with GitHub stubbed."
  (:require
   [ai.miniforge.config.interface :as mf-config]
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.logging.interface :as log]
   [ai.miniforge.pr-lifecycle.fix-loop :as fix-loop]
   [ai.miniforge.pr-lifecycle.monitor-handlers :as handlers]
   [ai.miniforge.pr-lifecycle.monitor-loop :as monitor-loop]
   [ai.miniforge.pr-lifecycle.monitor-state :as state]
   [ai.miniforge.pr-lifecycle.pr-poller :as poller]
   [babashka.fs :as fs]
   [clojure.test :refer [deftest is testing use-fixtures]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} test-home
  "One temporary miniforge home for this namespace, emptied before each test."
  (str (fs/create-temp-dir {:prefix "mf-pr-monitor-batch-"})))

(defn- ^{:stratum 0} monitor-for
  "A monitor of `repo-slug` with `extra-config`; giving the slug keeps gh
   out of the test."
  [repo-slug extra-config]
  (state/create-monitor (merge {:repo-slug repo-slug :self-author "miniforge[bot]"} extra-config)))

(defn- ^{:stratum 0} review-comment
  "A change request with id `id`, made at second `s`."
  [id s]
  {:comment/id id
   :comment/body "Please rename this function"
   :comment/author "alice"
   :comment/author-association "MEMBER"
   :comment/created-at (format "2026-10-01T00:00:%02dZ" s)
   :comment/type :issue-comment})

(defn- ^{:stratum 0} polled-record
  "The poller's record of PR `pr-number`, at abc123."
  [pr-number]
  {:pr/number pr-number :pr/url (str "https://github.com/acme/app/pull/" pr-number) :pr/title "Test PR"
   :pr/branch "feat/test" :pr/sha "abc123" :pr/updated-at "2026-10-01T00:00:00Z"
   :pr/cross-repository? false})

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} isolated-home
  "Run `run-test` with the test home emptied and as miniforge's home."
  [run-test]
  (fs/delete-tree (fs/path test-home "state"))
  (with-redefs [mf-config/miniforge-home (constantly test-home)]
    (run-test)))

(defn- ^{:stratum 1} cycle-of
  "Run one cycle of a monitor of PR `pr-number` over three change
   requests, `route` standing in for the handlers. Returns the cycle's
   result."
  [pr-number route extra-config]
  (with-redefs [poller/fetch-pr-comments (fn [_ _] (dag/ok {:comments (mapv review-comment [1 2 3] [0 1 2])}))
                poller/post-comment (fn [& _] (dag/ok {:comment-posted true}))
                handlers/route-comment route]
    (monitor-loop/run-cycle (monitor-for "acme/app" (merge {:generate-fn (constantly "patch") :worktree-path "/tmp"}
                                                           extra-config))
                            (polled-record pr-number))))

(deftest ^{:stratum 1} test-a-failed-fix-logs-its-pr-and-comment
  (testing "given a change request whose fix fails → :handler/fix-failed names the PR and the comment"
    (let [[logger logs] (log/collecting-logger)]
      (with-redefs [fix-loop/run-fix-loop (constantly {:success? false :reason :fix-gates-failed})
                    poller/fetch-pr-comments (fn [_ _] (dag/ok {:comments [(review-comment 7 0)]}))
                    poller/post-comment (fn [& _] (dag/ok {:comment-posted true}))]
        (monitor-loop/run-cycle (monitor-for "acme/app" {:generate-fn (constantly "patch") :logger logger
                                                         :worktree-path "/tmp"})
                                (polled-record 45)))
      (is (= [{:pr-number 45 :comment-id 7 :reason :fix-gates-failed}]
             (map #(select-keys (:data %) [:pr-number :comment-id :reason])
                  (filter #(= :handler/fix-failed (:log/event %)) @logs)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-each-handler-of-a-batch-gets-the-head-a-handler-before-it-pushed
  ;; One PR each: the watermark one cycle saves would make the next one's
  ;; comments old.
  (doseq [[pr-number given scripted heads]
          [[42 "no handler returns a commit"
            [{:success? false :reason :fix-gates-failed} {:success? true} {:success? false :reason :handler-threw}]
            ["abc123" "abc123" "abc123"]]
           [43 "a handler that failed with a commit"
            [{:success? false :reason :push-failed :commit-sha "c9"} {:success? false :reason :x} {:success? true}]
            ["abc123" "abc123" "abc123"]]
           [44 "the first pushes c1 and the second c2"
            [{:success? true :commit-sha "c1"} {:success? true :commit-sha "c2"} {:success? false :reason :x}]
            ["abc123" "c1" "c2"]]
           [45 "a handler whose success is the string \"true\", with a commit"
            [{:success? "true" :commit-sha "c1"} {:success? false :reason :x} {:success? true}]
            ["abc123" "abc123" "abc123"]]]]
    (testing (str "given three change requests in one poll, " given " → the handlers see heads " heads
                  ", in comment order, and the cycle's results are the handlers' own, in that order")
      (let [seen   (atom [])
            script (atom scripted)
            route  (fn [_monitor pr-info classified]
                     (swap! seen conj [(get-in classified [:comment :comment/id]) pr-info])
                     (let [[r] @script] (swap! script (comp vec rest)) r))
            result (cycle-of pr-number route {})]
        (is (= [1 2 3] (map first @seen)))
        (is (= heads (map (comp :pr/sha second) @seen)))
        (is (every? #(= (dissoc (polled-record pr-number) :pr/sha) (dissoc (second %) :pr/sha)) @seen)
            "nothing but :pr/sha changes")
        (is (= scripted (:results result)))))))

(use-fixtures :each isolated-home)

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
