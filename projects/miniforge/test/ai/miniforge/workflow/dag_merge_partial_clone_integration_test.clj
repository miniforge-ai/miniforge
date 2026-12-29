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
(ns ai.miniforge.workflow.dag-merge-partial-clone-integration-test
  "A multi-parent merge, its landing and the plan's brick probe in a
   partial clone: no step fetches an object the clone lacks, and a step
   that needs one fails. Each row checks the object is still missing
   afterwards, so nothing was fetched through any transport. Real git in
   temp repositories. On a git older than 2.45, which knows neither
   --no-lazy-fetch nor GIT_NO_LAZY_FETCH, every row returns without
   asserting (`with-partial-clone`)."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.workflow.dag-combined-output :as combined-output]
   [ai.miniforge.workflow.dag-orchestrator :as dag-orch]
   [ai.miniforge.workflow.dag-plan :as dag-plan]
   [ai.miniforge.workflow.merge-parent-fixtures :refer [commit-file! run-git!]]
   [ai.miniforge.workflow.messages :as messages]
   [babashka.fs :as fs]
   [clojure.java.shell :as shell]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private lazy-fetch-off?
  "Whether this host's git knows --no-lazy-fetch (git 2.45 or later), the
   check `mf doctor` makes."
  (delay (zero? (:exit (shell/sh "git" "--no-lazy-fetch" "version")))))

(defn ^{:stratum 0} present?
  "Whether the clone at REPO holds the object REV names, without fetching it."
  [repo rev]
  (zero? (:exit (shell/sh "git" "-C" repo "cat-file" "-e" rev
                          :env (assoc (into {} (System/getenv)) "GIT_NO_LAZY_FETCH" "1")))))

(defn ^{:stratum 0} origin!
  "A repository at DIR whose main holds README.md and comp/x/x.clj, with
   branches task-a and task-b off it adding a.txt and b.txt, that serves
   partial clones."
  [dir]
  (run-git! dir "init" "-q" "-b" "main")
  (doseq [[k v] {"user.email" "test@miniforge.ai" "user.name" "miniforge-test" "commit.gpgsign" "false"
                 "uploadpack.allowFilter" "true" "uploadpack.allowAnySHA1InWant" "true"}]
    (run-git! dir "config" k v))
  (commit-file! dir "README.md" "initial\n" "init")
  (commit-file! dir "comp/x/x.clj" "(ns x)\n" "brick")
  (doseq [[branch file] [["task-a" "a.txt"] ["task-b" "b.txt"]]]
    (run-git! dir "checkout" "-q" "-b" branch "main")
    (commit-file! dir file (str branch "\n") branch)
    (run-git! dir "checkout" "-q" "main")))

(defn ^{:stratum 0} merged
  "`merge-parent-branches!` over task-a and task-b in REPO."
  [repo]
  (dag-orch/merge-parent-branches!
   {:execution/repo-path     repo
    :execution/worktree-path repo
    :workflow-id             (str (random-uuid))
    :dag/branch-registry     (atom (reduce-kv dag/register-branch (dag/create-branch-registry)
                                              {:a {:branch "task-a"} :b {:branch "task-b"}}))}
   {:task/id "task-c" :task/deps [:a :b]}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} with-partial-clone
  "Call F with the path of a clone of `origin!` made with FILTER, no
   checkout, and local branches task-a and task-b, and delete both after.
   On a git older than 2.45 (`lazy-fetch-off?`) nothing runs: `present?`
   would itself fetch the object it checks."
  [filter f]
  (when @lazy-fetch-off?
    (let [root   (str (fs/create-temp-dir {:prefix "dag-merge-partial-"}))
          origin (str (fs/file root "origin"))
          clone  (str (fs/file root "clone"))]
      (try
        (fs/create-dirs origin)
        (origin! origin)
        (run-git! root "clone" "-q" "--no-checkout" (str "--filter=" filter) (str "file://" origin) clone)
        (doseq [[k v] {"user.email" "test@miniforge.ai" "user.name" "miniforge-test" "commit.gpgsign" "false"}]
          (run-git! clone "config" k v))
        (run-git! clone "branch" "task-a" "origin/task-a")
        (run-git! clone "branch" "task-b" "origin/task-b")
        (f clone)
        (finally (fs/delete-tree root))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2 :doc "Asserts nothing on a git older than 2.45 (`with-partial-clone`)."} test-a-merge-worktree-whose-files-are-missing-is-not-made
  (testing "given a blob-less clone holding none of the first parent's files → the merge worktree is not made, and they stay missing"
    (with-partial-clone "blob:none"
      (fn [repo]
        (is (false? (present? repo "task-a:a.txt")))
        (let [result (merged repo)]
          (is (= [:anomalies/dag-multi-parent-merge-failed (messages/t :dag.merge/merge-failed-worktree)]
                 [(:anomaly/category result) (:anomaly/message result)]))
          (is (false? (present? repo "task-a:a.txt"))))))))

(deftest ^{:stratum 2 :doc "Asserts nothing on a git older than 2.45 (`with-partial-clone`)."} test-a-merge-that-needs-a-missing-file-fails
  (testing "given a blob-less clone holding the first parent's files but not the second's → the merge fails, and b.txt stays missing"
    (with-partial-clone "blob:none"
      (fn [repo]
        (doseq [path ["README.md" "a.txt" "comp/x/x.clj"]]
          (run-git! repo "cat-file" "-p" (str "task-a:" path)))
        (is (false? (present? repo "task-b:b.txt")))
        (let [result (merged repo)]
          (is (= :anomalies/dag-multi-parent-merge-failed (:anomaly/category result)))
          (is (= (messages/t :dag.merge/merge-failed-fatal {:git-exit 128}) (:anomaly/message result)))
          (is (false? (present? repo "task-b:b.txt"))))))))

(deftest ^{:stratum 2 :doc "Asserts nothing on a git older than 2.45 (`with-partial-clone`)."} test-a-landing-that-needs-a-missing-file-fails
  (testing "given a blob-less checkout of main and combined work whose new file is missing → the landing fails, the checkout is unchanged, and the file stays missing"
    (with-partial-clone "blob:none"
      (fn [repo]
        (run-git! repo "checkout" "-q" "main")
        (is (false? (present? repo "task-a:a.txt")))
        (let [result (combined-output/land! repo {:commit-sha (str/trim (:out (run-git! repo "rev-parse" "task-a")))})]
          (is (str/starts-with? (:anomaly/message result) (messages/t :dag/combined-landing-failed {:error ""})))
          (is (false? (fs/exists? (fs/file repo "a.txt"))))
          (is (false? (present? repo "task-a:a.txt"))))))))

(deftest ^{:stratum 2 :doc "Asserts nothing on a git older than 2.45 (`with-partial-clone`)."} test-a-brick-whose-tree-is-missing-reads-as-absent
  (testing "given a tree-less clone → the plan's probe reads comp/x as absent, and its tree stays missing"
    (with-partial-clone "tree:0"
      (fn [repo]
        (is (false? (present? repo "origin/main:comp")))
        (is (false? ((dag-plan/brick-exists-at repo "origin/main") "comp/x")))
        (is (false? (present? repo "origin/main:comp")))))))

(comment
  (clojure.test/run-tests 'ai.miniforge.workflow.dag-merge-partial-clone-integration-test))
