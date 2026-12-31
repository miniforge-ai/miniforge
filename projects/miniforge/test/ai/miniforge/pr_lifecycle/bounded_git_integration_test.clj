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
(ns ai.miniforge.pr-lifecycle.bounded-git-integration-test
  "The fix path's local git calls end at their deadline: with the
   repository's config a FIFO no process writes, each step fails soon
   after it instead of waiting for a writer. Staging and the commit start
   git only through bounded-git, and a take-back on an interrupted thread
   still puts files back. Project tests: they wait out deadlines and build
   repositories."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.git-repo-fixtures :refer [branch git! pushed-repo!]]
   [ai.miniforge.pr-lifecycle.bounded-git-config :as git-config]
   [ai.miniforge.pr-lifecycle.fix-head :as fix-head]
   [ai.miniforge.pr-lifecycle.fix-loop :as fix-loop]
   [ai.miniforge.pr-lifecycle.fix-objects :as fix-objects]
   [ai.miniforge.pr-lifecycle.fix-stage :as fix-stage]
   [ai.miniforge.pr-lifecycle.policy-eval.git-dir :as git-dir]
   [ai.miniforge.release-executor.git :as release-git]
   [ai.miniforge.release-executor.interface :as release]
   [babashka.fs :as fs]
   [babashka.process :as process]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} a-fifo-config-ends-each-step-at-its-deadline-test
  (testing "the repository's config a FIFO: git-dir's metadata, fix-head's reads and remote tip, the checked object read and staging each fail at the deadline"
    (let [{:keys [base worktree]} (pushed-repo! "bounded-git-fifo-")
          head    (git! worktree "rev-parse" "HEAD")
          env     (release/local-git-env)
          config  (str (fs/path worktree ".git" "config"))
          started (System/currentTimeMillis)]
      (try
        (fs/delete config)
        (process/sh "mkfifo" config)
        (with-redefs [git-config/timeout-ms              500
                      release-git/config-list-timeout-ms 500]
          (is (nil? (git-dir/metadata (str (fs/canonicalize worktree)))))
          (is (nil? (fix-head/git-out worktree env "rev-parse" "HEAD")))
          (is (str/includes? (str (:error (fix-head/remote-tip worktree branch))) "could not read where a push to origin goes")
              "the read of origin's push target stopped at its deadline, not a destination mismatch")
          (is (:timed-out? (release-git/remote-branch-sha! worktree branch nil git-dir/hooks-disabled-args))
              "the read under remote-tip is stopped at its deadline")
          (is (nil? (fix-objects/read-commit worktree env head)))
          (is (:error (fix-stage/stage-files! worktree [{:path "a.txt" :action :modify}] env))))
        (is (< (- (System/currentTimeMillis) started) 20000) "no step waited for a writer")
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 0} staging-and-the-commit-run-no-git-outside-bounded-git-test
  (testing "with process/shell and process/sh made to throw, staging, the commit, HEAD's move and the tracked-path check still succeed"
    (let [{:keys [base worktree]} (pushed-repo! "bounded-git-calls-")
          root      (str (fs/canonicalize worktree))
          env       (release/local-git-env)
          unbounded (fn [& _] (throw (ex-info "git run outside bounded-git" {})))]
      (try
        (git! root "config" "commit.gpgSign" "false")
        (spit (str (fs/path root "a.txt")) "changed\n")
        (with-redefs [process/shell unbounded process/sh unbounded]
          (let [staged (fix-stage/stage-files! root [{:path "a.txt" :action :modify}] env)
                built  (fix-stage/commit-tree! root env staged "fix")]
            (is (nil? (:error staged)))
            (is (dag/ok? (dag/when-let-ok [{commit :data} built] (fix-stage/move-head! root env commit))))
            (is (true? (git-dir/tracked-exactly? root (str (fs/path root "a.txt")))))))
        (is (= "changed" (git! root "show" "HEAD:a.txt")))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 0} a-take-back-on-an-interrupted-thread-puts-files-back-test
  (testing "a fix taken back on an interrupted thread still gets its file back, and the flag is set again afterwards"
    (let [{:keys [base worktree]} (pushed-repo! "bounded-git-take-back-")
          root   (str (fs/canonicalize worktree))
          file   (str (fs/path root "a.txt"))
          before (fix-loop/fix-file-bytes root {:code/files [{:path "a.txt"}]})]
      (try
        (spit file "FIX\n")
        (.interrupt (Thread/currentThread))
        (fix-loop/take-back-fix! root before)
        ;; `is` evaluates its form first, so this reads the flag before `is` can clear it.
        (is (Thread/interrupted))
        (is (= "init\n" (slurp file)))
        (finally
          (Thread/interrupted)
          (fs/delete-tree base))))))
