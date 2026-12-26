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
(ns ai.miniforge.pr-lifecycle.fix-git-integration-test
  "The fix loop's git runs no program the checkout names: not an ext::
   remote's command, even when the checkout's config allows the
   transport, not the fsmonitor core.fsmonitor names, and not a hook that
   a file the config includes defines. Its commit reads HEAD without
   replace refs. Project tests: each builds a real repository, which takes
   longer than a brick test may."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.git-repo-fixtures :refer [branch git! marker-script! pushed-repo! repo!]]
   [ai.miniforge.pr-lifecycle.fix-head :as fix-head]
   [ai.miniforge.pr-lifecycle.fix-loop :as fix]
   [ai.miniforge.release-executor.interface :as release]
   [babashka.fs :as fs]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} repo-with-unrelated-change
  "A temp repository with a.txt, c.txt and d.txt committed, and d.txt then
   modified outside the fix."
  []
  (let [dir (repo! (fs/create-temp-dir {:prefix "fix-loop-stage-"})
                   {"a.txt" "a.txt\n" "c.txt" "c.txt\n" "d.txt" "d.txt\n"})]
    (spit (str (fs/path dir "d.txt")) "edited by someone else\n")
    dir))

(deftest ^{:stratum 0} an-ext-remote-never-runs-test
  (testing "protocol.ext.allow=always and an ext:: origin: the fix loop's git does not run its command"
    (let [{:keys [base worktree]} (pushed-repo! "fix-loop-")
          script (str (fs/path base "ext.sh"))
          marker (str (fs/path base "ext-ran"))]
      (try
        (marker-script! script marker)
        (git! worktree "config" "protocol.ext.allow" "always")
        (git! worktree "remote" "set-url" "origin" (str "ext::" script))
        (is (nil? (fix-head/git-out worktree (release/local-git-env) "ls-remote" "origin")))
        (is (not (fs/exists? marker)) "fix-head's git")
        (fs/delete-if-exists marker)
        (is (:error (fix-head/remote-tip worktree branch)))
        (is (not (fs/exists? marker)) "the tip the fix loop pins first")
        (fs/delete-if-exists marker)
        (let [head (git! worktree "rev-parse" "HEAD")
              env  (release/local-git-env)
              push (fix/push-fix worktree env head head branch (:objects (fix-head/commit-files worktree env head head)))]
          (is (str/includes? (str (:anomaly/message (dag/unwrap-anomaly push))) "not allowed")))
        (is (not (fs/exists? marker)) "the fix's push")
        (finally (fs/delete-tree base))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} commit-fix-runs-no-fsmonitor-the-config-names-test
  (testing "with core.fsmonitor naming a program, the fix is committed and the program never runs; git's own status then runs it"
    (let [dir (repo-with-unrelated-change)
          tmp (fs/create-temp-dir {:prefix "fix-loop-fsmonitor-"})
          program (fs/path tmp "fsmonitor")
          marker (fs/path tmp "fsmonitor-ran")]
      (try
        (marker-script! program marker)
        (git! dir "config" "core.fsmonitor" (str program))
        (spit (str (fs/path dir "a.txt")) "a2\n")
        (let [result (fix/commit-fix dir {:fix/type :review-changes} branch nil
                                     [{:path "a.txt" :action :modify}])]
          (is (not (fs/exists? marker)))
          (is (dag/ok? result))
          (is (= "M\ta.txt" (git! dir "show" "--name-status" "--format=" "HEAD"))))
        (git! dir "status" "--porcelain")
        (is (fs/exists? marker) "git runs the program, so its absence above means the fix path ran none")
        (finally (fs/delete-tree dir) (fs/delete-tree tmp))))))

(deftest ^{:stratum 1} commit-fix-runs-no-hook-the-config-defines-test
  (doseq [event ["post-index-change" "reference-transaction"]]
    (testing (str "given a fix to a file the config includes, which now defines a " event " hook → nothing is staged or committed, and the hook does not run")
      (let [dir (repo-with-unrelated-change)
            tmp (fs/create-temp-dir {:prefix "fix-loop-hook-"})
            marker (fs/path tmp "hook-ran")
            head (git! dir "rev-parse" "HEAD")]
        (try
          (git! dir "config" "include.path" "../a.txt")
          (spit (str (fs/path dir "a.txt")) (str "[hook \"marker\"]\n\tcommand = touch '" marker "'\n\tevent = " event "\n"))
          (let [result (fix/commit-fix dir {:fix/type :review-changes} branch nil [{:path "a.txt" :action :modify}])]
            (is (= :stage-failed (get-in result [:error :code])))
            (is (not (fs/exists? marker))))
          (spit (str (fs/path dir "a.txt")) "")
          (is (= [head ""] [(git! dir "rev-parse" "HEAD") (git! dir "diff" "--cached" "--name-only")]))
          (finally (fs/delete-tree dir) (fs/delete-tree tmp)))))))

(deftest ^{:stratum 1} commit-fix-reads-head-without-replace-refs-test
  (testing "a replace ref gives HEAD an empty tree and the index is emptied to match it: the fix is refused and HEAD stays, so no commit drops c.txt and d.txt"
    (let [dir (repo-with-unrelated-change)
          head (git! dir "rev-parse" "HEAD")
          empty-tree (git! dir "hash-object" "-t" "tree" "/dev/null")
          stand-in (git! dir "commit-tree" empty-tree "-m" "stand-in")]
      (try
        (git! dir "replace" head stand-in)
        (git! dir "read-tree" "--empty")
        (let [result (fix/commit-fix dir {:fix/type :review-changes} branch nil
                                     [{:path "a.txt" :action :modify}])]
          (is (= :stage-failed (get-in result [:error :code])))
          (is (= head (git! dir "rev-parse" "HEAD"))))
        (finally (fs/delete-tree dir))))))
