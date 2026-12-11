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
(ns ai.miniforge.pr-lifecycle.fix-loop-head-test
  "The fix loop pushes only commits its gates read: the gates read the
   fix worktree whatever repository variables this process inherited, a
   session that commits or moves the PR branch is refused, an artifact
   cannot choose the commit the gates measure from, what changes the
   worktree after the session is not pushed, and a commit a failed
   attempt leaves behind is not built on. Real git repositories; the
   session is stubbed, and so are the push and origin's tip of the PR
   branch except where an origin is set up."
  (:require
   [ai.miniforge.pr-lifecycle.fix-head :as fix-head]
   [ai.miniforge.pr-lifecycle.fix-loop :as fix]
   [ai.miniforge.pr-lifecycle.fix-loop-fixtures :refer [git! with-temp-home]]
   [ai.miniforge.pr-lifecycle.fix-trust :as fix-trust]
   [ai.miniforge.release-executor.interface :as release]
   [babashka.fs :as fs]
   [clojure.java.io :as io]
   [clojure.java.shell :as shell]
   [clojure.test :refer [deftest is testing use-fixtures]]))

;; The fix loop records approved configurations and quarantines.
(use-fixtures :each with-temp-home)

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} fake-credential
  "A line the secret gate flags (a quoted value assigned to a name ending
   in _TOKEN), built in pieces so that this source does not match."
  (str "FAKE_TEST" "_TOKEN" "=" \" "not-a-real-token" \" "\n"))

(defn- ^{:stratum 0} write!
  "Write `content` to `path` in `dir`, or delete it when `content` is nil."
  [dir path content]
  (let [file (io/file dir path)]
    (if content
      (do (io/make-parents file) (spit file content))
      (fs/delete file))))

(defn- ^{:stratum 0} after
  "`f`, then `(side-effect)`; returns what `f` returned. Stands in for a
   fix-loop step, to change the worktree right after it."
  [f side-effect]
  (fn [& args]
    (let [result (apply f args)]
      (side-effect)
      result)))

(defn- ^{:stratum 0} push-fix!
  "One review fix for branch fix/x through the fix loop in `dir`, pushed
   to its origin. The session returns `artifact`; `redefs` (var to value)
   replace fix-loop steps. Returns the fix loop's result."
  [dir artifact redefs]
  (with-redefs-fn (merge {#'fix/generate-fix (fn [& _] {:success true :artifact artifact :metrics {}})}
                         redefs)
    #(fix/run-fix-loop {:task/id (random-uuid)} {:pr/id 1 :pr/branch "fix/x"}
                       {:type :review-changes} (fn [& _]) {}
                       :worktree-path dir :max-attempts 1)))

(defn- ^{:stratum 0} run-fix!
  "One review fix for branch fix/x through the fix loop in `dir`, with
   fix/x and its tip on origin at HEAD and HEAD left where it is. The
   session runs `(session)`, which returns the fix artifact; the push only
   sets `pushed`. Returns the fix loop's result."
  [dir session pushed]
  (git! dir "branch" "-f" "fix/x")
  (with-redefs [fix/generate-fix (fn [& _] {:success true :artifact (session) :metrics {}})
                fix-head/remote-tip (fn [path _] {:sha (git! path "rev-parse" "HEAD")})
                release/push-commit! (fn [& _] (reset! pushed true) {:success? true})]
    (fix/run-fix-loop {:task/id (random-uuid)} {:pr/id 1 :pr/branch "fix/x"}
                      {:type :review-changes} (fn [& _]) {}
                      :worktree-path dir :max-attempts 1)))

(defn- ^{:stratum 0} origin!
  "Put `dir` on branch fix/x and give it a bare origin holding that
   branch, with its git configuration, origin added, approved again.
   Returns the origin's path."
  [dir]
  (let [remote (str (fs/create-temp-dir {:prefix "fix-loop-origin-"}))]
    (git! remote "init" "-q" "--bare")
    (git! dir "checkout" "-q" "-B" "fix/x")
    (git! dir "remote" "add" "origin" remote)
    (git! dir "push" "-q" "origin" "fix/x")
    (fix-trust/approve! dir)
    remote))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} repo!
  "A temp git repository with `files` (path to content) committed and the
   identity the fix loop's own commit reads, its git configuration
   approved as a new monitor approves it. The host's excludes file is not
   read."
  [files]
  (let [dir (str (fs/create-temp-dir {:prefix "fix-loop-head-"}))]
    (git! dir "init" "-q")
    (doseq [[k v] {"user.email" "t@example.com" "user.name" "t"
                   "commit.gpgsign" "false" "core.excludesFile" "/dev/null"}]
      (git! dir "config" k v))
    (doseq [[path content] files] (write! dir path content))
    (git! dir "add" "-A")
    (git! dir "commit" "-q" "-m" "base")
    (fix-trust/adopt! dir)
    dir))

(defn- ^{:stratum 1} commit!
  "Write `files` (path to content, nil to delete) in `dir` and commit
   them alone, as an agent's `git commit` would. Returns the new commit."
  [dir files]
  (doseq [[path content] files] (write! dir path content))
  (apply git! dir "add" "--" (keys files))
  (git! dir "commit" "-q" "-m" "agent commit")
  (git! dir "rev-parse" "HEAD"))

(defn- ^{:stratum 1} fix-files!
  "Write `files` (path to content) in `dir`, uncommitted, and return them
   as a fix artifact."
  [dir files]
  (doseq [[path content] files] (write! dir path content))
  {:code/files (vec (for [[path content] files] {:path path :content content :action :create}))})

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} unreadable-head-starts-no-session-test
  (testing "an approved checkout whose git directory is gone: refused at admission, before any session runs"
    (let [dir (repo! {"README" "base\n"})
          sessions (atom 0)
          pushed (atom false)]
      (try
        (fs/delete-tree (fs/path dir ".git"))
        (let [result (run-fix! dir #(do (swap! sessions inc) {:code/files []}) pushed)]
          (is (= :fix-config-unreadable (:reason result)))
          (is (zero? @sessions))
          (is (false? @pushed)))
        (finally (fs/delete-tree dir))))))

(deftest ^{:stratum 2} uncommitted-fix-is-committed-and-pushed-test
  (testing "a session that only writes files: its fix is committed on the commit it started from and pushed"
    (let [dir (repo! {"README" "base\n"})
          head (git! dir "rev-parse" "HEAD")
          pushed (atom false)]
      (try
        (is (:success? (run-fix! dir #(fix-files! dir {"fix.txt" "fixed\n"}) pushed)))
        (is (true? @pushed))
        (is (= head (git! dir "rev-parse" "HEAD^")))
        (is (= "fix.txt" (git! dir "show" "--name-only" "--format=" "HEAD")))
        (finally (fs/delete-tree dir))))))

(deftest ^{:stratum 2} gates-read-the-fix-worktree-under-inherited-git-env-test
  (testing "GIT_DIR and GIT_WORK_TREE name a repository that already holds the credential: the gates still read the fix worktree, and nothing is committed or pushed"
    (let [dir (repo! {"README" "base\n"})
          other (repo! {"settings.txt" fake-credential})
          head (git! dir "rev-parse" "HEAD")
          pushed (atom false)
          ;; The JVM's environment cannot change, so the binding stands in
          ;; for it: every sh call without :env starts from *sh-env*.
          inherited (assoc (into {} (System/getenv))
                           "GIT_DIR" (str other "/.git") "GIT_WORK_TREE" other)]
      (try
        (let [result (shell/with-sh-env inherited
                       (run-fix! dir #(fix-files! dir {"settings.txt" fake-credential}) pushed))]
          (is (false? (:success? result)))
          (is (= head (git! dir "rev-parse" "HEAD")))
          (is (false? @pushed)))
        (finally (fs/delete-tree dir) (fs/delete-tree other))))))

(deftest ^{:stratum 2} session-commits-are-refused-test
  (let [[dir harmless] [(repo! {"README" "base\n"}) (repo! {"README" "base\n"})]]
    (try
      (testing "a session that commits a credential, removes it in a second commit and leaves a harmless fix: refused, naming both commits, and nothing is pushed"
        (let [pushed (atom false)
              added (atom [])
              result (run-fix! dir #(do (swap! added conj (commit! dir {"settings.txt" fake-credential}))
                                        (swap! added conj (commit! dir {"settings.txt" nil}))
                                        (fix-files! dir {"fix.txt" "fixed\n"}))
                               pushed)]
          (is (= :fix-head-moved (:reason result)))
          (is (= @added (:commits result)))
          (is (= (last @added) (git! dir "rev-parse" "HEAD")))
          (is (false? @pushed))))
      (testing "a session commit with no credential is refused as well"
        (let [pushed (atom false)
              result (run-fix! harmless #(do (commit! harmless {"notes.txt" "notes\n"})
                                             (fix-files! harmless {"fix.txt" "fixed\n"}))
                               pushed)]
          (is (= :fix-head-moved (:reason result)))
          (is (false? @pushed))))
      (finally (fs/delete-tree dir) (fs/delete-tree harmless)))))

(deftest ^{:stratum 2} session-moving-the-pr-branch-is-refused-test
  (testing "a session that points the PR branch at a commit holding the credential and puts HEAD back: refused, and nothing is pushed"
    (let [dir (repo! {"README" "base\n"})
          head (git! dir "rev-parse" "HEAD")
          pushed (atom false)
          moved (atom nil)]
      (try
        (let [result (run-fix! dir #(do (git! dir "checkout" "-q" "fix/x")
                                        (reset! moved (commit! dir {"settings.txt" fake-credential}))
                                        (git! dir "checkout" "-q" "-")
                                        (fix-files! dir {"fix.txt" "fixed\n"}))
                               pushed)]
          (is (= :fix-head-moved (:reason result)))
          (is (= [@moved] (:commits result)))
          (is (= head (git! dir "rev-parse" "HEAD")))
          (is (false? @pushed)))
        (finally (fs/delete-tree dir))))))

(deftest ^{:stratum 2} session-switching-head-is-refused-test
  (testing "a session that checks out another branch at the same commit: refused, so no fix lands on a ref the push does not send"
    (let [dir (repo! {"README" "base\n"})
          head (git! dir "rev-parse" "HEAD")
          pushed (atom false)]
      (try
        (let [result (run-fix! dir #(do (git! dir "checkout" "-q" "-b" "other")
                                        (fix-files! dir {"fix.txt" "fixed\n"}))
                               pushed)]
          (is (= :fix-head-moved (:reason result)))
          (is (= [] (:commits result)))
          (is (= head (git! dir "rev-parse" "HEAD")))
          (is (false? @pushed)))
        (finally (fs/delete-tree dir))))))

(deftest ^{:stratum 2} artifact-base-refs-do-not-move-the-gate-base-test
  (testing "an artifact naming a base commit that already holds the credential: the gates measure from the recorded head, and nothing is committed or pushed"
    (let [dir (repo! {"README" "base\n"})
          head (git! dir "rev-parse" "HEAD")
          pushed (atom false)]
      (try
        (let [result (run-fix! dir #(do (git! dir "checkout" "-q" "-b" "side")
                                        (let [side (commit! dir {"settings.txt" fake-credential})]
                                          (git! dir "checkout" "-q" "-")
                                          (assoc (fix-files! dir {"settings.txt" fake-credential})
                                                 :code/base-refs [side])))
                               pushed)]
          (is (false? (:success? result)))
          (is (= head (git! dir "rev-parse" "HEAD")))
          (is (false? @pushed)))
        (finally (fs/delete-tree dir))))))

(deftest ^{:stratum 2} gates-measure-from-the-recorded-head-test
  (testing "commits that land after the session check are still read: a credential committed and removed is not committed on or pushed"
    (let [dir (repo! {"README" "base\n"})
          recorded (let [head (git! dir "rev-parse" "HEAD")] {:head head :branch head})
          pushed (atom false)
          removal (atom nil)]
      (try
        ;; The check sees no change, as with a process the session left running.
        (with-redefs [fix-head/state (constantly recorded)]
          (let [result (run-fix! dir #(do (commit! dir {"settings.txt" fake-credential})
                                          (reset! removal (commit! dir {"settings.txt" nil}))
                                          (fix-files! dir {"fix.txt" "fixed\n"}))
                                 pushed)]
            (is (false? (:success? result)))
            (is (= @removal (git! dir "rev-parse" "HEAD")))
            (is (false? @pushed))))
        (finally (fs/delete-tree dir))))))

(deftest ^{:stratum 2} one-checked-commit-is-pushed-test
  (testing "an uncommitted fix reaches the origin as one commit on the recorded head"
    (let [dir (repo! {"README" "base\n"})
          remote (origin! dir)
          head (git! dir "rev-parse" "HEAD")]
      (try
        (let [result (push-fix! dir (fix-files! dir {"fix.txt" "fixed\n"}) {})]
          (is (:success? result))
          (is (= (:commit-sha result) (git! remote "rev-parse" "fix/x")))
          (is (= head (git! remote "rev-parse" "fix/x^")))
          (is (= "1" (git! remote "rev-list" "--count" (str head "..fix/x")))))
        (finally (fs/delete-tree dir) (fs/delete-tree remote))))))

(deftest ^{:stratum 2} commits-after-the-session-are-not-pushed-test
  (testing "commits that land after the session check and before the fix commit: refused, naming them, and nothing is pushed"
    (let [dir (repo! {"README" "base\n"})
          remote (origin! dir)
          head (git! dir "rev-parse" "HEAD")
          added (atom [])]
      (try
        (let [intrude #(do (swap! added conj (commit! dir {"settings.txt" fake-credential}))
                           (swap! added conj (commit! dir {"settings.txt" nil})))
              result (push-fix! dir (fix-files! dir {"fix.txt" "fixed\n"})
                                {#'fix/apply-fix-to-worktree (after fix/apply-fix-to-worktree intrude)})]
          (is (= :fix-head-moved (:reason result)))
          (is (= (conj @added (git! dir "rev-parse" "HEAD")) (:commits result)))
          (is (= head (git! remote "rev-parse" "fix/x"))))
        (finally (fs/delete-tree dir) (fs/delete-tree remote))))))

(deftest ^{:stratum 2} a-merge-commit-is-not-pushed-test
  (testing "a MERGE_HEAD written after the session makes the fix commit a merge: refused, though its other parent is already in the history"
    (let [dir (repo! {"README" "base\n"})
          _ (commit! dir {"README" "second\n"})
          remote (origin! dir)
          head (git! dir "rev-parse" "HEAD")
          ;; no-ff: otherwise git drops a parent the other already reaches.
          merge-head #(do (spit (io/file dir ".git" "MERGE_HEAD") (str (git! dir "rev-parse" "HEAD~1") "\n"))
                          (spit (io/file dir ".git" "MERGE_MODE") "no-ff"))]
      (try
        (let [result (push-fix! dir (fix-files! dir {"fix.txt" "fixed\n"})
                                {#'fix/apply-fix-to-worktree (after fix/apply-fix-to-worktree merge-head)})]
          (is (= :fix-head-moved (:reason result)))
          (is (= head (git! remote "rev-parse" "fix/x"))))
        (finally (fs/delete-tree dir) (fs/delete-tree remote))))))

(deftest ^{:stratum 2} files-changed-after-the-gates-are-not-pushed-test
  (testing "a fix file rewritten with the credential after the gates read it: the commit fails the gates again, and nothing is pushed"
    (let [dir (repo! {"README" "base\n"})
          remote (origin! dir)
          head (git! dir "rev-parse" "HEAD")
          rewrite #(write! dir "fix.txt" fake-credential)]
      (try
        (let [result (push-fix! dir (fix-files! dir {"fix.txt" "fixed\n"})
                                {#'fix/apply-fix-to-worktree (after fix/apply-fix-to-worktree rewrite)})]
          (is (= :fix-commit-rejected (:reason result)))
          (is (= head (git! remote "rev-parse" "fix/x"))))
        (finally (fs/delete-tree dir) (fs/delete-tree remote))))))

(deftest ^{:stratum 2} push-sends-the-checked-commit-not-the-branch-test
  (testing "the local branch moves to a commit holding the credential just before the push: the origin gets the checked commit"
    (let [dir (repo! {"README" "base\n"})
          remote (origin! dir)
          head (git! dir "rev-parse" "HEAD")
          push fix/push-fix
          move-then-push (fn [& args]
                           (commit! dir {"settings.txt" fake-credential})
                           (apply push args))]
      (try
        (let [result (push-fix! dir (fix-files! dir {"fix.txt" "fixed\n"})
                                {#'fix/push-fix move-then-push})]
          (is (:success? result))
          (is (= (:commit-sha result) (git! remote "rev-parse" "fix/x")))
          (is (= head (git! remote "rev-parse" "fix/x^"))))
        (finally (fs/delete-tree dir) (fs/delete-tree remote))))))

(deftest ^{:stratum 2} a-replace-ref-does-not-hide-commits-test
  (testing "commits land before the fix commit, then a replace ref shows the fix commit's parent as the recorded head: refused, and nothing is pushed"
    (let [dir (repo! {"README" "base\n"})
          remote (origin! dir)
          head (git! dir "rev-parse" "HEAD")
          commit fix/commit-fix
          hidden (fn [& args]
                   (commit! dir {"settings.txt" fake-credential})
                   (commit! dir {"settings.txt" nil})
                   (let [result (apply commit args)]
                     (git! dir "replace" "--graft" (git! dir "rev-parse" "HEAD") head)
                     result))]
      (try
        (let [result (push-fix! dir (fix-files! dir {"fix.txt" "fixed\n"}) {#'fix/commit-fix hidden})]
          (is (= :fix-head-moved (:reason result)))
          (is (= head (git! remote "rev-parse" "fix/x"))))
        (finally (fs/delete-tree dir) (fs/delete-tree remote))))))

(deftest ^{:stratum 2} a-clean-filter-credential-is-not-pushed-test
  (testing "a clean filter in the checkout turns the fix's harmless text into the credential as it is staged: refused, and nothing is pushed"
    (let [dir (repo! {"README" "base\n" ".gitattributes" "fix.txt filter=expand\n"})
          remote (origin! dir)
          head (git! dir "rev-parse" "HEAD")
          credential (fs/create-temp-file {:prefix "fix-loop-filter-"})]
      (try
        (spit (str credential) fake-credential)
        (git! dir "config" "filter.expand.clean" (str "cat '" credential "'"))
        (fix-trust/approve! dir)
        (let [result (push-fix! dir {:code/files [{:path "fix.txt" :content "harmless\n" :action :create}]} {})]
          (is (= :fix-commit-rejected (:reason result)))
          (is (= head (git! remote "rev-parse" "fix/x"))))
        (finally (fs/delete-tree dir) (fs/delete-tree remote) (fs/delete credential))))))

(deftest ^{:stratum 2} a-commit-a-failed-attempt-left-is-not-built-on-test
  (testing "the commit step fails after it commits: the next attempt does not run, the commit is named and left, and nothing is pushed"
    (let [dir (repo! {"README" "base\n"})
          remote (origin! dir)
          head (git! dir "rev-parse" "HEAD")
          sessions (atom 0)
          commit fix/commit-fix
          commit-then-fail (fn [& args]
                             (apply commit args)
                             {:ok? false :error {:code :index-update-failed :message "stub"}})]
      (try
        (let [result (with-redefs [fix/generate-fix (fn [& _]
                                                      (swap! sessions inc)
                                                      {:success true :metrics {}
                                                       :artifact (fix-files! dir {"fix.txt" (str "fix " @sessions "\n")})})
                                   fix/commit-fix commit-then-fail]
                       (fix/run-fix-loop {:task/id (random-uuid)} {:pr/id 1 :pr/branch "fix/x"}
                                         {:type :review-changes} (fn [& _]) {}
                                         :worktree-path dir :max-attempts 2))]
          (is (= 1 @sessions))
          (is (= :fix-head-moved (:reason result)))
          (is (= [(git! dir "rev-parse" "HEAD")] (:commits result)))
          (is (= head (git! dir "rev-parse" "HEAD^")))
          (is (= head (git! remote "rev-parse" "fix/x"))))
        (finally (fs/delete-tree dir) (fs/delete-tree remote))))))
