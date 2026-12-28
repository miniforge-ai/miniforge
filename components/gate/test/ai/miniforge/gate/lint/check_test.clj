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
(ns ai.miniforge.gate.lint.check-test
  "The :lint gate against real temp git repos. The repo's declared
   linter is a stand-in script that prints, for each over-budget file it is
   given, the exact SL003 line stratum-lint emits, and exits 1 as
   stratum-lint does on a finding. A linter past its deadline is in the
   miniforge project's lint-integration-test: it takes real time."
  (:require [ai.miniforge.gate.git-fixtures :as git-fixture]
            [ai.miniforge.gate.interface :as gate]
            [ai.miniforge.gate.lint.finding :as finding]
            [ai.miniforge.subprocess.interface :as subprocess]
            [clojure.edn :as edn]
            [clojure.java.shell :as shell]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]])
  (:import (java.io File)
           (java.nio.file Files)
           (java.nio.file.attribute FileAttribute)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} sl003-finding
  "stratum-lint's finding for a file over the layer budget, after its path
   and position."
  "SL003 file uses 4 distinct layers (max 3); split the namespace or extract a component")

(defn ^{:stratum 0} declaration-edn
  "A repo-local config declaring one linter that runs `command`."
  [command & {:as extra}]
  (pr-str {:lint/linters [(merge {:id         :stratum-lint
                                  :extensions ["clj" "cljc"]
                                  :command    command}
                                 extra)]}))

(def ^{:stratum 0} debt-finding
  "The stand-in's finding for a line holding `bad`, after its path and
   position."
  "KD001 bad form")

(def ^{:stratum 0} debt-src
  "A namespace with one line the stand-in reports."
  "(ns debt)\nbad\n")

(defn ^{:stratum 0} private-tmp-env
  "This process's environment with TMPDIR set to DIR: as
   :execution/git-env, it makes the base export land in DIR."
  [dir]
  (assoc (into {} (System/getenv)) "TMPDIR" dir))

(def ^{:stratum 0} wide-src
  "A namespace the stand-in reports over budget (by its name)."
  "(ns wide)\n")

(def ^{:stratum 0} verify-artifact
  "The artifact verify's gates check: the test verdict, naming no base."
  {:verify/tests-passed? true})

(defn ^{:stratum 0} write!
  "Write `files` ({path content}) into the worktree DIR without committing."
  [dir files]
  (doseq [[path content] files]
    (let [f (java.io.File. ^String dir ^String path)]
      (.mkdirs (.getParentFile f))
      (spit f content))))

(defn ^{:stratum 0} check
  "Run the :lint gate on DIR, measured from the commit BASE; ARTIFACT adds
   to the artifact that names BASE."
  ([dir base] (check dir base {}))
  ([dir base ctx] (check dir base ctx {}))
  ([dir base ctx artifact]
   (gate/check-gate :lint (merge {:code/base-refs [base]} artifact)
                    (merge {:execution/worktree-path dir} ctx))))

(defn ^{:stratum 0} required
  "FILES with its config marked `:lint/required? true`."
  [files]
  (update files ".miniforge/config.edn" #(pr-str (assoc (edn/read-string %) :lint/required? true))))

(defn ^{:stratum 0} outcome
  "RESULT as [passed? first-error-type first-warning-type]."
  [result]
  [(:passed? result) (-> result :errors first :type) (-> result :warnings first :type)])

(def ^{:stratum 0} unrelated-edit
  "A change to a file the repository-wide stand-in is given and ignores."
  {"src/narrow.clj" "(ns narrow)\n(def x 1)\n"})

(def ^{:stratum 0} broken-marker
  "The file whose presence fails the repository-wide stand-in, which
   prints the namespace it holds as one a task cannot load."
  "BROKEN")

(def ^{:stratum 0} missing-namespace
  "The namespace `broken-marker` holds at a base that fails the check."
  "version1/interface")

(def ^{:stratum 0} other-missing-namespace
  "A namespace that differs from `missing-namespace` only in a digit."
  "version2/interface")

(def ^{:stratum 0} broken-prefix
  "How the repository-wide stand-in starts the line it prints for
   `broken-marker`, before the namespace that file holds."
  "task cli: cannot load ")

(def ^{:stratum 0} worse-marker
  "A second file whose presence fails the repository-wide stand-in."
  "WORSE")

(def ^{:stratum 0} worse-line
  "The line the repository-wide stand-in prints for `worse-marker`."
  "task lint: WORSE")

(def ^{:stratum 0} killed-marker
  "A file whose presence makes the repository-wide stand-in SIGKILL
   itself once it has printed its other lines."
  "KILLED")

(def ^{:stratum 0} required-file
  "A namespace file a task the repository-wide stand-in checks requires."
  "src/narrow.clj")

(def ^{:stratum 0} renamed-file
  "Where a change moves `required-file`: a path whose extension no
   declared linter covers."
  "src/narrow.txt")

(def ^{:stratum 0} killed-exit
  "The exit code a linter SIGKILL ended reports: 128 plus 9."
  137)

(def ^{:stratum 0} required-missing-line
  "The line the repository-wide stand-in prints once `required-file` is
   gone."
  "task cli: cannot load narrow")

(defn ^{:stratum 0} host-executor
  "An :execution/execute-fn that runs each command line with sh in its
   :workdir (else DIR), recording [command opts] into CALLS."
  [dir calls]
  (fn [_executor _env-id command opts]
    (swap! calls conj [command opts])
    (let [r (shell/sh "sh" "-c" command :dir (get opts :workdir dir))]
      {:ok? true :data {:exit-code (:exit r) :stdout (:out r) :stderr (:err r)}})))

(def ^{:stratum 0} tool-missing-line
  "What a stand-in prints when the tool behind it is not installed."
  "missing-plugin")

(defn ^{:stratum 0} exits-printing
  "A lint.sh that names none of its files: it prints LINE on stderr, when
   given one, and exits with STATUS."
  ([status] (exits-printing status nil))
  ([status line]
   (str (when line (str "echo " line " >&2\n")) "exit " status "\n")))

(defn ^{:stratum 0} timing-out
  "`subprocess/run-bounded` as it is, but for a call whose argv STOPPED?
   accepts: that call is stopped at its deadline, having read nothing."
  [stopped?]
  (let [run subprocess/run-bounded]
    (fn [argv opts]
      (if (stopped? argv)
        (git-fixture/ended :timed-out)
        (run argv opts)))))

(deftest ^{:stratum 0} test-nowhere-to-run-skips-with-a-warning
  (let [result (gate/check-gate :lint {:code/base-refs ["HEAD"]} {})]
    (is (true? (:passed? result)))
    (is (= :lint-skipped (-> result :warnings first :type)))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} broken-line
  "The line the repository-wide stand-in prints for `missing-namespace`."
  (str broken-prefix missing-namespace))

(defn ^{:stratum 1} executor-failing
  "`host-executor`, except that every git SUBCOMMAND exits 128."
  [dir subcommand]
  (let [run (host-executor dir (atom []))]
    (fn [executor env-id command opts]
      (if (str/includes? command (str "'" subcommand "'"))
        {:ok? false :data {:exit-code 128 :stdout "" :stderr "fatal: simulated"}}
        (run executor env-id command opts)))))

(deftest ^{:stratum 1} test-a-repo-without-a-declaration-passes-silently
  (doseq [files [{"src/narrow.clj" "(ns narrow)\n"}
                 {".miniforge/config.edn" (pr-str {:lint/required? false :lint/linters []})}]]
    (testing (str "given base files " (pr-str (keys files)) " → passes with no warning")
      (let [dir  (git-fixture/temp-git-repo files)
            base (git-fixture/head-of dir)]
        (write! dir {"src/wide.clj" wide-src})
        (is (= {:passed? true} (select-keys (check dir base) [:passed? :warnings])))))))

(deftest ^{:stratum 1} test-required-lint-with-no-linter-denies
  (doseq [config [{:lint/required? true} {:lint/required? true :lint/linters []}]]
    (testing (str "given " (pr-str config) " → denied: the required lint cannot run")
      (let [dir  (git-fixture/temp-git-repo {".miniforge/config.edn" (pr-str config)})
            base (git-fixture/head-of dir)]
        (write! dir {"src/wide.clj" wide-src})
        (is (= [false :lint-undeclared nil] (outcome (check dir base)))))))
  (testing "given :lint/required? that is not a boolean → the declaration is unusable"
    (let [dir (git-fixture/temp-git-repo {".miniforge/config.edn" (pr-str {:lint/required? "yes"})})]
      (is (= :lint-declaration (-> (check dir (git-fixture/head-of dir)) :errors first :type))))))

(deftest ^{:stratum 1} test-an-unusable-declaration-denies
  (testing "given linters missing their :command → denied, naming the config"
    (let [dir    (git-fixture/temp-git-repo
                  {".miniforge/config.edn" (pr-str {:lint/linters [{:id :x :extensions ["clj"]}]})})
          result (check dir (git-fixture/head-of dir))]
      (is (false? (:passed? result)))
      (is (= :lint-declaration (-> result :errors first :type)))
      (is (str/includes? (-> result :errors first :message) ".miniforge/config.edn"))))
  (testing "given :lint/linters that is a number, not a vector → denied, not thrown"
    (let [dir (git-fixture/temp-git-repo {".miniforge/config.edn" (pr-str {:lint/linters 5})})]
      (is (= :lint-declaration (-> (check dir (git-fixture/head-of dir)) :errors first :type)))))
  (testing "given a config that is not EDN → denied"
    (let [dir (git-fixture/temp-git-repo {".miniforge/config.edn" "{:lint/linters"})]
      (is (false? (:passed? (check dir (git-fixture/head-of dir)))))))
  (testing "given a second form after the config map → denied, not read as the first form alone"
    (let [dir (git-fixture/temp-git-repo {".miniforge/config.edn" (str "{}\n" (declaration-edn ["true"]))})]
      (is (= :lint-declaration (-> (check dir (git-fixture/head-of dir)) :errors first :type))))))

(deftest ^{:stratum 1} test-a-linter-that-cannot-start-denies
  (testing "given a command that cannot start → denied as a check that never finished"
    (let [dir    (git-fixture/temp-git-repo
                  {".miniforge/config.edn" (declaration-edn ["miniforge-no-such-linter"])})
          base   (git-fixture/head-of dir)
          _      (write! dir {"src/wide.clj" wide-src})
          result (check dir base)]
      (is (false? (:passed? result)))
      (is (str/includes? (-> result :errors first :check/unfinished) "could not start")))))

(deftest ^{:stratum 1} test-an-empty-config-declares-nothing
  (let [dir  (git-fixture/temp-git-repo {".miniforge/config.edn" ""})
        base (git-fixture/head-of dir)]
    (write! dir {"src/wide.clj" wide-src})
    (is (= {:passed? true} (select-keys (check dir base) [:passed? :warnings])))))

(def ^{:stratum 1} declared-base
  "Base-commit files of a repo that declares a stratum-lint stand-in,
   lint.sh: an SL003 line for each file named *wide*, a finding for each
   line holding `bad` in a file named *debt* and, when such a file holds
   `stray`, one on a path it was not given, when it holds `fatal`, a
   failure with no position, when it holds `scan`, an SL003 line for each
   src/*wide* path, as a linter that walks a directory does, and when it
   holds `killed`, its findings so far and then its own SIGKILL. Also a
   refusal for any file it should never be given (not Clojure), a clean
   exit on any option, as a real linter does for `--version`, and a
   closing summary whose number changes each run."
  {".miniforge/config.edn" (declaration-edn ["sh" "lint.sh"])
   "lint.sh"               (str "status=0\n"
                                "for f in \"$@\"; do\n"
                                "  case \"$f\" in\n"
                                "    -*) exit 0;;\n"
                                "    *.md) echo \"$f: not a Clojure file\"; status=2;;\n"
                                "    *wide*) echo \"$f:40:1: " sl003-finding "\"; status=1;;\n"
                                "    *debt*) for n in $(grep -n bad \"$f\" | cut -d: -f1); do\n"
                                "      echo \"$f:$n:1: " debt-finding "\"; status=1; done\n"
                                "      if grep -q stray \"$f\"; then echo \"elsewhere.clj:1:1: " debt-finding "\"; status=1; fi\n"
                                "      if grep -q fatal \"$f\"; then echo \"fatal: cannot check $f\"; status=1; fi\n"
                                "      if grep -q scan \"$f\"; then for w in src/*wide*; do echo \"$w:40:1: " sl003-finding "\"; status=1; done; fi\n"
                                "      if grep -q killed \"$f\"; then kill -9 $$; fi;;\n"
                                "  esac\n"
                                "done\n"
                                "echo \"linted in $$ms\"\n"
                                "exit $status\n")
   "src/narrow.clj"        "(ns narrow)\n"})

(def ^{:stratum 1} repository-base
  "Base-commit files of a repo that declares a stand-in for a linter of the
   whole repository, repo.sh, as :scope :repository: it ignores the paths
   it is given and, like such a linter, prints only what fails: a line of
   its own while `broken-marker`, or `worse-marker`, is in the tree, and
   once `required-file` is not. While `killed-marker` is in the tree, it
   then SIGKILLs itself."
  {".miniforge/config.edn" (declaration-edn ["sh" "repo.sh"] :scope :repository)
   "repo.sh"               (str "status=0\n"
                                "if [ -e " broken-marker " ]; then echo \"" broken-prefix "$(cat " broken-marker ")\"; status=1; fi\n"
                                "if [ -e " worse-marker " ]; then echo \"" worse-line "\"; status=1; fi\n"
                                "if [ ! -e " required-file " ]; then echo \"" required-missing-line "\"; status=1; fi\n"
                                "if [ -e " killed-marker " ]; then kill -9 $$; fi\n"
                                "exit $status\n")
   required-file           "(ns narrow)\n"})

(defn ^{:stratum 1} changed-linter-result
  "The :lint gate's result for `unrelated-edit` in a repo whose base
   commit holds BASE-FILES with ORIGINAL as lint.sh, and whose worktree
   has HEAD as lint.sh."
  [base-files original head]
  (let [dir  (git-fixture/temp-git-repo (assoc base-files "lint.sh" original))
        base (git-fixture/head-of dir)]
    (write! dir (assoc unrelated-edit "lint.sh" head))
    (check dir base)))

(deftest ^{:stratum 1} test-a-capsule-without-the-linter-denies-as-unfinished
  (let [dir   (git-fixture/temp-git-repo
               {".miniforge/config.edn" (declaration-edn ["miniforge-no-such-linter"])})
        base  (git-fixture/head-of dir)
        _     (write! dir {"src/wide.clj" wide-src})
        error (-> (check dir base {:execution/execute-fn      (host-executor dir (atom []))
                                   :execution/capsule-workdir dir})
                  :errors first)]
    (testing "given a linter the capsule does not have → denied, marked as a check that never finished"
      (is (= :lint-failed (:type error)))
      (is (str/includes? (str (:check/unfinished error)) "could not start")))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-linter-that-fails-the-same-way-at-the-base-cannot-run
  (let [script  (exits-printing 1 tool-missing-line)
        result  (changed-linter-result declared-base script script)
        [error] (:errors result)
        reason  (:check/unfinished error)]
    (testing "given a linter that exits 1 with one line, naming no file, at head and base → one error, unfinished"
      (is (= [false :lint-failed nil] (outcome result)))
      (is (= 1 (count (:errors result))))
      (is (str/includes? reason "stratum-lint"))
      (is (str/includes? reason "cannot run here"))
      (is (str/includes? reason "base commit")))
    (testing "given that error → the linter's output is in the message and not in the reason"
      (is (not (str/includes? reason tool-missing-line)))
      (is (= (str reason "\n" tool-missing-line) (:message error))))))

(deftest ^{:stratum 2} test-a-failure-the-base-is-not-shown-to-share-keeps-its-plain-error
  (let [failing (exits-printing 1 tool-missing-line)
        loading #(exits-printing 1 (str broken-prefix %))]
    (doseq [[given base-files original head]
            [["a base run that prints another line" declared-base (exits-printing 1 "another-line") failing]
             ["a base line that differs only in a digit" declared-base (loading missing-namespace) (loading other-missing-namespace)]
             ["head and base runs that print nothing" declared-base (exits-printing 1) (exits-printing 1)]
             ["a base run that exits 0" declared-base (exits-printing 0 tool-missing-line) failing]
             ["a base that holds none of the files" (dissoc declared-base required-file) failing failing]]]
      (testing (str "given " given " → one error, not unfinished")
        (let [result (changed-linter-result base-files original head)]
          (is (= [false :lint-failed nil] (outcome result)))
          (is (= 1 (count (:errors result))))
          (is (not (contains? (first (:errors result)) :check/unfinished))))))))

(deftest ^{:stratum 2} test-a-base-read-that-does-not-finish-is-the-only-denial
  (let [script (exits-printing 1 tool-missing-line)
        edited (key (first unrelated-edit))]
    (doseq [[given stopped?] [["the base's listing of the file" #(and (some #{"ls-tree"} %) (some #{edited} %))]
                              ["the base tree's export" #(= ["sh" "-c"] (take 2 %))]]]
      (testing (str "given a linter that names no file, and " given " timing out → only the unfinished read denies")
        (with-redefs [subprocess/run-bounded (timing-out stopped?)]
          (is (= [[:lint-git-unfinished true]]
                 (mapv (juxt :type (comp string? :check/unfinished))
                       (:errors (changed-linter-result declared-base script script))))))))
    (testing "given two edited files, and the base's listing of the first timing out → only the unfinished read denies"
      (let [second-file "src/second.clj"
            dir  (git-fixture/temp-git-repo (assoc declared-base "lint.sh" script second-file "(ns second)\n"))
            base (git-fixture/head-of dir)]
        (write! dir (assoc unrelated-edit second-file "(ns second)\n(def y 2)\n"))
        (with-redefs [subprocess/run-bounded (timing-out #(and (some #{"ls-tree"} %) (some #{edited} %)))]
          (is (= [[:lint-git-unfinished true]]
                 (mapv (juxt :type (comp string? :check/unfinished))
                       (:errors (check dir base))))))))))

(deftest ^{:stratum 2} test-a-linter-that-cannot-run-and-a-new-finding-both-deny
  (let [broken {:id :broken :extensions ["clj"] :command ["sh" "broken.sh"]}
        debt   {:id :debt :extensions ["clj"] :command ["sh" "lint.sh"]}
        dir    (git-fixture/temp-git-repo
                (assoc declared-base
                       ".miniforge/config.edn" (pr-str {:lint/linters [broken debt]})
                       "broken.sh" (exits-printing 1 tool-missing-line)))
        base   (git-fixture/head-of dir)
        _      (write! dir (assoc unrelated-edit "src/debt.clj" debt-src))
        errors (:errors (check dir base))]
    (testing "given one linter that cannot run and one with a new finding → both errors, only the first unfinished"
      (is (= [:broken :debt] (mapv :linter errors)))
      (is (= [true false] (mapv #(contains? % :check/unfinished) errors)))
      (is (str/includes? (:message (second errors)) debt-finding)))))

(deftest ^{:stratum 2} test-an-over-budget-file-denies-with-the-linter-output
  (let [dir  (git-fixture/temp-git-repo declared-base)
        base (git-fixture/head-of dir)
        _    (write! dir {"src/wide.clj" wide-src "README.md" "notes\n"})
        result (check dir base)
        [error & more] (:errors result)]
    (testing "given an attempt that adds an over-budget namespace → denied"
      (is (false? (:passed? result)))
      (is (nil? more)))
    (testing "the error names the linter and the one file it denies"
      (is (= :stratum-lint (:linter error)))
      (is (= ["src/wide.clj"] (:files error))))
    (testing "the linter's output reaches the message verbatim"
      (is (str/includes? (:message error) (str "src/wide.clj:40:1: " sl003-finding))))
    (testing "a changed file without a declared extension is never given to it"
      (is (not (str/includes? (:message error) "README.md"))))))

(deftest ^{:stratum 2} test-verify-lints-from-the-environment-base
  (let [dir  (git-fixture/temp-git-repo declared-base)
        base (git-fixture/head-of dir)
        _    (write! dir {"src/wide.clj" wide-src})
        ctx  {:execution/worktree-path dir}
        env  {:execution/environment-metadata {:base-sha base}}]
    (testing "given verify's artifact and the environment's base SHA → the declared linter runs"
      (is (= [:stratum-lint] (mapv :linter (:errors (gate/check-gate :lint verify-artifact (merge ctx env)))))))
    (testing "given neither → skipped with a warning, never a silent pass"
      (is (= :lint-skipped (-> (gate/check-gate :lint verify-artifact ctx) :warnings first :type))))))

(deftest ^{:stratum 2} test-only-changed-files-are-linted
  (let [dir  (git-fixture/temp-git-repo (assoc declared-base "src/wide.clj" wide-src))
        base (git-fixture/head-of dir)]
    (testing "given an over-budget file at the base that the change leaves alone → passes"
      (write! dir {"src/narrow.clj" "(ns narrow)\n(def x 1)\n"})
      (is (true? (:passed? (check dir base)))))
    (testing "given a change that also deletes that file → passes with no warning: a deleted file is not linted"
      (.delete (File. ^String dir "src/wide.clj"))
      (is (= [true nil nil] (outcome (check dir base)))))))

(deftest ^{:stratum 2} test-an-artifact-naming-a-file-is-linted-alone
  (let [dir  (git-fixture/temp-git-repo declared-base)
        base (git-fixture/head-of dir)]
    (write! dir {"src/wide.clj" wide-src "src/narrow.clj" "(ns narrow)\n(def x 1)\n"})
    (testing "given a policy rule's per-file artifact for a clean file → passes"
      (is (true? (:passed? (check dir base {} {:artifact/path "src/narrow.clj"})))))
    (testing "given one for the over-budget file → denied for that file only"
      (is (= ["src/wide.clj"] (-> (check dir base {} {:artifact/path "src/wide.clj"}) :errors first :files))))
    (testing "given one for a file the change leaves alone → nothing to lint"
      (is (true? (:passed? (check dir base {} {:artifact/path "lint.sh"})))))))

(deftest ^{:stratum 2} test-an-earlier-committed-attempt-is-still-linted
  (let [dir  (git-fixture/temp-git-repo declared-base)
        base (git-fixture/head-of dir)]
    (git-fixture/persist-attempt! dir {"src/wide.clj" wide-src})
    (testing "given the file was committed by phase-boundary persistence → still denied"
      (is (false? (:passed? (check dir base)))))))

(deftest ^{:stratum 2} test-a-symlink-replaced-by-a-file-is-linted
  (let [dir  (git-fixture/temp-git-repo declared-base)
        link (File. ^String dir "src/wide.clj")]
    (Files/createSymbolicLink (.toPath link) (.toPath (File. "narrow.clj")) (make-array FileAttribute 0))
    (git-fixture/persist-attempt! dir {})
    (let [base (git-fixture/head-of dir)]
      (.delete link)
      (write! dir {"src/wide.clj" wide-src})
      (testing "given a tracked symlink the change turns into an over-budget file → denied"
        (is (false? (:passed? (check dir base))))))))

(deftest ^{:stratum 2} test-the-declaration-is-read-at-the-base-only
  (let [dir  (git-fixture/temp-git-repo declared-base)
        base (git-fixture/head-of dir)]
    (write! dir {"src/wide.clj"          wide-src
                 ".miniforge/config.edn" (declaration-edn ["true"])})
    (testing "given the worktree rewrites the declaration to a no-op → the base's linter still denies"
      (is (false? (:passed? (check dir base)))))))

(deftest ^{:stratum 2} test-required-lint-denies-files-no-linter-covers
  (let [dir  (git-fixture/temp-git-repo (required declared-base))
        base (git-fixture/head-of dir)]
    (testing "given only files a declared linter covers, and they pass → passes"
      (write! dir {"src/narrow.clj" "(ns narrow)\n(def x 1)\n"})
      (is (= [true nil nil] (outcome (check dir base)))))
    (testing "given a changed file with no declared linter → denied, naming it"
      (write! dir {"README.md" "notes\n" "Makefile" "all:\n"})
      (let [result (check dir base)]
        (is (= [false :lint-uncovered nil] (outcome result)))
        (is (= ["Makefile" "README.md"] (-> result :errors first :files)))))
    (testing "given the worktree turns the requirement off → the base still requires it"
      (write! dir {".miniforge/config.edn" (declaration-edn ["sh" "lint.sh"])})
      (is (= :lint-uncovered (-> (check dir base) :errors last :type))))))

(deftest ^{:stratum 2} test-a-governed-run-lints-through-the-executor
  (let [dir   (git-fixture/temp-git-repo declared-base)
        base  (git-fixture/head-of dir)
        calls (atom [])
        _     (write! dir {"src/wide.clj" wide-src})
        result (check dir base {:execution/execute-fn      (host-executor dir calls)
                                :execution/capsule-workdir dir})
        [command opts] (last (filter #(str/starts-with? (first %) "'sh' 'lint.sh'") @calls))]
    (testing "given an executor → the linter runs through it, in the capsule workdir"
      (is (false? (:passed? result)))
      (is (str/starts-with? command "'sh' 'lint.sh' 'src/wide.clj' "))
      (is (= dir (:workdir opts)))
      (is (pos-int? (:timeout-ms opts))))
    (testing "its output reaches the denial"
      (is (str/includes? (-> result :errors first :message) sl003-finding)))))

(deftest ^{:stratum 2} test-a-file-named-like-an-option-is-linted
  (let [dir  (git-fixture/temp-git-repo declared-base)
        base (git-fixture/head-of dir)]
    (write! dir {"--wide.clj" wide-src})
    (testing "given a changed file named --wide.clj → the linter gets ./--wide.clj and denies"
      (is (str/includes? (-> (check dir base) :errors first :message)
                         (str "./--wide.clj:40:1: " sl003-finding))))))

(deftest ^{:stratum 2} test-a-git-failure-never-passes-as-no-declaration
  (let [dir  (git-fixture/temp-git-repo declared-base)
        base (git-fixture/head-of dir)
        _    (write! dir {"src/wide.clj" wide-src})
        via  #(check dir base {:execution/execute-fn (executor-failing dir %)})]
    (testing "given git cannot list the base → skipped with a warning"
      (is (= [true :lint-skipped] ((juxt :passed? (comp :type first :warnings)) (via "ls-tree")))))
    (testing "given the declaration is listed but git cannot read it → denied"
      (is (= :lint-declaration (-> (via "cat-file") :errors first :type))))
    (testing "given git cannot list the changed files → denied"
      (is (= :lint-unlisted-changes (-> (via "diff") :errors first :type))))))

(deftest ^{:stratum 2} test-findings-the-base-already-has-warn
  (let [dir    (git-fixture/temp-git-repo (assoc declared-base "src/debt.clj" debt-src))
        base   (git-fixture/head-of dir)
        tmp    (str (Files/createTempDirectory "lint-export" (make-array FileAttribute 0)))
        _      (write! dir {"src/debt.clj" "(ns debt)\n;; a line above it\nbad\n"})
        result (check dir base {:execution/git-env (private-tmp-env tmp)})]
    (testing "given a change that moves a finding the base has → passes with a warning"
      (is (= [true nil :lint-base-findings] (outcome result)))
      (is (str/includes? (-> result :warnings first :message) (str "src/debt.clj:3:1: " debt-finding))))
    (testing "the warning holds what else the linter printed, which can say how to clear the finding"
      (is (re-find #"linted in \d+ms" (-> result :warnings first :message))))
    (testing "the base export is removed once the check ends"
      (is (empty? (.list (File. ^String tmp)))))))

(deftest ^{:stratum 2} test-a-finding-the-base-lacks-denies
  (let [dir     (git-fixture/temp-git-repo (assoc declared-base "src/debt.clj" debt-src))
        base    (git-fixture/head-of dir)
        _       (write! dir {"src/debt.clj" "(ns debt)\nbad\nbad\n" "src/new_debt.clj" "bad\n"})
        message (-> (check dir base) :errors first :message)
        [shown noted] (str/split message #"The task's base commit already reports")]
    (testing "given one more of a finding the base has, and a new file with one → denied"
      (is (str/includes? shown (str "src/debt.clj:3:1: " debt-finding)))
      (is (str/includes? shown (str "src/new_debt.clj:1:1: " debt-finding))))
    (testing "the finding the base has is left out of the output, and shown as the base's"
      (is (not (str/includes? shown (str "src/debt.clj:2:1: " debt-finding))))
      (is (str/includes? noted (str "src/debt.clj:2:1: " debt-finding))))))

(deftest ^{:stratum 2} test-a-finding-on-a-path-not-linted-denies
  (let [dir    (git-fixture/temp-git-repo (assoc declared-base "src/debt.clj" debt-src))
        base   (git-fixture/head-of dir)
        _      (write! dir {"src/debt.clj" "(ns debt)\n;; stray\nbad\n"})
        result (check dir base)]
    (testing "given every finding on the linted file is the base's, but one more names another path → denied"
      (is (= [false :lint-failed nil] (outcome result)))
      (is (str/includes? (-> result :errors first :message) (str "elsewhere.clj:1:1: " debt-finding))))))

(deftest ^{:stratum 2} test-a-failure-the-base-run-lacks-denies
  (let [dir    (git-fixture/temp-git-repo (assoc declared-base "src/debt.clj" debt-src))
        base   (git-fixture/head-of dir)
        _      (write! dir {"src/debt.clj" "(ns debt)\n;; fatal\nbad\n"})
        result (check dir base)]
    (testing "given every finding is the base's, but the linter also reports a failure the base run does not → denied"
      (is (= [false :lint-failed nil] (outcome result)))
      (is (str/includes? (-> result :errors first :message) "fatal: cannot check src/debt.clj")))))

(deftest ^{:stratum 2} test-a-linter-a-signal-ended-denies
  (let [dir    (git-fixture/temp-git-repo (assoc declared-base "src/debt.clj" debt-src))
        base   (git-fixture/head-of dir)
        _      (write! dir {"src/debt.clj" "(ns debt)\n;; killed\nbad\n"})
        result (check dir base)]
    (testing "given a linter killed after printing only a finding the base has → denied as unfinished"
      (is (= [false :lint-failed nil] (outcome result)))
      (is (= killed-exit (-> result :errors first :exit)))
      (is (some? (-> result :errors first :check/unfinished))))))

(deftest ^{:stratum 2} test-a-finding-the-base-reads-through-a-symlink-excuses-nothing
  (let [dir  (git-fixture/temp-git-repo (assoc declared-base "src/debt.clj" "(ns debt)\n;; scan\nbad\n"))
        link (File. ^String dir "src/wide.clj")]
    (Files/createSymbolicLink (.toPath link) (.toPath (File. "narrow.clj")) (make-array FileAttribute 0))
    (git-fixture/persist-attempt! dir {})
    (let [base (git-fixture/head-of dir)]
      (.delete link)
      (write! dir {"src/wide.clj" wide-src "src/debt.clj" debt-src})
      (testing "given a symlink turned into an over-budget file, and a base run that reports that path by scanning src/ → denied"
        (is (= [false :lint-failed nil] (outcome (check dir base))))))))

(deftest ^{:stratum 2} test-base-findings-past-the-limit-are-cut
  (let [many  (str/join (repeat 2000 "bad\n"))
        dir   (git-fixture/temp-git-repo (assoc declared-base "src/debt.clj" (str "(ns debt)\n" many)))
        base  (git-fixture/head-of dir)
        ctx   {:execution/execute-fn      (host-executor dir (atom []))
               :execution/capsule-workdir dir}
        limit (+ finding/max-output-chars 1024)]
    (write! dir {"src/debt.clj" (str "(ns debt)\n;; moved\n" many)})
    (testing "given an executor's uncapped output with more base findings than one message holds → the warning is cut at the limit"
      (let [message (-> (check dir base ctx) :warnings first :message)]
        (is (str/includes? message "[output cut at"))
        (is (< (count message) limit))))
    (write! dir {"src/debt.clj" (str "(ns debt)\n" many "bad\n")})
    (testing "given one more finding than the base beside them → it is shown, and the base's are cut to fit"
      (let [message (-> (check dir base ctx) :errors first :message)]
        (is (str/includes? message (str "src/debt.clj:2002:1: " debt-finding)))
        (is (< (count message) limit))))))

(deftest ^{:stratum 2} test-a-governed-run-compares-with-the-base-through-the-executor
  (let [dir   (git-fixture/temp-git-repo (assoc declared-base "src/debt.clj" debt-src))
        base  (git-fixture/head-of dir)
        calls (atom [])
        _     (write! dir {"src/debt.clj" "(ns debt)\n\nbad\n"})
        result (check dir base {:execution/execute-fn      (host-executor dir calls)
                                :execution/capsule-workdir dir})]
    (testing "given an executor → the base's linter runs through it, in the exported tree"
      (is (= [true nil :lint-base-findings] (outcome result)))
      (is (some (fn [[_ opts]] (str/ends-with? (str (:workdir opts)) "/tree")) @calls)))))

(deftest ^{:stratum 2} test-a-repository-linter-compares-its-whole-report-with-the-base
  (testing "given a base that already fails the check, and an unrelated edit → passes with a warning"
    (let [dir    (git-fixture/temp-git-repo (assoc repository-base broken-marker missing-namespace))
          base   (git-fixture/head-of dir)
          _      (write! dir unrelated-edit)
          result (check dir base)]
      (is (= [true nil :lint-base-findings] (outcome result)))
      (is (str/includes? (-> result :warnings first :message) broken-line))))
  (testing "given a base that fails the check two ways, and a change that fixes one → passes with a warning"
    (let [dir    (git-fixture/temp-git-repo (assoc repository-base broken-marker missing-namespace worse-marker ""))
          base   (git-fixture/head-of dir)
          _      (write! dir unrelated-edit)
          _      (.delete (File. ^String dir ^String worse-marker))
          result (check dir base)]
      (is (= [true nil :lint-base-findings] (outcome result)))
      (is (str/includes? (-> result :warnings first :message) broken-line))
      (is (not (str/includes? (-> result :warnings first :message) worse-line)))))
  (testing "given a base that passes the check, and a change that fails it → denied"
    (let [dir  (git-fixture/temp-git-repo repository-base)
          base (git-fixture/head-of dir)
          _    (write! dir (assoc unrelated-edit broken-marker missing-namespace))]
      (is (= [false :lint-failed nil] (outcome (check dir base))))))
  (testing "given a base that fails the check, and a change whose failure differs only in a digit → denied"
    (let [dir    (git-fixture/temp-git-repo (assoc repository-base broken-marker missing-namespace))
          base   (git-fixture/head-of dir)
          _      (write! dir (assoc unrelated-edit broken-marker other-missing-namespace))
          result (check dir base)]
      (is (= [false :lint-failed nil] (outcome result)))
      (is (str/includes? (-> result :errors first :message) other-missing-namespace))))
  (testing "given a base that fails the check, and a change that fails it one more way → denied for that line only"
    (let [dir           (git-fixture/temp-git-repo (assoc repository-base broken-marker missing-namespace))
          base          (git-fixture/head-of dir)
          _             (write! dir (assoc unrelated-edit worse-marker ""))
          message       (-> (check dir base) :errors first :message)
          [shown noted] (str/split message #"The task's base commit fails this check too")]
      (is (str/includes? shown worse-line))
      (is (not (str/includes? shown broken-line)))
      (is (str/includes? noted broken-line)))))

(deftest ^{:stratum 2} test-a-repository-linter-runs-on-deletions-and-a-kill-denies
  (testing "given a base that passes the check, and a change that only deletes a file a task requires → denied"
    (let [dir    (git-fixture/temp-git-repo repository-base)
          base   (git-fixture/head-of dir)
          _      (.delete (File. ^String dir ^String required-file))
          result (check dir base)]
      (is (= [false :lint-failed nil] (outcome result)))
      (is (str/includes? (-> result :errors first :message) required-missing-line))))
  (testing "given a base that passes the check, and a committed rename of a file a task requires to an extension no linter covers → denied"
    (let [dir    (git-fixture/temp-git-repo repository-base)
          base   (git-fixture/head-of dir)
          _      (.delete (File. ^String dir ^String required-file))
          _      (git-fixture/persist-attempt! dir {renamed-file (get repository-base required-file)})
          result (check dir base)]
      (is (= [false :lint-failed nil] (outcome result)))
      (is (str/includes? (-> result :errors first :message) required-missing-line))))
  (testing "given a check a signal ends in both trees, after the same lines → denied as unfinished"
    (let [dir    (git-fixture/temp-git-repo (assoc repository-base broken-marker missing-namespace killed-marker ""))
          base   (git-fixture/head-of dir)
          _      (write! dir unrelated-edit)
          result (check dir base)]
      (is (= [false :lint-failed nil] (outcome result)))
      (is (= killed-exit (-> result :errors first :exit)))
      (is (some? (-> result :errors first :check/unfinished))))))
