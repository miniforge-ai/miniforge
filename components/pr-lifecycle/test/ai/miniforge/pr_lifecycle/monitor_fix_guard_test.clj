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
(ns ai.miniforge.pr-lifecycle.monitor-fix-guard-test
  "A change-request fix starts only with a generate-fn and the PR's branch
   checked out, clean, in the monitor's worktree."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.fix-loop :as fix-loop]
   [ai.miniforge.pr-lifecycle.monitor-fix-guard :as sut]
   [ai.miniforge.pr-lifecycle.monitor-handlers :as handlers]
   [ai.miniforge.pr-lifecycle.monitor-state :as state]
   [ai.miniforge.pr-lifecycle.monitor-budget :as budget]
   [ai.miniforge.pr-lifecycle.pr-poller :as poller]
   [ai.miniforge.release-executor.interface :as release]
   [babashka.fs :as fs]
   [babashka.process :as process]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} config
  "Monitor config with a generate-fn that records being called in `calls`."
  [calls]
  {:worktree-path "/repo" :generate-fn (fn [& _] (swap! calls inc) nil)})

(defn ^{:stratum 0} git!
  "Run git in `dir` with a throwaway identity and no signing; return stdout trimmed."
  [dir & args]
  (.trim ^String (:out (apply process/sh {:dir dir} "git"
                              "-c" "user.email=t@example.com" "-c" "user.name=t"
                              "-c" "commit.gpgsign=false" args))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} temp-repo
  "A git repository on branch feat/x with one commit of README; returns
   its path."
  []
  (let [dir (str (fs/create-temp-dir))]
    (git! dir "init" "-q" "-b" "feat/x")
    (spit (str dir "/README") "readme")
    (git! dir "add" "README")
    (git! dir "commit" "-q" "-m" "pr head")
    dir))

(deftest ^{:stratum 1} fix-refusal-test
  (let [calls (atom 0)]
    (testing "no generate-fn"
      (is (= :no-generate-fn (:reason (sut/fix-refusal {:worktree-path "/repo"} {:pr/branch "feat/x"} nil)))))
    (testing "another branch checked out"
      (with-redefs [sut/checked-out-branch (constantly {:branch "main" :sha "c1"})]
        (let [refusal (sut/fix-refusal (config calls) {:pr/branch "feat/x" :pr/sha "c1"} nil)]
          (is (false? (:success? refusal)))
          (is (= :worktree-not-on-pr-branch (:reason refusal))))))
    (testing "the PR's branch name at another commit (a fork's same-named branch, or unpushed local work)"
      (with-redefs [sut/checked-out-branch (constantly {:branch "main" :sha "upstream-tip"})]
        (is (= :worktree-not-on-pr-branch
               (:reason (sut/fix-refusal (config calls) {:pr/branch "main" :pr/sha "fork-tip"} nil))))))
    (testing "the PR's branch at its polled head, or at the fix this monitor pushed on top of it"
      (with-redefs [sut/checked-out-branch (constantly {:branch "feat/x" :sha "c2"})
                    sut/dirty? (constantly false)]
        (is (nil? (sut/fix-refusal (config calls) {:pr/branch "feat/x" :pr/sha "c2"} nil)))
        (is (nil? (sut/fix-refusal (config calls) {:pr/branch "feat/x" :pr/sha "c1"} "c2")))))
    (is (zero? @calls))))

(deftest ^{:stratum 1} change-request-on-wrong-branch-is-not-fixed-test
  (testing "the handler refuses before spending budget or calling generate-fn"
    (let [calls (atom 0)
          budget-changed (atom false)
          monitor (atom {:config (config calls)})]
      (with-redefs [sut/checked-out-branch (constantly {:branch "main" :sha "c1"})
                    state/get-or-create-budget (fn [_ pr-number] (budget/create-budget pr-number {}))
                    state/change-budget! (fn [& _] (reset! budget-changed true))]
        (is (= :worktree-not-on-pr-branch
               (:reason (handlers/handle-change-request
                         monitor {:pr/number 7 :pr/branch "feat/x" :pr/sha "c1"}
                         {:comment {:comment/id 1 :comment/body "Please rename foo"}})))))
      (is (zero? @calls))
      (is (false? @budget-changed)))))

(deftest ^{:stratum 1} fixes-in-one-cycle-test
  (testing "after a pushed fix the next change request on the same polled head may build on it; no other commit may"
    (let [head (atom "c1")
          fixes (atom 0)
          monitor (atom {:config (config (atom 0)) :evidence {:comments-addressed 0 :fixes-pushed []}})
          pr-info {:pr/number 7 :pr/branch "feat/x" :pr/sha "c1"}
          fix! #(handlers/handle-change-request monitor pr-info {:comment {:comment/id % :comment/body "Rename foo"}})]
      (with-redefs [sut/checked-out-branch (fn [_] {:branch "feat/x" :sha @head})
                    sut/dirty? (constantly false)
                    state/get-or-create-budget (fn [_ pr-number] (budget/create-budget pr-number {}))
                    state/change-budget! (fn [_ _ pr-budget f & _] (f pr-budget))
                    fix-loop/run-fix-loop (fn [& _] {:success? true :commit-sha (reset! head (str "f" (swap! fixes inc)))})
                    poller/post-comment (fn [& _] (dag/ok {:comment-posted true}))]
        (is (:success? (fix! 1)))
        (is (:success? (fix! 2)))
        (reset! head "local")
        (is (= :worktree-not-on-pr-branch (:reason (fix! 3))))
        (is (= 2 @fixes))
        (is (nil? (sut/pushed-head @monitor (assoc pr-info :pr/sha "f2"))) "a new poll forgets the push")))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} real-checkout-test
  (let [dir (temp-repo)
        pr-sha (git! dir "rev-parse" "HEAD")]
    (try
      (testing "branch and commit are read from the checkout"
        (is (= {:branch "feat/x" :sha pr-sha} (sut/checked-out-branch dir))))
      (testing "an untracked file, or a change to a tracked one, would be committed with the fix"
        (spit (str dir "/notes.txt") "local notes")
        (is (= :worktree-dirty (:reason (sut/fix-refusal {:worktree-path dir :generate-fn (fn [& _])}
                                                         {:pr/branch "feat/x" :pr/sha pr-sha} nil))))
        (fs/delete (str dir "/notes.txt"))
        (spit (str dir "/README") "edited")
        (is (sut/dirty? dir))
        (git! dir "checkout" "-q" "--" "README")
        (is (not (sut/dirty? dir))))
      (testing "a local commit on top of the PR's head that this monitor did not push is refused"
        (git! dir "commit" "-q" "--allow-empty" "-m" "unpushed")
        (is (= :worktree-not-on-pr-branch
               (:reason (sut/fix-refusal {:worktree-path dir :generate-fn (fn [& _])}
                                         {:pr/branch "feat/x" :pr/sha pr-sha} nil)))))
      (testing "the same commit, pushed by this monitor as a fix, is not"
        (is (nil? (sut/fix-refusal {:worktree-path dir :generate-fn (fn [& _])}
                                   {:pr/branch "feat/x" :pr/sha pr-sha} (git! dir "rev-parse" "HEAD")))))
      (finally (fs/delete-tree dir)))))

(deftest ^{:stratum 2} probes-use-the-local-git-env-test
  (testing "git runs in the environment release/local-git-env gives, not this process's own"
    (let [dir (temp-repo)
          other (temp-repo)]
      (try
        (git! other "checkout" "-q" "-b" "other")
        (with-redefs [release/local-git-env
                      (constantly (assoc (into {} (System/getenv)) "GIT_DIR" (str other "/.git")))]
          (is (= "other" (:branch (sut/checked-out-branch dir)))))
        (is (= "feat/x" (:branch (sut/checked-out-branch dir))))
        (finally (fs/delete-tree dir) (fs/delete-tree other))))))
