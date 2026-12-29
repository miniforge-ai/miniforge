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
(ns ai.miniforge.workflow.dag-merge-deadline-integration-test
  "A multi-parent task's merge runs its host git under the run's deadline
   (N11 §2.2): `merge-parents` binds it, and `merge-git/run-git` stops git
   there, and a merge's cleanup past the deadline still removes its
   worktree. Here, not in the workflow component: it starts git
   processes and waits for a deadline."
  (:require
   [ai.miniforge.release-executor.interface :as release]
   [ai.miniforge.subprocess.interface :as subprocess]
   [ai.miniforge.workflow.dag-merge :as dag-merge]
   [ai.miniforge.workflow.dag-merge-attempt :as dag-merge-attempt]
   [ai.miniforge.workflow.dag-merge-git :as merge-git]
   [ai.miniforge.workflow.dag-sub-workflow :as dag-sub-workflow]
   [ai.miniforge.workflow.messages :as messages]
   [babashka.fs :as fs]
   [clojure.java.shell :as shell]
   [clojure.test :refer [deftest is testing use-fixtures]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :dynamic true} *repo*
  "The fresh repository `git-by` runs git in, not the checkout's own."
  nil)

(def ^{:stratum 0 :private true} multi-parent-task
  {:task/id :c :task/deps [:a :b]})

(def ^{:stratum 0 :private true} ahead-ms
  "How far ahead the first call's deadline is: time for `git --version`."
  10000)

(def ^{:stratum 0 :private true} refused-within-ms
  "The most a call past its deadline may take: it starts no git."
  1000)

(def ^{:stratum 0 :private true} hang-deadline-ms
  "The time a hanging git step is given before its deadline."
  300)

(def ^{:stratum 0 :private true} hang-seconds
  "How long the hanging step would sleep if nothing stopped it."
  30)

(def ^{:stratum 0 :private true} stopped-within-ms
  "The most the hanging call may take: far less than `hang-seconds`."
  5000)

(def ^{:stratum 0 :private true} full-grace-left-ms
  "Time left for a git step whose stop gets the whole configured grace
   (2 s) for each of its three waits: four times that."
  8000)

(def ^{:stratum 0 :private true} short-left-ms
  "Time left for a git step whose stop gets a quarter of it per wait:
   less than the configured grace."
  400)

(def ^{:stratum 0 :private true} under-grace-left-ms
  "Time left less than the configured stop grace (2 s): a quarter of it,
   375 ms, is ample for `git --version`."
  1500)

(def ^{:stratum 0 :private true} scheduling-slack-ms
  "How far past its deadline a stopped git step may end: the time to list,
   signal and reap its processes, not the stop's waits, which come out of
   the time left."
  1000)

(def ^{:stratum 0 :private true} cleanup-sleep
  "How long, in sh's `sleep` seconds, a git step's SIGTERM handler takes:
   it ends well inside the grace."
  "0.3")

(def ^{:stratum 0 :private true} run-deadline-ms
  "A run's deadline, as its context carries it."
  1234)

(defn- ^{:stratum 0} git!
  "Git ARGS in DIR for the test's setup, with a test identity and no
   signing. Returns its stdout; a failure fails the setup."
  [dir & args]
  (let [{:keys [exit out err]} (apply shell/sh "git" "-C" (str dir)
                                      "-c" "user.name=Merge Test" "-c" "user.email=merge-test@example.invalid"
                                      "-c" "commit.gpgsign=false" args)]
    (when-not (zero? exit) (throw (ex-info err {:args args})))
    out))

(defn- ^{:stratum 0} registered-worktrees
  "The worktrees REPO's git still records under .git/worktrees."
  [repo]
  (let [admin (fs/path repo ".git" "worktrees")]
    (if (fs/exists? admin) (mapv str (fs/list-dir admin)) [])))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} git-by
  "`merge-git/run-git` ARGS in `*repo*` under DEADLINE-MS, and its milliseconds."
  [deadline-ms & args]
  (let [started (System/currentTimeMillis)
        result  (binding [merge-git/*deadline-ms* deadline-ms]
                  (apply merge-git/run-git (str *repo*) args))]
    [result (- (System/currentTimeMillis) started)]))

(defn- ^{:stratum 1} repo-fixture
  "Run F with `*repo*` bound to a fresh repository."
  [f]
  (fs/with-temp-dir [repo {:prefix "merge-git-deadline-"}]
    (git! repo "init" "-q")
    (git! repo "config" "commit.gpgsign" "false")
    (binding [*repo* repo] (f))))

(defn- ^{:stratum 1} deadline-seen-by-the-merge
  "The `merge-git/*deadline-ms*` a multi-parent task's merge runs under,
   for a parent run CONTEXT."
  [context]
  (let [seen (atom ::unset)]
    (with-redefs [dag-merge/merge-parent-branches! (fn [_ _] (reset! seen merge-git/*deadline-ms*) {})]
      (dag-sub-workflow/task-sub-opts context multi-parent-task))
    @seen))

(deftest ^{:stratum 1} test-a-merge-cleanup-past-the-deadline-removes-the-worktree-and-its-registration
  (testing "given a merge worktree and a run deadline already passed → cleanup
            removes its directory and git's record of it"
    (let [repo     (fs/create-temp-dir {:prefix "merge-cleanup-"})
          worktree (str (fs/path repo "merge-worktree"))]
      (try
        (git! repo "init" "-q")
        (git! repo "commit" "-q" "--allow-empty" "-m" "base")
        (git! repo "worktree" "add" "-q" "--detach" worktree "HEAD")
        (is (= 1 (count (registered-worktrees repo))))
        (binding [merge-git/*deadline-ms* (dec (System/currentTimeMillis))]
          (dag-merge-attempt/cleanup-worktree! (str repo) worktree))
        (is (not (fs/exists? worktree)))
        (is (empty? (registered-worktrees repo)))
        (finally (fs/delete-tree repo))))))

(deftest ^{:stratum 1} test-a-merge-past-the-deadline-lists-no-config
  (testing "given a passed run deadline → preparing the parents starts no
            config listing, and the first read gives its deadline failure"
    (let [repo    (fs/create-temp-dir {:prefix "merge-preflight-"})
          started (atom 0)]
      (try
        (git! repo "init" "-q")
        (let [registry {:a {:branch "task-a"} :b {:branch "task-b"}}
              result   (with-redefs [release/repository-config-keys (fn [& _] (swap! started inc) {:success? true})]
                         (binding [merge-git/*deadline-ms* (dec (System/currentTimeMillis))]
                           (dag-merge-attempt/prepare-effective-parents (str repo) registry [:a :b] "task-c" :git-merge)))]
          (is (zero? @started))
          (is (= :anomalies/dag-multi-parent-branch-unresolvable (:anomaly/category result)))
          (is (= (messages/t :dag.merge/git-deadline-passed) (:git/stderr result))))
        (finally (fs/delete-tree repo))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-merge-git-ends-at-the-deadline
  (let [now (System/currentTimeMillis)]
    (testing "given a deadline ahead → git runs as before"
      (let [[{:keys [exit out]}] (git-by (+ now ahead-ms) "--version")]
        (is (zero? exit))
        (is (re-find #"git version" out))))
    (testing "given a passed deadline → git is not started"
      (let [started       (atom 0)
            [result took] (with-redefs [subprocess/run-bounded (fn [& _] (swap! started inc) {:outcome :exited})]
                            (git-by (dec now) "--version"))]
        (is (zero? @started))
        (is (= {:exit -1 :out "" :err (messages/t :dag.merge/git-deadline-passed)} result))
        (is (< took refused-within-ms))))
    (testing "given less time left than the stop's grace → git still gets a quarter of it to run"
      (let [[{:keys [exit out]}] (git-by (+ (System/currentTimeMillis) under-grace-left-ms) "--version")]
        (is (zero? exit))
        (is (re-find #"git version" out))))
    (testing "given a git step that hangs → it is stopped at the deadline"
      (let [[{:keys [exit err]} took] (git-by (+ (System/currentTimeMillis) hang-deadline-ms)
                                              "-c" (str "alias.hang=!sleep " hang-seconds) "hang")]
        (is (= -1 exit))
        (is (= (messages/t :dag.merge/git-deadline-passed) err))
        (is (< took stopped-within-ms) "stopped at the deadline, not after the sleep")))))

(deftest ^{:stratum 2} test-merge-git-that-ignores-sigterm-is-killed-by-the-deadline
  (doseq [left-ms [full-grace-left-ms short-left-ms]]
    (testing (str "given a git step whose processes ignore SIGTERM, " left-ms " ms before its
                   deadline → it is killed by the deadline")
      (let [deadline (+ (System/currentTimeMillis) left-ms)
            [{:keys [exit err]}] (git-by deadline "-c" (str "alias.stubborn=!trap '' TERM; sleep " hang-seconds)
                                         "stubborn")
            ended    (System/currentTimeMillis)]
        (is (= -1 exit))
        (is (= (messages/t :dag.merge/git-deadline-passed) err))
        (is (<= ended (+ deadline scheduling-slack-ms)) "the grace comes out of the time left")))))

(deftest ^{:stratum 2} test-merge-git-gets-sigterm-and-time-to-clean-up-before-the-deadline
  (testing "given a git step that cleans up on SIGTERM → its cleanup runs, and it ends by the deadline"
    (let [dir      (fs/create-temp-dir {:prefix "merge-git-term-"})
          marker   (fs/path dir "cleaned")
          handler  (str "sleep " cleanup-sleep "; echo cleaned > \"" marker "\"; exit 0")]
      (try
        (let [deadline (+ (System/currentTimeMillis) full-grace-left-ms)
              [{:keys [exit]}] (git-by deadline "-c" (str "alias.tidy=!trap '" handler "' TERM; sleep "
                                                          hang-seconds " & wait")
                                       "tidy")
              ended    (System/currentTimeMillis)]
          (is (= -1 exit))
          (is (fs/exists? marker) "SIGKILL waited for the SIGTERM handler")
          (is (<= ended (+ deadline scheduling-slack-ms))))
        (finally (fs/delete-tree dir))))))

(deftest ^{:stratum 2} test-the-merge-runs-under-the-runs-deadline
  (testing "given a run with a deadline → the merge runs under it, and given none → under none"
    (is (= run-deadline-ms
           (deadline-seen-by-the-merge {:execution/time-limit {:time-limit-ms 1 :deadline-ms run-deadline-ms}})))
    (is (nil? (deadline-seen-by-the-merge {})))))

(use-fixtures :once repo-fixture)

(comment
  (clojure.test/run-tests 'ai.miniforge.workflow.dag-merge-deadline-integration-test))
