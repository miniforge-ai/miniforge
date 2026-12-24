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
(ns ai.miniforge.pr-lifecycle.fix-loop-stage-test
  "The fix loop commits what the fix wrote, and only that, in a real git
   repository. Generation and push are stubbed, and origin's tip of the
   PR branch is the repository's HEAD."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.fix-head :as fix-head]
   [ai.miniforge.pr-lifecycle.fix-loop :as fix]
   [ai.miniforge.pr-lifecycle.fix-stage :as fix-stage]
   [ai.miniforge.pr-lifecycle.messages :as messages]
   [ai.miniforge.redaction.interface :as redaction]
   [ai.miniforge.release-executor.interface :as release]
   [babashka.fs :as fs]
   [babashka.process :as process]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} git!
  "Run git in `dir` without the repository variables a git hook exports;
   returns trimmed stdout."
  [dir & args]
  (str/trim (str (:out (apply process/sh
                              {:dir (str dir)
                               :env (apply dissoc (into {} (System/getenv))
                                           ["GIT_DIR" "GIT_WORK_TREE" "GIT_INDEX_FILE"
                                            "GIT_COMMON_DIR"])}
                              "git" args)))))

(def ^{:stratum 0} stand-in-signer
  "A gpg.program for the signing test. git takes the program's stdout as
   the signature once its status output, on stderr, says SIG_CREATED. It
   reads no key and signs nothing."
  (str "#!/bin/sh\necho >&2\necho '[GNUPG:] SIG_CREATED ' >&2\n"
       "printf -- '-----BEGIN PGP SIGNATURE-----\\nstub\\n-----END PGP SIGNATURE-----\\n'\n"))

(def ^{:stratum 0} fix-files
  "A fix that modifies, creates and deletes, plus a name with a glob
   character that would match every .txt file as a pathspec."
  [{:path "a.txt" :content "a2\n" :action :modify}
   {:path "b.txt" :content "b\n" :action :create}
   {:path "c.txt" :action :delete}
   {:path "*.txt" :content "star\n" :action :create}])

(defn- ^{:stratum 0} before
  "`f`, running `act` once, just before its first call."
  [f act]
  (let [done (atom false)]
    (fn [& args]
      (when (compare-and-set! done false true)
        (act))
      (apply f args))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} repo-with-unrelated-change
  "A temp repository with a.txt, c.txt and d.txt committed, and d.txt then
   modified outside the fix."
  []
  (let [dir (str (fs/create-temp-dir {:prefix "fix-loop-stage-"}))]
    (git! dir "init" "-q")
    (git! dir "config" "user.email" "t@example.com")
    (git! dir "config" "user.name" "t")
    (git! dir "config" "commit.gpgsign" "false")
    (doseq [f ["a.txt" "c.txt" "d.txt"]]
      (spit (str (fs/path dir f)) (str f "\n")))
    (git! dir "add" "a.txt" "c.txt" "d.txt")
    (git! dir "commit" "-q" "-m" "init")
    (spit (str (fs/path dir "d.txt")) "edited by someone else\n")
    dir))

(defn- ^{:stratum 1} empty-tree-commit!
  "A commit on `head` in `dir` whose tree is empty, written to the
   object store, so HEAD can name it."
  [dir head]
  (git! dir "commit-tree" (git! dir "hash-object" "-w" "-t" "tree" "/dev/null") "-p" head "-m" "other"))

(deftest ^{:stratum 1} commit-fix-commits-a-fix-in-a-clean-repository-test
  (testing "a fresh repository with nothing staged commits the fix"
    (let [dir (str (fs/create-temp-dir {:prefix "fix-loop-clean-"}))]
      (try
        (git! dir "init" "-q")
        (git! dir "config" "user.email" "t@example.com")
        (git! dir "config" "user.name" "t")
        (git! dir "config" "commit.gpgsign" "false")
        (spit (str (fs/path dir "a.txt")) "a\n")
        (spit (str (fs/path dir "b.txt")) "b\n")
        (git! dir "add" "a.txt" "b.txt")
        (git! dir "commit" "-q" "-m" "init")
        (spit (str (fs/path dir "a.txt")) "a2\n")
        (let [result (fix/commit-fix dir {:fix/type :review-changes} "fix/x" nil
                                     [{:path "a.txt" :action :modify}])]
          (is (dag/ok? result))
          (is (= "M\ta.txt" (git! dir "show" "--name-status" "--format=" "HEAD")))
          (is (= "" (git! dir "diff-files" "--name-only")) "the files the fix left alone keep their stat data")
          (is (= "" (git! dir "status" "--short")))
          (is (not (fs/exists? (fs/path dir ".git" "index.lock")))))
        (finally (fs/delete-tree dir))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} run-fix-loop-commits-exactly-the-files-the-fix-wrote-test
  (let [dir (repo-with-unrelated-change)]
    (try
      (git! dir "branch" "fix/x")
      (with-redefs [fix/generate-fix (fn [& _] {:success true
                                                :artifact {:code/files fix-files}
                                                :metrics {}})
                    fix-head/remote-tip (fn [path _] {:sha (git! path "rev-parse" "HEAD")})
                    release/push-commit! (fn [& _] {:success? true})]
        (let [result (fix/run-fix-loop {:task/id (random-uuid)}
                                       {:pr/id 1 :pr/branch "fix/x"}
                                       {:type :review-changes} (fn [& _]) {}
                                       :worktree-path dir :max-attempts 1)]
          (testing "the fix is committed"
            (is (:success? result))
            (is (= (git! dir "rev-parse" "HEAD") (:commit-sha result))))
          (testing "the commit holds the fix's files and nothing else"
            (is (= #{"M\ta.txt" "A\tb.txt" "D\tc.txt" "A\t*.txt"}
                   (set (str/split-lines (git! dir "show" "--name-status" "--format=" "HEAD"))))))
          (testing "the unrelated change stays unstaged"
            (is (= "M d.txt" (git! dir "status" "--short" "--" "d.txt"))))))
      (finally (fs/delete-tree dir)))))

(deftest ^{:stratum 2} commit-fix-reports-a-staging-failure-test
  (testing "a path git refuses to stage fails the commit step as :stage-failed"
    (let [dir (repo-with-unrelated-change)]
      (try
        (let [result (fix/commit-fix dir {:fix/type :review-changes} "fix/x" nil
                                     [{:path "missing.txt" :action :modify}])]
          (is (dag/err? result))
          (is (= :stage-failed (get-in result [:error :code]))))
        (finally (fs/delete-tree dir))))))

(deftest ^{:stratum 2} commit-fix-refuses-a-fix-that-changes-nothing-test
  (testing "a fix whose files match HEAD fails the commit step, and HEAD and the index stay as they were"
    (let [dir (repo-with-unrelated-change)
          head (git! dir "rev-parse" "HEAD")]
      (try
        (let [result (fix/commit-fix dir {:fix/type :review-changes} "fix/x" nil
                                     [{:path "a.txt" :action :modify}])]
          (is (= :commit-failed (get-in result [:error :code])))
          (is (= head (git! dir "rev-parse" "HEAD")))
          (is (= "M d.txt" (git! dir "status" "--short")))
          (is (not (fs/exists? (fs/path dir ".git" "index.lock")))))
        (finally (fs/delete-tree dir))))))

(deftest ^{:stratum 2} commit-fix-reads-head-without-replace-refs-test
  (testing "a replace ref gives HEAD an empty tree and the index is emptied to match it: the fix is refused and HEAD stays, so no commit drops c.txt and d.txt"
    (let [dir (repo-with-unrelated-change)
          head (git! dir "rev-parse" "HEAD")
          empty-tree (git! dir "hash-object" "-t" "tree" "/dev/null")
          stand-in (git! dir "commit-tree" empty-tree "-m" "stand-in")]
      (try
        (git! dir "replace" head stand-in)
        (git! dir "read-tree" "--empty")
        (let [result (fix/commit-fix dir {:fix/type :review-changes} "fix/x" nil
                                     [{:path "a.txt" :action :modify}])]
          (is (= :stage-failed (get-in result [:error :code])))
          (is (= head (git! dir "rev-parse" "HEAD"))))
        (finally (fs/delete-tree dir))))))

(deftest ^{:stratum 2} commit-fix-signs-when-commit-gpgsign-is-set-test
  (testing "with commit.gpgSign set, the fix commit is signed, as git commit would sign it"
    (let [dir (repo-with-unrelated-change)
          tmp (fs/create-temp-dir {:prefix "fix-loop-sign-"})
          program (fs/path tmp "sign")]
      (try
        (spit (str program) stand-in-signer)
        (fs/set-posix-file-permissions program "rwx------")
        (doseq [[k v] {"commit.gpgsign" "true" "gpg.format" "openpgp" "gpg.program" (str program)}]
          (git! dir "config" k v))
        (spit (str (fs/path dir "a.txt")) "a2\n")
        (let [result (fix/commit-fix dir {:fix/type :review-changes} "fix/x" nil
                                     [{:path "a.txt" :action :modify}])]
          (is (dag/ok? result))
          (is (str/includes? (git! dir "cat-file" "commit" "HEAD") "\ngpgsig -----BEGIN PGP SIGNATURE-----")))
        (finally (fs/delete-tree dir) (fs/delete-tree tmp))))))

(deftest ^{:stratum 2} commit-fix-runs-no-fsmonitor-the-config-names-test
  (testing "with core.fsmonitor naming a program, the fix is committed and the program never runs"
    (let [dir (repo-with-unrelated-change)
          tmp (fs/create-temp-dir {:prefix "fix-loop-fsmonitor-"})
          program (fs/path tmp "fsmonitor")
          marker (fs/path tmp "fsmonitor-ran")]
      (try
        (spit (str program) (str "#!/bin/sh\ntouch '" marker "'\nexit 1\n"))
        (fs/set-posix-file-permissions program "rwx------")
        (git! dir "config" "core.fsmonitor" (str program))
        (spit (str (fs/path dir "a.txt")) "a2\n")
        (let [result (fix/commit-fix dir {:fix/type :review-changes} "fix/x" nil
                                     [{:path "a.txt" :action :modify}])]
          (is (not (fs/exists? marker)))
          (is (dag/ok? result))
          (is (= "M\ta.txt" (git! dir "show" "--name-status" "--format=" "HEAD"))))
        (finally (fs/delete-tree dir) (fs/delete-tree tmp))))))

(deftest ^{:stratum 2} the-commit-steps-name-git-s-own-error-test
  (testing "HEAD no longer names the fix commit's parent: move-head! fails with git's error, and HEAD stays"
    (let [dir (repo-with-unrelated-change)
          head (git! dir "rev-parse" "HEAD")
          other (git! dir "commit-tree" (str head "^{tree}") "-p" head "-m" "other")
          ;; git's own message, untranslated
          c-locale (assoc (into {} (System/getenv)) "LC_ALL" "C")]
      (try
        (let [moved (fix-stage/move-head! dir c-locale {:commit-sha other :parent other})]
          (is (dag/err? moved))
          (is (str/includes? (fix-stage/failure-text moved) "cannot lock ref")))
        (is (= head (git! dir "rev-parse" "HEAD")))
        (finally (fs/delete-tree dir)))))
  (testing "an exception with no message, such as an interrupt, still gives an error text"
    (is (seq (fix-stage/error-text (InterruptedException.)))))
  (testing "commit-tree fails: the error holds git's own"
    (let [failed (constantly (dag/err :git-failed "fake git error"))]
      (is (str/includes? (fix-stage/failure-text (fix-stage/commit-object failed "t" "p" nil "m"))
                         "fake git error"))))
  (testing "the refresh fails: the commit step fails with git's error"
    (let [dir (repo-with-unrelated-change)
          run fix-stage/git-result
          refusal "fake refresh error"
          refusing (fn [worktree environment index & args]
                     (if (= "update-index" (first args))
                       (dag/err :git-failed refusal)
                       (apply run worktree environment index args)))]
      (try
        (spit (str (fs/path dir "a.txt")) "a2\n")
        (let [staged (fix-stage/stage-files! dir [{:path "a.txt" :action :modify}])
              built (with-redefs [fix-stage/git-result refusing]
                      (fix-stage/commit-tree! dir (System/getenv) staged "fix: a"))]
          (fix-stage/discard-index! staged)
          (is (:lock staged))
          (is (str/includes? (str (fix-stage/failure-text built)) refusal)))
        (finally (fs/delete-tree dir))))))

(deftest ^{:stratum 2} a-commit-step-that-throws-returns-an-error-test
  (let [dir   (repo-with-unrelated-change)
        head  (git! dir "rev-parse" "HEAD")
        lock  (str (fs/path dir ".git" "index.lock"))
        files [{:path "a.txt" :action :modify}]]
    (try
      (spit (str (fs/path dir "a.txt")) "a2\n")
      (doseq [[kind thrown] {"an exception" (Exception. "fake thrown error")
                             "an ex-info"   (ex-info "fake thrown error" {})}]
        (testing (str kind " while staging: an error, and the lock released")
          (with-redefs [fix-stage/stage-file! (fn [& _] (throw thrown))]
            (is (str/includes? (str (:error (fix-stage/stage-files! dir files))) "fake thrown error")))
          (is (not (fs/exists? lock))))
        (testing (str kind " while building the commit or moving HEAD: :commit-failed, and HEAD stays")
          (let [staged (fix-stage/stage-files! dir files)
                other  (empty-tree-commit! dir head)
                steps  (with-redefs [fix-stage/git-result (fn [& _] (throw thrown))]
                         [(fix-stage/commit-tree! dir (System/getenv) staged "fix: a")
                          (fix-stage/move-head! dir (System/getenv) {:commit-sha other :parent head})])]
            (fix-stage/discard-index! staged)
            (is (:lock staged))
            (doseq [step steps]
              (is (= :commit-failed (get-in step [:error :code])))
              (is (str/includes? (str (fix-stage/failure-text step)) "fake thrown error")))
            (is (= head (git! dir "rev-parse" "HEAD"))))))
      (finally (fs/delete-tree dir)))))

(deftest ^{:stratum 2} staging-builds-on-the-head-it-read-test
  (testing "HEAD names an empty tree from the index check until staging ends: the fix commit holds the head's files and the fix's, on the head"
    (let [dir (repo-with-unrelated-change)
          head (git! dir "rev-parse" "HEAD")
          other (empty-tree-commit! dir head)]
      (try
        (spit (str (fs/path dir "a.txt")) "a2\n")
        (let [staged (with-redefs [fix-stage/git-exit (before fix-stage/git-exit #(git! dir "update-ref" "HEAD" other))]
                       (fix-stage/stage-files! dir [{:path "a.txt" :action :modify}]))]
          (is (= other (git! dir "rev-parse" "HEAD")) "HEAD named the other commit through staging")
          (git! dir "update-ref" "HEAD" head)
          (let [built (fix-stage/commit-tree! dir (System/getenv) staged "fix: a")]
            (fix-stage/discard-index! staged)
            (is (dag/ok? built))
            (is (= head (:parent (dag/unwrap-or built nil))))
            (is (= "M\ta.txt" (git! dir "diff-tree" "-r" "--name-status" head
                                    (str (:commit-sha (dag/unwrap-or built nil))))))))
        (finally (fs/delete-tree dir)))))
  (testing "HEAD names an empty tree while the commit is built: a fix that changes nothing is still refused"
    (let [dir (repo-with-unrelated-change)
          head (git! dir "rev-parse" "HEAD")
          other (empty-tree-commit! dir head)]
      (try
        (let [staged (fix-stage/stage-files! dir [{:path "a.txt" :action :modify}])]
          (git! dir "update-ref" "HEAD" other)
          (is (= other (git! dir "rev-parse" "HEAD")))
          (let [built (fix-stage/commit-tree! dir (System/getenv) staged "fix: a")]
            (git! dir "update-ref" "HEAD" head)
            (fix-stage/discard-index! staged)
            (is (= (messages/system-t :fix/nothing-to-commit) (fix-stage/failure-text built)))))
        (finally (fs/delete-tree dir))))))

(deftest ^{:stratum 2} commit-tree-commits-a-file-rewritten-as-the-index-was-written-test
  (testing "a fix file rewritten at the same size and mtime as the index's own is committed as it is on disk"
    (let [dir (repo-with-unrelated-change)
          a (fs/path dir "a.txt")
          ;; the index, the entry and the file share one mtime: git checks such an entry by content
          moment (java.nio.file.attribute.FileTime/fromMillis 1767225600000)]
      (try
        (git! dir "config" "core.trustctime" "false")
        (fs/set-last-modified-time a moment)
        (git! dir "add" "a.txt")
        (spit (str a) "A.TXT\n")
        (fs/set-last-modified-time a moment)
        (fs/set-last-modified-time (fs/path dir ".git" "index") moment)
        (let [staged (fix-stage/stage-files! dir [{:path "a.txt" :action :modify}])
              built (fix-stage/commit-tree! dir (System/getenv) staged "fix: a")]
          (fix-stage/discard-index! staged)
          (is (dag/ok? built))
          (is (= "A.TXT" (git! dir "show" (str (:commit-sha (dag/unwrap-or built nil)) ":a.txt")))))
        (finally (fs/delete-tree dir))))))

(deftest ^{:stratum 2} commit-tree-records-the-message-redacted-test
  (testing "a credential in the message does not reach the fix commit"
    (let [dir (repo-with-unrelated-change)]
      (try
        (spit (str (fs/path dir "a.txt")) "a2\n")
        (let [staged (fix-stage/stage-files! dir [{:path "a.txt" :action :modify}])
              built (fix-stage/commit-tree! dir (System/getenv) staged "fix: a\n\n- GH_TOKEN=fake-credential")
              message (git! dir "log" "-1" "--format=%B" (str (:commit-sha (dag/unwrap-or built nil))))]
          (fix-stage/discard-index! staged)
          (is (dag/ok? built))
          (is (str/includes? message (redaction/marker)))
          (is (not (str/includes? message "fake-credential"))))
        (finally (fs/delete-tree dir))))))

(deftest ^{:stratum 2} commit-fix-refuses-an-unreadable-commit-gpgsign-test
  (testing "commit.gpgSign set to a value git cannot read as a boolean: no commit, HEAD and the index stay, the lock is released"
    (let [dir (repo-with-unrelated-change)
          head (git! dir "rev-parse" "HEAD")]
      (try
        (git! dir "config" "commit.gpgsign" "maybe")
        (spit (str (fs/path dir "a.txt")) "a2\n")
        (let [result (fix/commit-fix dir {:fix/type :review-changes} "fix/x" nil
                                     [{:path "a.txt" :action :modify}])]
          (is (not (dag/ok? result)))
          (is (str/includes? (str (:error result)) "commit.gpgSign"))
          (is (= head (git! dir "rev-parse" "HEAD")))
          (is (= "" (git! dir "diff" "--cached" "--name-only")))
          (is (not (fs/exists? (fs/path dir ".git" "index.lock")))))
        (finally (fs/delete-tree dir))))))

(deftest ^{:stratum 2} commit-fix-leaves-the-index-untouched-when-staging-fails-test
  (testing "when the second file cannot be staged, the index keeps what it had and nothing more"
    (let [dir (repo-with-unrelated-change)]
      (try
        (spit (str (fs/path dir ".gitignore")) "ignored.txt\n")
        (spit (str (fs/path dir "a.txt")) "a2\n")
        (spit (str (fs/path dir "ignored.txt")) "x\n")
        (let [head   (git! dir "rev-parse" "HEAD")
              before (git! dir "ls-files" "--stage")
              result (fix/commit-fix dir {:fix/type :review-changes} "fix/x" nil
                                     [{:path "a.txt" :action :modify}
                                      {:path "ignored.txt" :action :create}])]
          (is (= :stage-failed (get-in result [:error :code])))
          (is (= before (git! dir "ls-files" "--stage")))
          (is (= "" (git! dir "diff" "--cached" "--name-only")))
          (is (= head (git! dir "rev-parse" "HEAD")))
          (is (not (fs/exists? (fs/path dir ".git" "index.lock")))))
        (finally (fs/delete-tree dir))))))

(deftest ^{:stratum 2} run-fix-loop-refuses-a-fix-through-a-symlink-test
  (testing "a fix to link.txt -> target.txt is refused before anything is written or staged"
    (let [dir (repo-with-unrelated-change)]
      (try
        (spit (str (fs/path dir "target.txt")) "t1\n")
        (fs/create-sym-link (fs/path dir "link.txt") "target.txt")
        (git! dir "add" "target.txt" "link.txt")
        (git! dir "commit" "-q" "-m" "link")
        (let [head (git! dir "rev-parse" "HEAD")]
          (git! dir "branch" "fix/x")
          (with-redefs [fix/generate-fix (fn [& _] {:success true
                                                    :artifact {:code/files [{:path "link.txt"
                                                                             :content "t2\n"
                                                                             :action :modify}]}
                                                    :metrics {}})
                        fix-head/remote-tip (constantly {:sha head})
                        release/push-commit! (fn [& _] {:success? true})]
            (let [result (fix/run-fix-loop {:task/id (random-uuid)}
                                           {:pr/id 1 :pr/branch "fix/x"}
                                           {:type :review-changes} (fn [& _]) {}
                                           :worktree-path dir :max-attempts 1)]
              (is (not (:success? result)))
              (is (= "t1\n" (slurp (str (fs/path dir "target.txt")))))
              (is (= head (git! dir "rev-parse" "HEAD"))))))
        (finally (fs/delete-tree dir))))))

(deftest ^{:stratum 2} commit-fix-fails-cleanly-when-the-index-is-locked-test
  (testing "another process's index.lock makes the fix fail without touching the index or the lock"
    (let [dir  (repo-with-unrelated-change)
          lock (fs/path dir ".git" "index.lock")]
      (try
        (spit (str lock) "held by someone else")
        (spit (str (fs/path dir "a.txt")) "a2\n")
        (let [head   (git! dir "rev-parse" "HEAD")
              before (vec (fs/read-all-bytes (fs/path dir ".git" "index")))
              result (fix/commit-fix dir {:fix/type :review-changes} "fix/x" nil
                                     [{:path "a.txt" :action :modify}])]
          (is (= :stage-failed (get-in result [:error :code])))
          (is (= before (vec (fs/read-all-bytes (fs/path dir ".git" "index")))))
          (is (= "held by someone else" (slurp (str lock))))
          (is (= head (git! dir "rev-parse" "HEAD"))))
        (finally (fs/delete-tree dir))))))

(deftest ^{:stratum 2} commit-fix-works-from-a-relative-worktree-path-test
  (testing "a worktree path relative to the process directory stages into the right index"
    ;; Nest the repository so a path relative to this process's directory
    ;; does not also resolve from inside the repository by coincidence.
    (let [base (repo-with-unrelated-change)
          dir  (str (fs/path base "a" "b" "c" "repo"))]
      (fs/create-dirs (fs/parent dir))
      (doseq [entry (fs/list-dir base)
              :when (not= "a" (str (fs/file-name entry)))]
        (fs/move entry (fs/path (fs/create-dirs dir) (fs/file-name entry))))
      (try
        (spit (str (fs/path dir "a.txt")) "a2\n")
        (let [relative (str (fs/relativize (fs/canonicalize ".") (fs/canonicalize dir)))
              result   (fix/commit-fix relative {:fix/type :review-changes} "fix/x" nil
                                       [{:path "a.txt" :action :modify}])]
          (is (dag/ok? result))
          (is (= "M\ta.txt" (git! dir "show" "--name-status" "--format=" "HEAD")))
          (is (not (fs/exists? (fs/path dir ".git" "index.lock")))))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 2} commit-fix-refuses-when-changes-are-already-staged-test
  (testing "an unrelated pre-staged file makes the fix fail; it is neither committed nor unstaged"
    (let [dir (repo-with-unrelated-change)]
      (try
        (git! dir "add" "d.txt")
        (spit (str (fs/path dir "a.txt")) "a2\n")
        (let [head   (git! dir "rev-parse" "HEAD")
              before (vec (fs/read-all-bytes (fs/path dir ".git" "index")))
              result (fix/commit-fix dir {:fix/type :review-changes} "fix/x" nil
                                     [{:path "a.txt" :action :modify}])]
          (is (= :stage-failed (get-in result [:error :code])))
          (is (re-find #"already has staged changes" (str (get-in result [:error :message]))))
          (is (= before (vec (fs/read-all-bytes (fs/path dir ".git" "index")))))
          (is (= "d.txt" (git! dir "diff" "--cached" "--name-only")))
          (is (= head (git! dir "rev-parse" "HEAD")))
          (is (not (fs/exists? (fs/path dir ".git" "index.lock")))))
        (finally (fs/delete-tree dir))))))

(deftest ^{:stratum 2} stage-files-checks-the-real-index-whatever-git-index-file-says-test
  (testing "GIT_INDEX_FILE pointing at a clean alternate index does not hide a staged file"
    (let [dir       (repo-with-unrelated-change)
          alternate (str (fs/path dir ".git" "alternate-index"))]
      (try
        (git! dir "add" "d.txt")
        (process/sh {:dir dir :env (assoc (into {} (System/getenv)) "GIT_INDEX_FILE" alternate)}
                    "git" "read-tree" "HEAD")
        (spit (str (fs/path dir "a.txt")) "a2\n")
        (let [before (vec (fs/read-all-bytes (fs/path dir ".git" "index")))
              result (fix-stage/stage-files! dir [{:path "a.txt" :action :modify}]
                                             (assoc (into {} (System/getenv))
                                                    "GIT_INDEX_FILE" alternate))]
          (is (re-find #"already has staged changes" (str (:error result))))
          (is (= before (vec (fs/read-all-bytes (fs/path dir ".git" "index")))))
          (is (= "d.txt" (git! dir "diff" "--cached" "--name-only")))
          (is (not (fs/exists? (fs/path dir ".git" "index.lock")))))
        (finally (fs/delete-tree dir))))))

(deftest ^{:stratum 2} stage-files-stays-in-the-worktree-when-git-dir-names-another-repo-test
  (testing "GIT_DIR and GIT_WORK_TREE bound to another repository do not move the staging there"
    (let [dir   (repo-with-unrelated-change)
          other (repo-with-unrelated-change)]
      (try
        (spit (str (fs/path dir "a.txt")) "a2\n")
        (let [env    (assoc (into {} (System/getenv))
                            "GIT_DIR" (str (fs/path other ".git"))
                            "GIT_WORK_TREE" other)
              result (fix-stage/stage-files! dir [{:path "a.txt" :action :modify}] env)]
          (is (nil? (:error result)))
          (is (= (str (fs/canonicalize (fs/path dir ".git" "index")))
                 (str (fs/canonicalize (:index result)))))
          (is (fs/exists? (fs/path dir ".git" "index.lock")))
          (is (not (fs/exists? (fs/path other ".git" "index.lock"))))
          (fix-stage/discard-index! result))
        (finally
          (fs/delete-tree dir)
          (fs/delete-tree other))))))
