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
(ns ai.miniforge.compliance-scanner.execute-repo-config-test
  "Pins that `execute!` leaves the target repository's config alone. The
   scanner runs in the user's own checkout, whose config file every linked
   worktree shares, so a `git config` write there outlives the run: it
   wrote `commit.gpgsign = false` and turned signing off for every later
   commit in that checkout.

   The test drives `execute!` against a throwaway repository with a bare
   origin and `gh` stubbed. Every git command, the scanner's included,
   runs with a HOME and global config under the temp root and no other
   `GIT_*` variable. That global config demands signing through a signer
   that always fails, so the scanner's commit lands only if it turns
   signing off for that commit.

   The same repository pins that `execute!` refuses a tree holding an
   untracked file it would write, a file its plan names or one at the PR
   doc path: the rule's commit would take that file over. A planned file
   HEAD does not track, as one git ignores, is refused before it is
   patched. Nor does its checkout of origin/main overwrite a file the
   branch ignores.

   It also pins where `execute!` leaves the repo: on the branch, or the
   detached commit, it started on, so `scan --execute` can run the linter
   fixes there after the policy fixes."
  (:require [ai.miniforge.compliance-scanner.execute-git :as git]
            [ai.miniforge.compliance-scanner.execute-pr-doc :as pr-doc]
            [ai.miniforge.compliance-scanner.interface :as scanner]
            [clojure.java.shell :as shell]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]])
  (:import [java.io File]
           [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private target-file
  "Path, relative to the repository root, of the file the plan patches."
  "src/sample.clj")

(def ^{:stratum 0} ^:private original-content
  "(ns sample)\n\n(defn timeout [m] (or (:timeout m) 5000))\n")

(def ^{:stratum 0} ^:private patched-content
  "(ns sample)\n\n(defn timeout [m] (get m :timeout 5000))\n")

(def ^{:stratum 0} ^:private target-line
  "Line of `original-content` the violation names."
  3)

(def ^{:stratum 0} ^:private stub-pr-url
  "What the stubbed `gh pr create` prints."
  "https://example.invalid/pull/1")

(def ^{:stratum 0} ^:private global-config
  "The sandbox's global git config: an identity, and signing demanded
   through `false`, which exits non-zero, so any signed commit fails."
  (str "[user]\n"
       "\tname = Scanner Test\n"
       "\temail = scanner-test@example.invalid\n"
       "[commit]\n"
       "\tgpgsign = true\n"
       "[gpg]\n"
       "\tprogram = false\n"))

(defn- ^{:stratum 0} temp-root!
  []
  (str (Files/createTempDirectory "compliance-scanner-repo-config"
                                  (make-array FileAttribute 0))))

(defn- ^{:stratum 0} delete-tree!
  "Delete `f` and, when it is a real directory, everything under it. A
   symbolic link is deleted as a link, never entered."
  [^File f]
  (when (and (.isDirectory f) (not (Files/isSymbolicLink (.toPath f))))
    (doseq [child (.listFiles f)] (delete-tree! child)))
  (.delete f))

(defn- ^{:stratum 0} sandbox-env
  "`PATH`, plus a HOME and global config under `root`, and nothing else:
   no variable inherited from a git hook can aim git at another
   repository, and the developer's own config is never read."
  [root]
  {"PATH"                (System/getenv "PATH")
   "HOME"                (str root "/home")
   "GIT_CONFIG_GLOBAL"   (str root "/home/.gitconfig")
   "GIT_CONFIG_NOSYSTEM" "1"})

(defn- ^{:stratum 0} git!
  "Run git in `dir` with exactly `env`; throw on a non-zero exit."
  [env dir & args]
  (let [{:keys [exit err] :as result}
        (apply shell/sh "git" "-C" (str dir) (concat args [:env env]))]
    (when-not (zero? exit)
      (throw (ex-info "sandbox git command failed"
                      {:dir (str dir) :args (vec args) :exit exit :err err})))
    result))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} sample-violation
  "One auto-fixable map-access violation at `target-line` of `file`,
   `target-file` by default."
  ([] (sample-violation target-file))
  ([file]
   (scanner/->violation :std/clojure "210" "Sample rule" file target-line
                        "(or (:timeout m) 5000)" "(get m :timeout 5000)"
                        true "Literal default")))

(defn- ^{:stratum 1} sandboxed-sh
  "`shell/sh` as the scanner sees it in this test: every git command runs
   in `env`, and `gh` answers with `stub-pr-url` without running."
  [original env]
  (fn [& args]
    (case (first args)
      "git" (apply original (concat args [:env env]))
      "gh"  {:exit 0 :out (str stub-pr-url "\n") :err ""}
      (apply original args))))

(defn- ^{:stratum 1} config-settings
  "Every entry in `repo`'s own config file except `branch.*`. `git
   checkout -b <branch> origin/main` records the new branch's upstream
   there; that is git's bookkeeping for the branch the scanner creates,
   not a setting."
  [env repo]
  (->> (git! env repo "config" "--file"
             (.getAbsolutePath (File. (File. (str repo) ".git") "config"))
             "--list")
       :out
       str/split-lines
       (remove (fn [line] (str/starts-with? line "branch.")))
       vec))

(defn- ^{:stratum 1} call-with-sandbox
  "Call `f` with a throwaway repository whose `main` holds
   `original-content` at `target-file` and is pushed to a bare origin.
   One temp root holds everything and is deleted afterwards."
  [f]
  (let [root   (temp-root!)
        env    (sandbox-env root)
        origin (str root "/origin.git")
        repo   (str root "/repo")]
    (try
      (.mkdirs (File. (str root "/home")))
      (spit (get env "GIT_CONFIG_GLOBAL") global-config)
      (.mkdirs (File. origin))
      (git! env origin "init" "--quiet" "--bare" "-b" "main")
      (.mkdirs (.getParentFile (File. repo target-file)))
      (git! env repo "init" "--quiet" "-b" "main")
      (spit (File. repo target-file) original-content)
      (git! env repo "add" target-file)
      (git! env repo "-c" "commit.gpgsign=false" "commit" "--quiet" "-m" "seed")
      (git! env repo "remote" "add" "origin" origin)
      (git! env repo "push" "--quiet" "origin" "main")
      (f {:env env :origin origin :repo repo})
      (finally
        (delete-tree! (File. root))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-execute-leaves-repo-config-alone
  (call-with-sandbox
   (fn [{:keys [env origin repo]}]
     (let [before (config-settings env repo)
           result (with-redefs [shell/sh (sandboxed-sh shell/sh env)]
                    (scanner/execute! (scanner/plan [(sample-violation)] repo) repo))
           pr     (first (get result :prs))]
       (testing "given a global config that demands signing → the scanner's commit reaches origin unsigned"
         (is (= stub-pr-url (get pr :pr-url)))
         (is (= patched-content
                (get (git! env origin "show"
                           (str "refs/heads/" (get pr :branch) ":" target-file))
                     :out))))
       (testing "given the run → the repository's config file holds the same settings as before"
         (is (= before (config-settings env repo))))))))

(deftest ^{:stratum 2} test-execute-refuses-a-dirty-tree
  (let [execute (fn [env repo]
                  (with-redefs [shell/sh (sandboxed-sh shell/sh env)]
                    (scanner/execute! (scanner/plan [(sample-violation)] repo) repo)))]
    (testing "given the file to fix, or a file at the PR doc path, untracked → no rule runs"
      (doseq [[label untrack!]
              [["the file to fix" (fn [env repo]
                                    (git! env repo "rm" "--cached" "--quiet" target-file)
                                    (git! env repo "-c" "commit.gpgsign=false" "commit" "--quiet" "-m" "untrack")
                                    (git! env repo "push" "--quiet" "origin" "main")
                                    target-file)]
               ["the PR doc path" (fn [_ repo]
                                    (let [doc (pr-doc/pr-doc-filename "210" "Sample rule")]
                                      (.mkdirs (.getParentFile (File. repo doc)))
                                      (spit (File. repo doc) original-content)
                                      doc))]]]
        (call-with-sandbox
         (fn [{:keys [env repo]}]
           (let [file   (untrack! env repo)
                 result (execute env repo)]
             (is (= [:dirty-tree] (mapv #(get-in % [:anomaly/data :reason]) (get result :files-refused))) label)
             (is (empty? (get result :prs)) label)
             (is (= original-content (slurp (File. repo file))) label))))))
    (testing "given a change to a tracked file under the plan outputs' directories → no rule runs"
      (doseq [[label change!]
              [["a new file staged under .miniforge/"
                (fn [env repo]
                  (.mkdirs (File. repo ".miniforge"))
                  (spit (File. repo ".miniforge/notes.edn") "{}")
                  (git! env repo "add" ".miniforge/notes.edn"))]
               ["an unstaged edit to a tracked file under docs/compliance/"
                (fn [env repo]
                  (.mkdirs (File. repo "docs/compliance"))
                  (spit (File. repo "docs/compliance/old.md") "a")
                  (git! env repo "add" "docs/compliance/old.md")
                  (git! env repo "-c" "commit.gpgsign=false" "commit" "--quiet" "-m" "old")
                  (spit (File. repo "docs/compliance/old.md") "b"))]]]
        (call-with-sandbox
         (fn [{:keys [env repo]}]
           (change! env repo)
           (let [result (execute env repo)]
             (is (= [:dirty-tree] (mapv #(get-in % [:anomaly/data :reason]) (get result :files-refused))) label)
             (is (empty? (get result :prs)) label)
             (is (= original-content (slurp (File. repo target-file))) label))))))
    (testing "given a staged file the tree check misses → the rule's commit leaves it out"
      (call-with-sandbox
       (fn [{:keys [env repo]}]
         (spit (File. repo "notes.txt") "x")
         (git! env repo "add" "notes.txt")
         (with-redefs [git/clean-tree? (constantly true)]
           (is (= stub-pr-url (get-in (execute env repo) [:prs 0 :pr-url]))))
         (is (not (str/includes? (:out (git! env repo "log" "--all" "--name-only" "--format="))
                                 "notes.txt"))))))
    (testing "given only the plan phase's report and work spec untracked → the fix runs"
      (call-with-sandbox
       (fn [{:keys [env repo]}]
         (doseq [rel [".miniforge/compliance-report.edn" "docs/compliance/2026-01-01-compliance-delta.md"]]
           (.mkdirs (.getParentFile (File. repo rel)))
           (spit (File. repo rel) "x"))
         (is (= stub-pr-url (get-in (execute env repo) [:prs 0 :pr-url]))))))))

(deftest ^{:stratum 2} test-execute-refuses-a-file-head-does-not-track
  (let [seed!   (fn [env repo]
                  (spit (File. repo ".gitignore") "ignored.clj\n")
                  (git! env repo "add" ".gitignore")
                  (git! env repo "-c" "commit.gpgsign=false" "commit" "--quiet" "-m" "ignore")
                  (git! env repo "push" "--quiet" "origin" "main")
                  (spit (File. repo "ignored.clj") original-content))
        run     (fn [env repo violations]
                  (with-redefs [shell/sh (sandboxed-sh shell/sh env)]
                    (scanner/execute! (scanner/plan violations repo) repo)))
        reasons (fn [result] (mapv #(get-in % [:anomaly/data :reason]) (:files-refused result)))]
    (testing "given a plan naming a file git ignores → refused before it is patched: no commit, push or PR"
      (call-with-sandbox
       (fn [{:keys [env origin repo]}]
         (seed! env repo)
         (let [commits #(:out (git! env repo "rev-list" "--all" "--count"))
               before  (commits)
               result  (run env repo [(sample-violation "ignored.clj")])]
           (is (= [:not-in-head] (reasons result)))
           (is (empty? (:prs result)))
           (is (= before (commits)))
           (is (= "refs/heads/main\n" (:out (git! env origin "for-each-ref" "--format=%(refname)"))))
           (is (= "" (:out (git! env repo "status" "--porcelain" "--untracked-files=all"))))
           (is (= original-content (slurp (File. repo "ignored.clj"))))))))
    (testing "given one rule patching .gitignore so it stops ignoring ignored.clj, and ignored.clj →
              ignored.clj is refused and keeps its text, and the PR holds .gitignore and its doc"
      (call-with-sandbox
       (fn [{:keys [env origin repo]}]
         (seed! env repo)
         (let [unignore (scanner/->violation :std/clojure "210" "Sample rule" ".gitignore" 1
                                             "ignored.clj" "kept.clj" true "A stale plan's fix")
               result   (run env repo [unignore (sample-violation "ignored.clj")])]
           (is (= [:not-in-head] (reasons result)))
           (is (= stub-pr-url (get-in result [:prs 0 :pr-url])))
           (is (= (str ".gitignore\n" (pr-doc/pr-doc-filename "210" "Sample rule") "\n")
                  (:out (git! env origin "diff" "--name-only" "main" (git/branch-slug "210" "Sample rule")))))
           (is (= "" (:out (git! env repo "ls-files" "--" "ignored.clj"))))
           (is (= original-content (slurp (File. repo "ignored.clj"))))))))))

;; Names git would read as an option (`-f`), a pattern (`*`) or pathspec
;; magic (`:(literal)n.clj`, which names `n.clj`), beside a file git
;; ignores and a plan output the tree check lets through.
(deftest ^{:stratum 2} test-execute-reads-each-rule-file-name-as-a-path
  (let [seed! (fn [env repo]
                (doseq [rel ["-f" "*" ":(literal)n.clj" "n.clj" "notes.txt"]] (spit (File. repo rel) original-content))
                (spit (File. repo ".gitignore") "ignored.clj\n")
                (git! env repo "--literal-pathspecs" "add" "--" "-f" "*" ":(literal)n.clj" "n.clj" "notes.txt" ".gitignore")
                (git! env repo "-c" "commit.gpgsign=false" "commit" "--quiet" "-m" "names")
                (git! env repo "push" "--quiet" "origin" "main")
                (spit (File. repo "ignored.clj") original-content)
                (.mkdirs (File. repo ".miniforge"))
                (spit (File. repo ".miniforge/compliance-report.edn") "{}"))
        run   (fn [env repo files]
                (with-redefs [shell/sh (sandboxed-sh shell/sh env)]
                  (scanner/execute! (scanner/plan (mapv sample-violation files) repo) repo)))]
    (testing "given a rule patching -f, * and :(literal)n.clj, and a staged notes.txt the tree
              check misses → the PR's commit holds those three and its doc, and nothing else is staged"
      (call-with-sandbox
       (fn [{:keys [env origin repo]}]
         (seed! env repo)
         (spit (File. repo "notes.txt") "x")
         (git! env repo "add" "notes.txt")
         (let [result (with-redefs [git/clean-tree? (constantly true)] (run env repo ["-f" "*" ":(literal)n.clj"]))]
           (is (= stub-pr-url (get-in result [:prs 0 :pr-url])))
           (is (= (str "*\n-f\n:(literal)n.clj\n" (pr-doc/pr-doc-filename "210" "Sample rule") "\n")
                  (:out (git! env origin "diff" "--name-only" "main" (git/branch-slug "210" "Sample rule"))))))
         (is (= "notes.txt\n" (:out (git! env repo "diff" "--cached" "--name-only")))))))
    (testing "given a rule patching -f and a file git ignores → the ignored file is refused, and -f is
              committed as a file, not read as --force"
      (call-with-sandbox
       (fn [{:keys [env origin repo]}]
         (seed! env repo)
         (let [result (run env repo ["-f" "ignored.clj"])]
           (is (= [:not-in-head] (mapv #(get-in % [:anomaly/data :reason]) (:files-refused result))))
           (is (= (str "-f\n" (pr-doc/pr-doc-filename "210" "Sample rule") "\n")
                  (:out (git! env origin "diff" "--name-only" "main" (git/branch-slug "210" "Sample rule")))))
           (is (= "" (:out (git! env repo "ls-files" "--" "ignored.clj"))))))))))

(deftest ^{:stratum 2} test-execute-refuses-a-pr-doc-path-head-does-not-track
  (call-with-sandbox
   (fn [{:keys [env repo]}]
     (let [doc (pr-doc/pr-doc-filename "210" "Sample rule")]
       (spit (File. repo ".gitignore") "docs/pull-requests/\n")
       (git! env repo "add" ".gitignore")
       (git! env repo "-c" "commit.gpgsign=false" "commit" "--quiet" "-m" "ignore docs")
       (git! env repo "push" "--quiet" "origin" "main")
       (.mkdirs (.getParentFile (File. repo doc)))
       (spit (File. repo doc) "kept")
       (let [result (with-redefs [shell/sh (sandboxed-sh shell/sh env)]
                      (scanner/execute! (scanner/plan [(sample-violation)] repo) repo))]
         (testing "given an ignored file at the PR doc path → the rule is refused before any write"
           (is (= [:doc-exists] (mapv #(get-in % [:anomaly/data :reason]) (:files-refused result))))
           (is (empty? (:prs result)))
           (is (= "kept" (slurp (File. repo doc))))
           (is (= original-content (slurp (File. repo target-file))))))))))

(deftest ^{:stratum 2} test-execute-keeps-an-ignored-file-origin-main-tracks
  (call-with-sandbox
   (fn [{:keys [env repo]}]
     (let [doc    (pr-doc/pr-doc-filename "210" "Sample rule")
           commit #(git! env repo "-c" "commit.gpgsign=false" "commit" "--quiet" "-m" %)]
       (.mkdirs (.getParentFile (File. repo doc)))
       (spit (File. repo doc) "main's")
       (git! env repo "add" doc)
       (commit "doc")
       (git! env repo "push" "--quiet" "origin" "main")
       (git! env repo "switch" "--quiet" "-c" "work")
       (git! env repo "rm" "--quiet" "--cached" doc)
       (spit (File. repo ".gitignore") "docs/pull-requests/\n")
       (git! env repo "add" ".gitignore")
       (commit "untrack docs")
       (spit (File. repo doc) "kept")
       (let [result (with-redefs [shell/sh (sandboxed-sh shell/sh env)]
                      (scanner/execute! (scanner/plan [(sample-violation)] repo) repo))]
         (testing "given a file the branch ignores at a path origin/main tracks → it is kept; the run is refused"
           (is (= [:reset-failed] (mapv #(get-in % [:anomaly/data :reason]) (:files-refused result))))
           (is (empty? (:prs result)))
           (is (= "kept" (slurp (File. repo doc))))
           (is (= "work\n" (:out (git! env repo "rev-parse" "--abbrev-ref" "HEAD"))))
           (is (= original-content (slurp (File. repo target-file))))))))))

(deftest ^{:stratum 2} test-execute-returns-to-where-it-started
  (call-with-sandbox
   (fn [{:keys [env repo]}]
     (let [execute (fn [] (with-redefs [shell/sh (sandboxed-sh shell/sh env)]
                            (scanner/execute! (scanner/plan [(sample-violation)] repo) repo)))
           head    (fn [& args] (str/trim (:out (apply git! env repo "rev-parse" args))))]
       (testing "given a run started on a branch → the repo is back on it, the file unpatched"
         (git! env repo "switch" "--quiet" "-c" "work")
         (is (= [] (:files-refused (execute))))
         (is (= "work" (head "--abbrev-ref" "HEAD")))
         (is (= original-content (slurp (File. (str repo) target-file)))))
       (testing "given a tag named like the start branch → the repo is back on the branch"
         (git! env repo "tag" "work")
         (is (= [] (:files-refused (execute))))
         (is (= "refs/heads/work" (str/trim (:out (git! env repo "symbolic-ref" "HEAD")))))
         (git! env repo "tag" "-d" "work"))
       (testing "given a run started on a detached commit → HEAD is that commit, still detached"
         (let [sha (head "HEAD")]
           (git! env repo "switch" "--quiet" "--detach" sha)
           (is (= [] (:files-refused (execute))))
           (is (= ["HEAD" sha] [(head "--abbrev-ref" "HEAD") (head "HEAD")]))))
       (testing "given a return that fails → the result ends with a :return-failed refusal"
         (with-redefs [git/return-to! (fn [_ _] false)]
           (is (= :return-failed
                  (get-in (peek (:files-refused (execute))) [:anomaly/data :reason])))))))))
