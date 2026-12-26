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
   cannot choose the commit the gates measure from, commits that land
   after the session check are still read, malformed Clojure, in the
   artifact or on disk, is refused by the syntax gate, the fix commit's
   only parent is the head it was built on and it is not recorded when
   HEAD moved meanwhile, what changes the worktree after the session is
   not pushed, the commit pushed is the one the fix loop built, and a
   commit a failed attempt leaves behind is not built on. Real git
   repositories; the session is stubbed, and so,
   except where an origin is set up, are origin's tip of the PR branch
   and the push."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.fix-head :as fix-head]
   [ai.miniforge.pr-lifecycle.fix-loop :as fix]
   [ai.miniforge.pr-lifecycle.fix-loop-fixtures :refer [git!]]
   [ai.miniforge.pr-lifecycle.fix-stage :as fix-stage]
   [ai.miniforge.pr-lifecycle.messages :as messages]
   [ai.miniforge.pr-lifecycle.policy-eval.fs :as policy-fs]
   [ai.miniforge.logging.interface :as log]
   [ai.miniforge.release-executor.interface :as release]
   [babashka.fs :as fs]
   [clojure.java.io :as io]
   [clojure.java.shell :as shell]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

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

(defn- ^{:stratum 0} staging-filter!
  "Points `dir`'s clean filter `expand` at a program outside the checkout
   that stages the file `out` in place of its input, with `out` holding
   `content`. Writing `out` later changes what the filter stages while the
   git config stays as it was. Returns the temp dir holding both."
  [dir content]
  (let [tmp (fs/create-temp-dir {:prefix "fix-loop-filter-"})
        out (fs/path tmp "out")
        program (fs/path tmp "expand")]
    (spit (str out) content)
    (spit (str program) (str "#!/bin/sh\nexec cat '" out "'\n"))
    (fs/set-posix-file-permissions program "rwx------")
    (git! dir "config" "filter.expand.clean" (str program))
    tmp))

(defn- ^{:stratum 0} git-in!
  "Trimmed stdout of `git args` in `dir`, with `input` on its stdin."
  [dir input & args]
  (str/trim (:out (apply shell/sh "git" (concat args [:in input :dir (str dir) :env (release/local-git-env)])))))

(defn- ^{:stratum 0} tag-entry!
  "Point `path` in `dir`'s index lock file at an annotated tag on
   README's blob whose message is `message`, keeping a file's mode, as a
   process that rewrites the lock between staging and the commit could."
  [dir path message]
  (git! dir "-c" "tag.gpgSign=false" "tag" "-a" "-m" message "t-entry" (git! dir "rev-parse" "HEAD:README"))
  (shell/sh "git" "update-index" "--cacheinfo" (str "100644," (git! dir "rev-parse" "t-entry") "," path)
            :dir (str dir)
            :env (assoc (release/local-git-env) "GIT_INDEX_FILE" (str (fs/path dir ".git" "index.lock")))))

(defn- ^{:stratum 0} after
  "`f`, then `(side-effect)` after its first call only; returns what `f`
   returned. Stands in for a fix-loop step, to change the worktree right
   after it."
  [f side-effect]
  (let [done? (atom false)]
    (fn [& args]
      (let [result (apply f args)]
        (when (compare-and-set! done? false true)
          (side-effect))
        result))))

(defn- ^{:stratum 0} before
  "`f`, with `(side-effect)` run before its first call only. Stands in
   for a fix-loop step, to change the worktree right before it."
  [f side-effect]
  (let [done? (atom false)]
    (fn [& args]
      (when (compare-and-set! done? false true)
        (side-effect))
      (apply f args))))

(defn- ^{:stratum 0} push-fix!
  "One review fix for branch fix/x through the fix loop in `dir`, pushed
   to its origin. The session returns `artifact`; `redefs` (var to value)
   replace fix-loop steps. Returns the fix loop's result."
  [dir artifact redefs]
  (with-redefs-fn (merge {#'fix/generate-fix (constantly {:success true :artifact artifact :metrics {}})}
                         redefs)
    #(fix/run-fix-loop {:task/id (random-uuid)} {:pr/id 1 :pr/branch "fix/x"}
                       {:type :review-changes} (fn [& _]) {}
                       :worktree-path dir :max-attempts 1)))

(defn- ^{:stratum 0} run-fix!
  "One review fix for branch fix/x through the fix loop in `dir`, with
   fix/x and its tip on origin at HEAD and HEAD left where it is. fix/x is
   moved to HEAD only when it is not checked out, where git refuses to
   move it. Origin's tip is HEAD as read here, once. The session runs
   `(session)`, which returns the fix artifact; the push only sets
   `pushed`. `context` (default {}) is the fix loop's context, and
   `attempts` (default 1) its attempt limit. Returns its result."
  [dir session pushed & [context attempts]]
  (when-not (= "fix/x" (git! dir "branch" "--show-current"))
    (git! dir "branch" "-f" "fix/x"))
  (let [tip (git! dir "rev-parse" "HEAD")]
    (with-redefs [fix/generate-fix (fn [& _] {:success true :artifact (session) :metrics {}})
                  fix-head/remote-tip (fn [_ _] {:sha tip})
                  release/push-commit! (fn [& _] (reset! pushed true) {:success? true})]
      (fix/run-fix-loop {:task/id (random-uuid)} {:pr/id 1 :pr/branch "fix/x"}
                        {:type :review-changes} (fn [& _]) (or context {})
                        :worktree-path dir :max-attempts (or attempts 1)))))

(defn- ^{:stratum 0} origin!
  "Put `dir` on branch fix/x and give it a bare origin holding that
   branch. Returns the origin's path."
  [dir]
  (let [remote (str (fs/create-temp-dir {:prefix "fix-loop-origin-"}))]
    (git! remote "init" "-q" "--bare")
    (git! dir "checkout" "-q" "-B" "fix/x")
    (git! dir "remote" "add" "origin" remote)
    (git! dir "push" "-q" "origin" "fix/x")
    remote))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} credential-commits
  "The files of two commits: the first adds `fake-credential`, the second
   removes it, leaving a clean tree with the credential in its history."
  [{"settings.txt" fake-credential} {"settings.txt" nil}])

(defn- ^{:stratum 1} repo!
  "A temp git repository with `files` (path to content) committed and the
   identity the fix loop's own commit reads. The host's excludes file is
   not read."
  [files]
  (let [dir (str (fs/create-temp-dir {:prefix "fix-loop-head-"}))]
    (git! dir "init" "-q")
    (doseq [[k v] {"user.email" "t@example.com" "user.name" "t"
                   "commit.gpgsign" "false" "core.excludesFile" "/dev/null"}]
      (git! dir "config" k v))
    (doseq [[path content] files] (write! dir path content))
    (git! dir "add" "-A")
    (git! dir "commit" "-q" "-m" "base")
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

(defn- ^{:stratum 1} syntax-refusal!
  "Run one fix in the repository `dir` whose session does `(session)`,
   then delete `dir`. Returns [gates committed? pushed? message status]:
   the gates the fix loop's warning names, whether HEAD moved, whether
   the push ran, the warning's text, and `git status` after the run."
  [dir session]
  (let [head (git! dir "rev-parse" "HEAD")
        pushed (atom false)
        [logger entries] (log/collecting-logger {:min-level :trace})]
    (try
      (run-fix! dir session pushed {:logger logger})
      (let [warnings (filter #(= :fix/gates-failed (:log/event %)) @entries)]
        [(set (mapcat #(get-in % [:data :gates]) warnings))
         (not= head (git! dir "rev-parse" "HEAD"))
         @pushed
         (str/join "\n" (map :log/message warnings))
         (git! dir "status" "--porcelain")])
      (finally (fs/delete-tree dir)))))

(defn- ^{:stratum 1} gate-refusal!
  "Run one fix in `dir` whose session does `(session)`, logging to a
   collecting logger. Returns [result gates message]: the loop's result,
   and the gates and text of its :fix/gates-failed warnings."
  [dir session pushed]
  (let [[logger entries] (log/collecting-logger {:min-level :trace})
        result (run-fix! dir session pushed {:logger logger})
        warnings (filter #(= :fix/gates-failed (:log/event %)) @entries)]
    [result (set (mapcat #(get-in % [:data :gates]) warnings)) (str/join "\n" (map :log/message warnings))]))

(deftest ^{:stratum 1} unreadable-head-starts-no-session-test
  (testing "outside a git repository the fix is refused before any session runs"
    (let [dir (str (fs/create-temp-dir {:prefix "fix-loop-head-"}))
          sessions (atom 0)
          pushed (atom false)]
      ;; A .git file naming no repository: git stops here instead of
      ;; looking for one above the temporary directory.
      (spit (io/file dir ".git") "gitdir: no-such-repository\n")
      (try
        (let [result (run-fix! dir #(do (swap! sessions inc) {:code/files []}) pushed)]
          (is (= :fix-head-unreadable (:reason result)))
          (is (zero? @sessions))
          (is (false? @pushed)))
        (finally (fs/delete-tree dir))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} unreadable-origin-starts-no-session-test
  (testing "a checkout with no origin: no tip to measure from, so no session runs"
    (let [dir (repo! {"README" "base\n"})
          sessions (atom 0)]
      (try
        (git! dir "branch" "-f" "fix/x")
        (let [result (with-redefs [fix/generate-fix (fn [& _]
                                                      (swap! sessions inc)
                                                      {:success true :artifact {:code/files []} :metrics {}})]
                       (fix/run-fix-loop {:task/id (random-uuid)} {:pr/id 1 :pr/branch "fix/x"}
                                         {:type :review-changes} (fn [& _]) {}
                                         :worktree-path dir :max-attempts 1))]
          (is (= :fix-head-unreadable (:reason result)))
          (is (re-find #"fix/x on origin cannot be read" (str (:error result))))
          (is (zero? @sessions)))
        (finally (fs/delete-tree dir))))))

(deftest ^{:stratum 2} no-branch-on-origin-starts-no-session-test
  (testing "origin has no such branch: no tip to measure from, so no session runs"
    (let [dir (repo! {"README" "base\n"})
          origin (str (fs/create-temp-dir {:prefix "fix-loop-origin-"}))
          sessions (atom 0)]
      (try
        (git! origin "init" "-q" "--bare")
        (git! dir "remote" "add" "origin" origin)
        (git! dir "branch" "-f" "fix/x")
        (let [result (with-redefs [fix/generate-fix (fn [& _]
                                                      (swap! sessions inc)
                                                      {:success true :artifact {:code/files []} :metrics {}})]
                       (fix/run-fix-loop {:task/id (random-uuid)} {:pr/id 1 :pr/branch "fix/x"}
                                         {:type :review-changes} (fn [& _]) {}
                                         :worktree-path dir :max-attempts 1))]
          (is (= :fix-head-unreadable (:reason result)))
          (is (re-find #"origin has no branch fix/x" (str (:error result))))
          (is (zero? @sessions)))
        (finally (fs/delete-tree dir) (fs/delete-tree origin))))))

(deftest ^{:stratum 2} an-unreadable-file-refuses-the-fix-test
  (testing "a file the fix names cannot be read before the apply: the fix is not applied, committed or pushed, and the loop returns"
    (let [dir (repo! {"src/a.clj" "(ns a)\n"})
          head (git! dir "rev-parse" "HEAD")
          pushed (atom false)
          resolve-path policy-fs/safe-worktree-path
          calls (atom 0)
          [logger entries] (log/collecting-logger {:min-level :trace})]
      (try
        ;; The first resolve runs inside the read before the apply. Its
        ;; throw stands for Files/readAllBytes failing on a file the user
        ;; cannot read, which no test can count on (root reads any file).
        ;; Every later resolve is the real one.
        (let [result (with-redefs [policy-fs/safe-worktree-path
                                   (fn [& args]
                                     (if (= 1 (swap! calls inc))
                                       (throw (java.nio.file.AccessDeniedException. "src/a.clj"))
                                       (apply resolve-path args)))]
                       (run-fix! dir (constantly {:code/files [{:path "src/a.clj" :content "(ns b)\n" :action :modify}]})
                                 pushed {:logger logger}))]
          (is (= :max-attempts-exceeded (:reason result)))
          (is (false? @pushed))
          (is (= head (git! dir "rev-parse" "HEAD")) "nothing is committed")
          (is (= "" (git! dir "status" "--porcelain")) "src/a.clj is not rewritten")
          (is (= [["src/a.clj"]] (keep #(when (= :fix/prior-unreadable (:log/event %)) (get-in % [:data :files])) @entries))
              "the refusal is logged with the files the fix names"))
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
        (let [[result gates message] (shell/with-sh-env inherited
                                       (gate-refusal! dir #(fix-files! dir {"settings.txt" fake-credential}) pushed))]
          (is (false? (:success? result)))
          (is (= #{:no-secrets} gates))
          (is (str/includes? message "settings.txt:1") "the finding is the fix worktree's file")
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
        (let [[result gates message] (gate-refusal! dir #(do (git! dir "checkout" "-q" "-b" "side")
                                                            (let [side (commit! dir {"settings.txt" fake-credential})]
                                                              (git! dir "checkout" "-q" "-")
                                                              (assoc (fix-files! dir {"settings.txt" fake-credential})
                                                                     :code/base-refs [side])))
                                                    pushed)]
          (is (false? (:success? result)))
          (is (= #{:no-secrets} gates))
          (is (str/includes? message "settings.txt:1"))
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
          (let [added (atom nil)
                [result gates message] (gate-refusal! dir #(do (reset! added (commit! dir {"settings.txt" fake-credential}))
                                                              (reset! removal (commit! dir {"settings.txt" nil}))
                                                              (fix-files! dir {"fix.txt" "fixed\n"}))
                                                      pushed)]
            (is (false? (:success? result)))
            (is (= #{:no-secrets} gates))
            (is (str/includes? message (str "settings.txt:1 (" (subs @added 0 12) ")")) "found in the commit that added it")
            (is (= @removal (git! dir "rev-parse" "HEAD")))
            (is (false? @pushed))))
        (finally (fs/delete-tree dir))))))

(deftest ^{:stratum 2} malformed-clojure-in-the-artifact-is-refused-test
  (testing "an artifact entry with malformed Clojure: the syntax gate refuses it, it is taken back, nothing is committed or pushed"
    (let [dir (repo! {"src/a.clj" "(ns a)\n"})
          [gates committed? pushed? message status]
          (syntax-refusal! dir (fn [] {:code/files [{:path "src/bad.clj" :content "(defn broken [" :action :create}]}))]
      (is (contains? gates :syntax))
      (is (str/includes? message "src/bad.clj:") "the reader's error names the file")
      (is (= "" status) "the refused fix is not left written")
      (is (false? committed?))
      (is (false? pushed?)))))

(deftest ^{:stratum 2} malformed-clojure-on-disk-is-refused-test
  (doseq [artifact-path [nil "notes.txt"]]
    (testing (str "a session that wrote malformed Clojure the artifact (:artifact/path " artifact-path ") does not "
                  "list: the syntax gate refuses it, nothing is committed or pushed")
      (let [dir (repo! {"README" "base\n"})
            [gates committed? pushed? message]
            (syntax-refusal! dir (fn []
                                   (write! dir "src/bad.clj" "(defn broken [")
                                   (cond-> (fix-files! dir {"fix.txt" "fixed\n"})
                                     artifact-path (assoc :artifact/path artifact-path))))]
        (is (contains? gates :syntax))
        (is (str/includes? message "src/bad.clj:") "the reader's error names the file on disk")
        (is (false? committed?))
        (is (false? pushed?))))))

(deftest ^{:stratum 2} a-refused-attempt-does-not-fail-the-repair-test
  (testing "attempt 1 writes and submits malformed Clojure and is refused; attempt 2 submits the same file valid, unwritten: it is committed and pushed"
    (let [dir (repo! {"README" "base\n"})
          calls (atom 0)
          pushed (atom false)
          session #(if (= 1 (swap! calls inc))
                     (fix-files! dir {"src/a.clj" "(defn broken ["})
                     {:code/files [{:path "src/a.clj" :content "(ns a)\n" :action :create}]})]
      (try
        (let [result (run-fix! dir session pushed {} 2)]
          (is (= 2 @calls))
          (is (:success? result))
          (is (true? @pushed))
          (is (= "(ns a)" (str/trim (git! dir "show" "HEAD:src/a.clj")))))
        (finally (fs/delete-tree dir))))))

(deftest ^{:stratum 2} a-refused-fix-is-taken-back-test
  (doseq [[refused last-file] [[:by-a-gate {:path "src/new.clj" :content "(defn broken [" :action :create}]
                               [:by-a-failed-write {:path "no-dir/x.clj" :content "(ns x)\n" :action :create}]]]
    (testing (str "a fix refused " (name refused) " after it rewrote, deleted and created files and deleted a "
                  "directory, then made it a file: each is put back, the deleted file with its mode, nothing committed or pushed")
      (let [dir (doto (repo! {"src/a.clj" "(ns a)\n" "run.sh" "echo hi\n" "lib/f.clj" "(ns f)\n"})
                  (-> (fs/path "run.sh") (fs/set-posix-file-permissions "rwxr-xr-x"))
                  (git! "commit" "-qam" "mode")
                  (-> (git! "ls-files" "-s" "run.sh") (str/starts-with? "100755") assert))
            [gates committed? pushed? _ status]
            (syntax-refusal! dir (fn [] {:code/files [{:path "src/a.clj" :content "(ns a)\n(def b 1)\n" :action :modify}
                                                      {:path "run.sh" :action :delete}
                                                      {:path "lib/f.clj" :action :delete}
                                                      {:path "lib" :action :delete}
                                                      {:path "lib" :content "now a file\n" :action :create}
                                                      last-file]}))]
        (is (= (= :by-a-gate refused) (contains? gates :syntax)))
        (is (= "" status))
        (is (false? committed?))
        (is (false? pushed?))))))

(deftest ^{:stratum 2} a-fix-whose-gate-throws-is-taken-back-test
  (testing "a gate that throws an Error after the fix is applied: the fix is taken back, and the Error goes on"
    (let [dir (repo! {"src/a.clj" "(ns a)\n"})]
      (try
        (with-redefs [fix/check-fix (fn [& _] (throw (StackOverflowError.)))]
          (is (thrown? StackOverflowError
                       (run-fix! dir (constantly {:code/files [{:path "src/a.clj" :content "(ns b)\n" :action :modify}]})
                                 (atom false)))))
        (is (= "" (git! dir "status" "--porcelain")))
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
        (let [intrude #(swap! added into (mapv (partial commit! dir) credential-commits))
              result (push-fix! dir (fix-files! dir {"fix.txt" "fixed\n"})
                                {#'fix/check-fix (after fix/check-fix intrude)})]
          (is (= :fix-head-moved (:reason result)))
          (is (= (conj @added (git! dir "rev-parse" "HEAD")) (:commits result)))
          (is (= head (git! remote "rev-parse" "fix/x"))))
        (finally (fs/delete-tree dir) (fs/delete-tree remote))))))

(deftest ^{:stratum 2} a-merge-head-does-not-make-the-fix-a-merge-test
  (testing "a MERGE_HEAD written after the session, naming a commit already in the history, is not read: the fix commit's only parent is the recorded head"
    (let [dir (repo! {"README" "base\n"})
          _ (commit! dir {"README" "second\n"})
          remote (origin! dir)
          head (git! dir "rev-parse" "HEAD")
          older-line (str (git! dir "rev-parse" "HEAD~1") "\n")
          ;; no-ff: otherwise git drops a parent the other already reaches.
          merge-head #(run! (partial apply write! dir) {".git/MERGE_HEAD" older-line ".git/MERGE_MODE" "no-ff"})]
      (try
        (let [result (push-fix! dir (fix-files! dir {"fix.txt" "fixed\n"})
                                {#'fix/check-fix (after fix/check-fix merge-head)})]
          (is (:success? result))
          (is (= (str (:commit-sha result) " " head)
                 (git! remote "rev-list" "--parents" "-n" "1" "fix/x")))
          (is (fs/exists? (fs/path dir ".git" "MERGE_HEAD")) "the merge state stays for the operator"))
        (finally (fs/delete-tree dir) (fs/delete-tree remote))))))

(deftest ^{:stratum 2} a-head-moved-before-the-fix-is-recorded-is-refused-test
  (doseq [step [#'fix-stage/stage-files! #'fix-stage/commit-tree!]]
    (testing (str "a commit lands on HEAD after " (:name (meta step)) " and before HEAD moves to the fix commit: the fix is not recorded, that commit is left, and nothing is pushed")
      (let [dir (repo! {"README" "base\n"})
            remote (origin! dir)
            head (git! dir "rev-parse" "HEAD")
            landed (atom nil)
            built (atom nil)
            ;; The fix holds the index lock, so the commit is made without the index.
            land #(reset! landed (git! dir "commit-tree" "HEAD^{tree}" "-p" head "-m" "agent commit"))
            intrude #(git! dir "update-ref" "HEAD" (land))
            building (comp (partial reset! built) fix-stage/commit-tree!)
            steps {#'fix-stage/stage-files! fix-stage/stage-files! #'fix-stage/commit-tree! building}]
        (try
          (let [result (push-fix! dir (fix-files! dir {"fix.txt" "fixed\n"})
                                  (update steps step after intrude))]
            (is (:commit-sha (dag/unwrap-or @built nil)) "the fix commit was built; moving HEAD to it failed")
            (is (false? (:success? result)))
            (is (= @landed (git! dir "rev-parse" "HEAD")))
            (is (= head (git! remote "rev-parse" "fix/x")))
            (is (= "" (git! dir "diff" "--cached" "--name-only")) "the staged fix is not installed as the index")
            (is (not (fs/exists? (fs/path dir ".git" "index.lock")))))
          (finally (fs/delete-tree dir) (fs/delete-tree remote)))))))

(deftest ^{:stratum 2} the-commit-built-is-the-one-pushed-test
  (testing "right after HEAD moves to the fix commit, it moves on to a commit on the recorded head with the fix's files and the credential in its message: the fix commit is pushed, not that one"
    (let [dir (repo! {"README" "base\n"})
          remote (origin! dir)
          head (git! dir "rev-parse" "HEAD")
          swap #(git! dir "update-ref" "HEAD"
                      (git! dir "commit-tree" "HEAD^{tree}" "-p" head "-m" fake-credential))]
      (try
        (let [result (push-fix! dir (fix-files! dir {"fix.txt" "fixed\n"})
                                {#'fix-stage/move-head! (after fix-stage/move-head! swap)})]
          (is (:success? result))
          (is (= (:commit-sha result) (git! remote "rev-parse" "fix/x")))
          (is (not (str/includes? (git! remote "log" "-1" "--format=%B" "fix/x") "not-a-real-token"))))
        (finally (fs/delete-tree dir) (fs/delete-tree remote))))))

(deftest ^{:stratum 2} files-changed-after-the-gates-are-not-pushed-test
  (testing "a fix file rewritten with the credential after the gates read it: the commit fails the gates again, and nothing is pushed"
    (let [dir (repo! {"README" "base\n"})
          remote (origin! dir)
          head (git! dir "rev-parse" "HEAD")
          rewrite #(write! dir "fix.txt" fake-credential)]
      (try
        (let [result (push-fix! dir (fix-files! dir {"fix.txt" "fixed\n"})
                                {#'fix/check-fix (after fix/check-fix rewrite)})]
          (is (= :fix-commit-rejected (:reason result)))
          (is (= head (git! remote "rev-parse" "fix/x"))))
        (finally (fs/delete-tree dir) (fs/delete-tree remote))))))

(deftest ^{:stratum 2} push-sends-the-checked-commit-not-the-branch-test
  (testing "the local branch moves to a commit holding the credential just before the push: the origin gets the checked commit"
    (let [dir (repo! {"README" "base\n"})
          remote (origin! dir)
          head (git! dir "rev-parse" "HEAD")
          move-then-push (before fix/push-fix #(commit! dir {"settings.txt" fake-credential}))]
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
          intrude #(run! (partial commit! dir) credential-commits)
          graft #(git! dir "replace" "--graft" (git! dir "rev-parse" "HEAD") head)
          hidden (before (after fix/commit-fix graft) intrude)]
      (try
        (let [result (push-fix! dir (fix-files! dir {"fix.txt" "fixed\n"}) {#'fix/commit-fix hidden})]
          (is (= :fix-head-moved (:reason result)))
          (is (= head (git! remote "rev-parse" "fix/x"))))
        (finally (fs/delete-tree dir) (fs/delete-tree remote))))))

(deftest ^{:stratum 2} a-graft-does-not-hide-commits-test
  (testing "commits land before the fix commit, then a graft shows the fix commit's parent as the recorded head: refused, and nothing is pushed"
    (let [dir (repo! {"README" "base\n"})
          remote (origin! dir)
          head (git! dir "rev-parse" "HEAD")
          intruders (atom nil)
          intrude #(reset! intruders (mapv (partial commit! dir) credential-commits))
          graft #(write! dir ".git/info/grafts" (str (git! dir "rev-parse" "HEAD") " " head "\n"))
          hidden (before (after fix/commit-fix graft) intrude)]
      (try
        (let [result (push-fix! dir (fix-files! dir {"fix.txt" "fixed\n"}) {#'fix/commit-fix hidden})]
          (is (= :fix-head-moved (:reason result)))
          (is (= @intruders (take 2 (:commits result))) "the refusal names the commits the graft hides")
          (is (= head (git! remote "rev-parse" "fix/x"))))
        (finally (fs/delete-tree dir) (fs/delete-tree remote))))))

(deftest ^{:stratum 2} a-clean-filter-credential-is-not-pushed-test
  (testing "a clean filter whose output changes after the gates read the fix stages the credential for its harmless text: the commit's files fail the gates, and nothing is pushed"
    (let [dir (repo! {"README" "base\n" ".gitattributes" "fix.txt filter=expand\n"})
          remote (origin! dir)
          head (git! dir "rev-parse" "HEAD")
          tmp (staging-filter! dir "harmless\n")
          switch #(spit (str (fs/path tmp "out")) fake-credential)]
      (try
        (let [result (push-fix! dir {:code/files [{:path "fix.txt" :content "harmless\n" :action :create}]}
                                {#'fix/check-fix (after fix/check-fix switch)})]
          (is (= :fix-commit-rejected (:reason result)))
          (is (= head (git! remote "rev-parse" "fix/x"))))
        (finally (fs/delete-tree dir) (fs/delete-tree remote) (fs/delete-tree tmp))))))

(deftest ^{:stratum 2} a-clean-filter-syntax-error-is-not-pushed-test
  (testing "a clean filter whose output changes after the gates read the fix stages malformed Clojure for its valid text: only the commit's files show it, and nothing is pushed"
    (let [dir (repo! {"README" "base\n" ".gitattributes" "fix.clj filter=expand\n"})
          remote (origin! dir)
          head (git! dir "rev-parse" "HEAD")
          tmp (staging-filter! dir "(ns fixed)\n")
          switch #(spit (str (fs/path tmp "out")) "(ns broken")]
      (try
        (let [result (push-fix! dir {:code/files [{:path "fix.clj" :content "(ns fixed)\n" :action :create}]}
                                {#'fix/check-fix (after fix/check-fix switch)})]
          (is (= :fix-commit-rejected (:reason result)))
          (is (= head (git! remote "rev-parse" "fix/x"))))
        (finally (fs/delete-tree dir) (fs/delete-tree remote) (fs/delete-tree tmp))))))

(deftest ^{:stratum 2} a-commit-whose-files-cannot-be-read-is-not-pushed-test
  (testing "the files of the fix commit cannot be read: refused as unreadable, and nothing is pushed"
    (let [dir (repo! {"README" "base\n"})
          remote (origin! dir)
          head (git! dir "rev-parse" "HEAD")]
      (try
        (let [result (push-fix! dir (fix-files! dir {"fix.txt" "fixed\n"})
                                {#'fix-head/commit-files (constantly nil)})]
          (is (= :fix-commit-rejected (:reason result)))
          (is (= (git! dir "rev-parse" "HEAD") (:unpushed-commit result)))
          (is (str/includes? (str (:error result))
                             (messages/system-t :fix/commit-unreadable {:sha (:unpushed-commit result)})))
          (is (= head (git! remote "rev-parse" "fix/x"))))
        (finally (fs/delete-tree dir) (fs/delete-tree remote))))))

(deftest ^{:stratum 2} a-tag-in-place-of-a-file-is-not-pushed-test
  (testing "the index lock rewritten before the commit so the fix file names an annotated tag on a harmless blob, the credential in the tag's message: refused as unreadable, and nothing is pushed"
    (let [dir (repo! {"README" "base\n"})
          remote (origin! dir)
          head (git! dir "rev-parse" "HEAD")
          retag #(tag-entry! dir "fix.txt" fake-credential)]
      (try
        (let [result (push-fix! dir (fix-files! dir {"fix.txt" "fixed\n"})
                                {#'fix-stage/commit-tree! (before fix-stage/commit-tree! retag)})]
          (is (= "tag" (git! dir "cat-file" "-t" (str (:unpushed-commit result) ":fix.txt")))
              "the fix commit's entry names the tag")
          (is (= :fix-commit-rejected (:reason result)))
          (is (str/includes? (str (:error result))
                             (messages/system-t :fix/commit-unreadable {:sha (:unpushed-commit result)})))
          (is (= head (git! remote "rev-parse" "fix/x"))))
        (finally (fs/delete-tree dir) (fs/delete-tree remote))))))

(deftest ^{:stratum 2} commit-files-reads-each-entry-by-its-id-test
  (testing "a commit whose tree holds two entries named fix.txt, the second with the credential: both are read"
    (let [dir (repo! {"README" "base\n"})
          head (git! dir "rev-parse" "HEAD")
          harmless (git-in! dir "harmless\n" "hash-object" "-w" "--stdin")
          credential (git-in! dir fake-credential "hash-object" "-w" "--stdin")
          tree (git-in! dir (str "100644 blob " (git! dir "rev-parse" "HEAD:README") "\tREADME\n"
                                 "100644 blob " harmless "\tfix.txt\n"
                                 "100644 blob " credential "\tfix.txt\n")
                        "mktree")
          commit (git! dir "commit-tree" tree "-p" head "-m" "fix")]
      (try
        (let [files (:files (fix-head/commit-files dir (release/local-git-env) head commit))]
          (is (= ["fix.txt" "fix.txt"] (mapv :path files)))
          (is (= ["harmless\n" fake-credential] (mapv :content files))))
        (finally (fs/delete-tree dir))))))

(deftest ^{:stratum 2} commit-files-reads-an-executable-and-a-link-test
  (testing "a commit adding an executable file and a symbolic link: both are read"
    (let [dir (repo! {"README" "base\n"})
          head (git! dir "rev-parse" "HEAD")
          script (git-in! dir "echo fixed\n" "hash-object" "-w" "--stdin")
          target (git-in! dir "README" "hash-object" "-w" "--stdin")
          tree (git-in! dir (str "100644 blob " (git! dir "rev-parse" "HEAD:README") "\tREADME\n"
                                 "120000 blob " target "\tlink\n"
                                 "100755 blob " script "\trun.sh\n")
                        "mktree")
          commit (git! dir "commit-tree" tree "-p" head "-m" "fix")]
      (try
        (is (= [["link" "README"] ["run.sh" "echo fixed\n"]]
               (mapv (juxt :path :content) (:files (fix-head/commit-files dir (release/local-git-env) head commit)))))
        (finally (fs/delete-tree dir))))))

(deftest ^{:stratum 2} commit-files-reads-a-gitlink-a-gitmodules-hides-test
  (testing "a commit with a gitlink that a .gitmodules in the worktree marks ignore = all: the commit is unreadable"
    (let [dir (repo! {"README" "base\n"})
          head (git! dir "rev-parse" "HEAD")
          harmless (git-in! dir "harmless\n" "hash-object" "-w" "--stdin")
          tree (git-in! dir (str "100644 blob " (git! dir "rev-parse" "HEAD:README") "\tREADME\n"
                                 "100644 blob " harmless "\tfix.txt\n"
                                 "160000 commit " head "\tsub\n")
                        "mktree")
          commit (git! dir "commit-tree" tree "-p" head "-m" "fix")]
      (try
        (write! dir ".gitmodules" "[submodule \"sub\"]\n\tpath = sub\n\turl = ./sub\n\tignore = all\n")
        (is (nil? (fix-head/commit-files dir (release/local-git-env) head commit)))
        (finally (fs/delete-tree dir)))))
  (testing "a commit with a gitlink that names a blob: the commit is unreadable, not read as that blob"
    (let [dir (repo! {"README" "base\n"})
          head (git! dir "rev-parse" "HEAD")
          harmless (git-in! dir "harmless\n" "hash-object" "-w" "--stdin")]
      (try
        ;; mktree refuses a gitlink naming a blob; the index takes one
        (git! dir "update-index" "--add" "--cacheinfo" (str "160000," harmless ",sub"))
        (let [commit (git! dir "commit-tree" (git! dir "write-tree") "-p" head "-m" "fix")]
          (is (= "160000" (first (str/split (git! dir "ls-tree" commit "sub") #" "))))
          (is (nil? (fix-head/commit-files dir (release/local-git-env) head commit))))
        (finally (fs/delete-tree dir))))))

(deftest ^{:stratum 2} a-failed-push-is-not-reported-as-pushed-test
  (testing "the push of the checked commit fails: the loop ends with git's error, the commit is left, and the origin is unchanged"
    (let [dir (repo! {"README" "base\n"})
          remote (origin! dir)
          head (git! dir "rev-parse" "HEAD")]
      (try
        (let [result (push-fix! dir (fix-files! dir {"fix.txt" "fixed\n"})
                                {#'release/push-commit! (constantly {:success? false :error "stub push error"})})]
          (is (false? (:success? result)))
          (is (= :fix-push-failed (:reason result)))
          (is (str/includes? (str (:error result)) "stub push error"))
          (is (= (git! dir "rev-parse" "HEAD") (:unpushed-commit result)))
          (is (false? (:push-outcome-unknown? result)))
          (is (= head (git! remote "rev-parse" "fix/x"))))
        (finally (fs/delete-tree dir) (fs/delete-tree remote)))))
  (testing "the push is stopped at its deadline: the loop ends as :fix-push-failed, saying the push may have reached origin"
    (let [dir (repo! {"README" "base\n"})
          remote (origin! dir)]
      (try
        (let [stopped {:success? false :error "stub push deadline" :timed-out? true}
              result (push-fix! dir (fix-files! dir {"fix.txt" "fixed\n"})
                                {#'release/push-commit! (constantly stopped)})]
          (is (= :fix-push-failed (:reason result)))
          (is (true? (:push-outcome-unknown? result)))
          (is (str/includes? (str (:error result)) "may have reached origin"))
          (is (str/includes? (str (:error result)) "stub push deadline")))
        (finally (fs/delete-tree dir) (fs/delete-tree remote)))))
  (testing "the push is interrupted: the loop ends the same way"
    (let [dir (repo! {"README" "base\n"})
          remote (origin! dir)]
      (try
        (let [stopped {:success? false :error "java.lang.InterruptedException" :interrupted? true}
              result (push-fix! dir (fix-files! dir {"fix.txt" "fixed\n"})
                                {#'release/push-commit! (constantly stopped)})]
          (is (= :fix-push-failed (:reason result)))
          (is (true? (:push-outcome-unknown? result)))
          (is (str/includes? (str (:error result)) "may have reached origin"))
          (is (str/includes? (str (:error result)) "java.lang.InterruptedException")))
        (finally (fs/delete-tree dir) (fs/delete-tree remote))))))

(deftest ^{:stratum 2} a-fix-made-with-head-detached-at-the-base-is-pushed-by-its-id-test
  (testing "HEAD detached at the base: the fix commit reaches origin's PR branch, and the local PR branch stays at the base"
    (let [dir (repo! {"README" "base\n"})
          remote (origin! dir)
          head (git! dir "rev-parse" "HEAD")]
      (try
        (git! dir "checkout" "-q" "--detach" head)
        (let [result (push-fix! dir (fix-files! dir {"fix.txt" "fixed\n"}) {})]
          (is (:success? result))
          (is (= (:commit-sha result) (git! remote "rev-parse" "fix/x")))
          (is (= head (git! dir "rev-parse" "fix/x"))))
        (finally (fs/delete-tree dir) (fs/delete-tree remote))))))

(deftest ^{:stratum 2} a-commit-a-failed-attempt-left-is-not-built-on-test
  (testing "with the PR branch checked out, the commit step commits and then fails once: the next attempt finds HEAD past the pinned tip, stops as :fix-head-moved naming that commit, starts no second session and pushes nothing"
    (let [dir        (doto (repo! {"src/a.clj" "(ns a)\n"}) (git! "checkout" "-q" "-b" "fix/x"))
          pushed     (atom false)
          sessions   (atom 0)
          left       (atom nil)
          commit-fix fix/commit-fix]
      (try
        ;; Only the first commit step fails, after it commits; a later one
        ;; is the real commit, so a second session would be committed and
        ;; pushed.
        (let [result (with-redefs [fix/commit-fix (fn [worktree-path & more]
                                                    (if @left
                                                      (apply commit-fix worktree-path more)
                                                      (do (reset! left (commit! worktree-path {"src/a.clj" "(ns b)\n"}))
                                                          (dag/err :index-update-failed "the index was not updated after the commit"))))]
                       (run-fix! dir #(let [n (swap! sessions inc)]
                                        {:code/files [{:path "src/a.clj" :content (if (= 1 n) "(ns b)\n" "(ns c)\n")
                                                       :action :modify}]})
                                 pushed {} 2))]
          (is (= 1 @sessions) "no session starts on the commit the first attempt left")
          (is (= :fix-head-moved (:reason result)))
          (is (= [@left] (:commits result)))
          (is (= @left (git! dir "rev-parse" "fix/x")) "the commit is left on the PR branch for the operator")
          (is (false? @pushed)))
        (finally (fs/delete-tree dir))))))

(deftest ^{:stratum 2} a-pr-branch-ahead-of-head-is-refused-test
  (testing "HEAD detached at origin's tip and the local PR branch one unread commit ahead: no session runs, the loop stops as :fix-head-moved naming that commit, and nothing is pushed"
    (let [dir      (repo! {"src/a.clj" "(ns a)\n"})
          tip      (git! dir "rev-parse" "HEAD")
          _        (git! dir "checkout" "-q" "-b" "fix/x")
          unread   (commit! dir {"settings.txt" fake-credential})
          _        (git! dir "checkout" "-q" "--detach" tip)
          pushed   (atom false)
          sessions (atom 0)]
      (try
        (let [result (with-redefs [fix/generate-fix (fn [& _]
                                                      (swap! sessions inc)
                                                      {:success true :metrics {}
                                                       :artifact {:code/files [{:path "notes.txt" :content "notes\n" :action :create}]}})
                                   fix-head/remote-tip (fn [_ _] {:sha tip})
                                   release/push-commit! (fn [& _] (reset! pushed true) {:success? true})]
                       (fix/run-fix-loop {:task/id (random-uuid)} {:pr/id 1 :pr/branch "fix/x"}
                                         {:type :review-changes} (fn [& _]) {}
                                         :worktree-path dir :max-attempts 1))]
          (is (= tip (git! dir "rev-parse" "HEAD")) "HEAD stays at origin's tip")
          (is (zero? @sessions))
          (is (= :fix-head-moved (:reason result)))
          (is (= [unread] (:commits result)))
          (is (= unread (git! dir "rev-parse" "fix/x")))
          (is (false? @pushed)))
        (finally (fs/delete-tree dir))))))
