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
  "A change-request fix starts only with a generate-fn and a clean
   worktree that has the PR's branch checked out at the polled head, or at
   the fix this monitor pushed on top of it."
  (:require
   [ai.miniforge.agent.interface :as agent]
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.logging.interface :as log]
   [ai.miniforge.pr-lifecycle.fix-loop :as fix-loop]
   [ai.miniforge.pr-lifecycle.fix-loop-fixtures :refer [git-commands unapproved-checkout! with-temp-home]]
   [ai.miniforge.pr-lifecycle.fix-trust :as fix-trust]
   [ai.miniforge.pr-lifecycle.monitor-fix-guard :as sut]
   [ai.miniforge.pr-lifecycle.monitor-handlers :as handlers]
   [ai.miniforge.pr-lifecycle.monitor-state :as state]
   [ai.miniforge.pr-lifecycle.monitor-budget :as budget]
   [ai.miniforge.pr-lifecycle.pr-poller :as poller]
   [ai.miniforge.release-executor.interface :as release]
   [babashka.fs :as fs]
   [babashka.process :as process]
   [clojure.test :refer [deftest is testing use-fixtures]]))

;; A guard on a real checkout records its approved git configuration.
(use-fixtures :each with-temp-home)

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} config
  "Monitor config with a generate-fn that records being called in `calls`."
  [calls]
  {:worktree-path "/repo" :generate-fn (fn [& _] (swap! calls inc) nil)})

(defn ^{:stratum 0} git!
  "Run git in `dir` with a throwaway identity and no signing, without the
   repository variables a git hook exports; return stdout trimmed."
  [dir & args]
  (.trim ^String (:out (apply process/sh {:dir dir :env (release/local-git-env)} "git"
                              "-c" "user.email=t@example.com" "-c" "user.name=t"
                              "-c" "commit.gpgsign=false" args))))

(def ^{:stratum 0} pr-x
  "A PR on branch feat/x polled at commit c1."
  {:pr/number 7 :pr/branch "feat/x" :pr/sha "c1"})

(defn ^{:stratum 0} change-request
  "A classified change-request comment with id `id`."
  [id]
  {:comment {:comment/id id :comment/body "Please rename foo"}})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} temp-repo
  "A git repository on branch feat/x with one commit of README, its git
   configuration approved as a new monitor approves it; returns its
   path."
  []
  (let [dir (str (fs/create-temp-dir))]
    (git! dir "init" "-q" "-b" "feat/x")
    (spit (str dir "/README") "readme")
    (git! dir "add" "README")
    (git! dir "commit" "-q" "-m" "pr head")
    (fix-trust/adopt! dir)
    dir))

(deftest ^{:stratum 1} fix-refusal-test
  (let [calls (atom 0)
        refusal (fn [head pushed & [pr-info]]
                  (with-redefs [fix-trust/admission-refusal! (constantly nil)
                                sut/checked-out-branch (constantly head)
                                sut/dirty? (constantly false)]
                    (:reason (sut/fix-refusal (config calls) (or pr-info pr-x) pushed))))]
    (testing "no generate-fn"
      (is (= :no-generate-fn (:reason (sut/fix-refusal {:worktree-path "/repo"} pr-x nil)))))
    (testing "another branch checked out"
      (is (= :worktree-not-on-pr-branch (refusal {:branch "main" :sha "c1"} nil))))
    (testing "the PR's branch name at another commit: unpublished local work, or a fork's same-named branch"
      (is (= :worktree-not-on-pr-branch (refusal {:branch "feat/x" :sha "local"} nil))))
    (testing "the PR's branch at its polled head"
      (is (nil? (refusal {:branch "feat/x" :sha "c1"} nil))))
    (testing "the PR's branch at the fix this monitor pushed on top of the polled head"
      (is (nil? (refusal {:branch "feat/x" :sha "f1"} "f1"))))
    (testing "git cannot read the checkout"
      (is (= :worktree-not-on-pr-branch (refusal nil nil))))
    (testing "given a recorded push equal to the polled head → no refusal, and no throw"
      (is (nil? (refusal {:branch "feat/x" :sha "c1"} "c1"))))
    (testing "given no polled head and no recorded push → refused, not thrown"
      (is (= :worktree-not-on-pr-branch
             (refusal {:branch "feat/x" :sha "c1"} nil (assoc pr-x :pr/sha nil)))))
    (is (zero? @calls))))

(deftest ^{:stratum 1} pushed-head-test
  (let [state (sut/record-pushed-head {} pr-x "f1")]
    (testing "a push on top of the polled head is remembered for that head"
      (is (= "f1" (sut/pushed-head state pr-x))))
    (testing "a later poll of a new head forgets it"
      (is (nil? (sut/pushed-head state (assoc pr-x :pr/sha "c2")))))
    (testing "another PR has none"
      (is (nil? (sut/pushed-head state (assoc pr-x :pr/number 8)))))))

(deftest ^{:stratum 1} change-request-on-wrong-branch-is-not-fixed-test
  (testing "the handler refuses before spending budget or calling generate-fn, and logs a warning"
    (let [calls (atom 0)
          budget-changed (atom false)
          [logger entries] (log/collecting-logger)
          monitor (atom {:config (assoc (config calls) :logger logger)})]
      (with-redefs [fix-trust/admission-refusal! (constantly nil)
                    sut/checked-out-branch (constantly {:branch "main" :sha "c1"})
                    state/get-or-create-budget (fn [_ pr-number] (budget/create-budget pr-number {}))
                    state/change-budget! (fn [& _] (reset! budget-changed true))]
        (is (= :worktree-not-on-pr-branch
               (:reason (handlers/handle-change-request monitor pr-x (change-request 1))))))
      (is (zero? @calls))
      (is (false? @budget-changed))
      (is (= [[:warn :handler/worktree-not-on-pr-branch]]
             (map (juxt :log/level :log/event) @entries))))))

(deftest ^{:stratum 1} fixes-in-one-cycle-test
  (testing "after a pushed fix, the next change request on the same polled head may build on it; another commit may not"
    (let [head (atom "c1")
          fixes (atom 0)
          monitor (atom {:config (config (atom 0))
                         :evidence {:comments-addressed 0 :fixes-pushed []}})]
      (with-redefs [fix-trust/admission-refusal! (constantly nil)
                    sut/checked-out-branch (fn [_] {:branch "feat/x" :sha @head})
                    sut/dirty? (constantly false)
                    state/get-or-create-budget (fn [_ pr-number] (budget/create-budget pr-number {}))
                    state/change-budget! (fn [_ _ pr-budget f & _] (f pr-budget))
                    fix-loop/run-fix-loop (fn [& _]
                                            (reset! head (str "f" (swap! fixes inc)))
                                            {:success? true :commit-sha @head})
                    poller/post-comment (fn [& _] (dag/ok {:comment-posted true}))]
        (is (:success? (handlers/handle-change-request monitor pr-x (change-request 1))))
        (is (:success? (handlers/handle-change-request monitor pr-x (change-request 2))))
        (reset! head "local")
        (is (= :worktree-not-on-pr-branch
               (:reason (handlers/handle-change-request monitor pr-x (change-request 3)))))
        (is (= 2 @fixes))))))

(deftest ^{:stratum 1} unapproved-checkout-is-refused-before-any-git-test
  (testing "no approved git configuration: refused before the fix lock and in the guard, with no git command, and none is recorded"
    (let [{:keys [base dir]} (unapproved-checkout!)
          calls (atom 0)
          cfg (assoc (config calls) :worktree-path dir)
          pr-info (assoc pr-x :pr/sha (git! dir "rev-parse" "HEAD"))]
      (try
        (let [[reasons commands] (git-commands #(mapv :reason [(sut/record-refusal cfg pr-info)
                                                              (sut/fix-refusal cfg pr-info nil)]))]
          (is (= [:fix-config-unverified :fix-config-unverified] reasons))
          (is (= [] commands)))
        (is (zero? @calls))
        (is (nil? (fix-trust/approved-record dir)))
        (finally (fs/delete-tree base))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} real-checkout-test
  (let [dir (temp-repo)
        pr-sha (git! dir "rev-parse" "HEAD")
        pr-info (assoc pr-x :pr/sha pr-sha)
        guard (fn [pushed] (:reason (sut/fix-refusal {:worktree-path dir :generate-fn (fn [& _])}
                                                     pr-info pushed)))]
    (try
      (testing "branch and commit are read from the checkout"
        (is (= {:branch "feat/x" :sha pr-sha} (sut/checked-out-branch dir)))
        (is (nil? (guard nil))))
      (testing "an untracked file would be committed with the fix"
        (spit (str dir "/notes.txt") "local notes")
        (is (= :worktree-dirty (guard nil)))
        (fs/delete (str dir "/notes.txt")))
      (testing "an uncommitted change to a tracked file would be too"
        (spit (str dir "/README") "edited")
        (is (= :worktree-dirty (guard nil)))
        (git! dir "checkout" "-q" "--" "README")
        (is (nil? (guard nil))))
      (testing "a local commit on top of the PR head that this monitor did not push"
        (git! dir "commit" "-q" "--allow-empty" "-m" "unpushed")
        (is (= :worktree-not-on-pr-branch (guard nil))))
      (testing "the same commit, pushed by this monitor as a fix"
        (is (nil? (guard (git! dir "rev-parse" "HEAD")))))
      (finally (fs/delete-tree dir)))))

(deftest ^{:stratum 2} quarantined-checkout-is-refused-before-any-git-test
  (testing "a quarantined checkout is refused before any git command: git status can run a filter the configuration names"
    (let [dir (temp-repo)
          calls (atom 0)
          pr-info (assoc pr-x :pr/sha (git! dir "rev-parse" "HEAD"))]
      (try
        (fix-trust/quarantine! dir :fix-head-moved {})
        (let [[refusal commands] (git-commands #(sut/fix-refusal (assoc (config calls) :worktree-path dir)
                                                                 pr-info nil))]
          (is (= :fix-quarantined (:reason refusal)))
          (is (= [] commands)))
        (is (zero? @calls))
        (finally (fs/delete-tree dir))))))

(deftest ^{:stratum 2} session-checkpoint-is-not-dirt-test
  (let [dir (temp-repo)
        checkpoint (str (fs/path dir agent/session-checkpoint-path))]
    (try
      ;; A repository that does not ignore .miniforge/, whatever the host's
      ;; global excludes file says.
      (git! dir "config" "core.excludesFile" "/dev/null")
      (fs/create-dirs (fs/parent checkpoint))
      (spit checkpoint "session-1")
      (testing "given only the implementer's untracked session checkpoint → clean"
        (is (false? (sut/dirty? dir))))
      (testing "given a committed checkpoint the next session rewrote → clean"
        (git! dir "add" agent/session-checkpoint-path)
        (git! dir "commit" "-q" "-m" "fix with checkpoint")
        (spit checkpoint "session-2")
        (is (false? (sut/dirty? dir))))
      (testing "given another untracked file as well → dirty"
        (spit (str dir "/notes.txt") "local notes")
        (is (true? (sut/dirty? dir))))
      (testing "given GIT_LITERAL_PATHSPECS in the environment → still dirty"
        (with-redefs [release/local-git-env
                      (constantly (assoc (into {} (System/getenv)) "GIT_LITERAL_PATHSPECS" "1"))]
          (is (true? (sut/dirty? dir)))))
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

(deftest ^{:stratum 2} fix-lock-test
  (let [dir (temp-repo)
        [fixes reserved] [(atom 0) (atom 0)]
        monitor (atom {:config (assoc (config fixes) :worktree-path dir)})
        pr-info (assoc pr-x :pr/sha (git! dir "rev-parse" "HEAD"))
        attempt #(:reason (handlers/route-comment monitor pr-info (assoc (change-request %) :category :change-request)))
        lock (str (fs/path (git! dir "rev-parse" "--absolute-git-dir") sut/lock-file-name))]
    (try
      (with-redefs [state/get-or-create-budget (fn [_ pr-number] (budget/create-budget pr-number {}))
                    state/change-budget! (fn [_ _ pr-budget f & _] (swap! reserved inc) (f pr-budget))
                    fix-loop/run-fix-loop (fn [& _] (swap! fixes inc) {:success? false :reason :stub})]
        (testing "while another holder has the worktree's fix lock, a change request spends no budget and starts no fix"
          (with-open [lock-file (java.io.RandomAccessFile. ^String lock "rw")]
            (.lock (.getChannel lock-file))
            (is (= :worktree-locked (attempt 1))))
          (is (= [0 0] [@fixes @reserved])))
        (testing "once it is free, the next change request runs its fix"
          (is (= :stub (attempt 2)))
          (is (= [1 1] [@fixes @reserved]))))
      (finally (fs/delete-tree dir)))))
