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
(ns staged-test
  "Pins which staged paths the pre-commit hook's lint and format steps
   check (`staged/files`) and which have unstaged changes
   (`staged/unstaged`), and that the Markdown step (`fmt/md-staged`)
   leaves those changes unstaged, against a real index in a scratch
   repository under java.io.tmpdir, deleted afterwards."
  (:require [babashka.process :as p]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} ^:private delete-tree!
  "Recursively delete `f`, children before their parents."
  [f]
  (doseq [child (reverse (file-seq (io/file f)))]
    (.delete child)))

(defn ^{:stratum 0} ^:private hermetic-git-env
  "The process environment without any `GIT_*` variable, with both config
   scopes pointed at the empty file `empty-config` and a fixed identity.
   The hook exports `GIT_DIR` and `GIT_INDEX_FILE`, which would otherwise
   aim the scratch repo's git at the real repository."
  [empty-config]
  (let [cfg (str empty-config)]
    (->> (System/getenv)
         (remove (fn [[k _]] (str/starts-with? k "GIT_")))
         (into {})
         (merge {"GIT_CONFIG_GLOBAL"   cfg
                 "GIT_CONFIG_SYSTEM"   cfg
                 "GIT_AUTHOR_NAME"     "staged-test"
                 "GIT_AUTHOR_EMAIL"    "staged-test@example.invalid"
                 "GIT_COMMITTER_NAME"  "staged-test"
                 "GIT_COMMITTER_EMAIL" "staged-test@example.invalid"}))))

(defn ^{:stratum 0} ^:private stub-markdownlint!
  "An executable `markdownlint` in DIR that appends each call's arguments,
   a line a call, to LOG. Like markdownlint, it reads its options up to
   `--` and refuses one it does not know, `--fix` aside, with exit 1. A
   `--fix` call then exits 0. Any other call lints the paths after the
   options in the directory it runs in: it exits 2 when that directory has
   no .markdownlint.jsonc, skips a path that starts with a line of its
   .markdownlintignore, and exits 1 for a file that holds the line BAD."
  [dir log]
  (let [f (io/file dir "markdownlint")]
    (spit f (str "#!/bin/sh\nprintf '%s\\n' \"$*\" >> '" log "'\n"
                 "fix=\n"
                 "while [ $# -gt 0 ]; do case \"$1\" in\n"
                 "  --fix) fix=1; shift;;\n"
                 "  --) shift; break;;\n"
                 "  -*) echo \"error: unknown option '$1'\" >&2; exit 1;;\n"
                 "  *) break;;\n"
                 "esac; done\n"
                 "[ -n \"$fix\" ] && exit 0\n"
                 "[ -f .markdownlint.jsonc ] || exit 2\n"
                 "for f in \"$@\"; do\n"
                 "  skip=\n"
                 "  while IFS= read -r p; do [ -n \"$p\" ] && case \"$f\" in \"$p\"*) skip=1;; esac; done < .markdownlintignore\n"
                 "  [ -n \"$skip\" ] && continue\n"
                 "  ! grep -qx BAD \"$f\" || exit 1\n"
                 "done\n"))
    (.setExecutable f true)))

(defn ^{:stratum 0} ^:private probe
  "A bb program that prints what `expr`, a call into `staged`, lists for
   its own working directory, one path a line. `pr-str` keeps a Windows
   path's backslashes."
  [expr]
  (format "(load-file %s) (run! println %s)"
          (pr-str (.getAbsolutePath (io/file "tasks/staged.clj"))) expr))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} ^:private git!
  "Run git in `dir` under `hermetic-git-env`; throws on a non-zero exit."
  [dir empty-config & args]
  (let [{:keys [exit err] :as res}
        (apply p/sh {:dir dir :out :string :err :string
                     :env (hermetic-git-env empty-config)}
               "git" args)]
    (when-not (zero? exit)
      (throw (ex-info "git fixture command failed" {:args args :exit exit :err err})))
    res))

(defn ^{:stratum 1} ^:private listed-at
  "The set `expr`, a production zero-arity call into `staged`, lists in
   `dir`, run in its own bb process, since it answers for the repository
   its process runs in."
  [dir empty-config expr]
  (let [{:keys [out err exit]}
        (p/sh {:dir dir :out :string :err :string :env (hermetic-git-env empty-config)}
              "bb" "-e" (probe expr))]
    (when-not (zero? exit)
      (throw (ex-info "staged probe failed" {:expr expr :exit exit :err err})))
    (set (remove str/blank? (str/split-lines out)))))

(defn ^{:stratum 1} ^:private md-staged-at
  "`fmt/md-staged` run in DIR, in its own bb process on this repository's
   bb.edn (so its :paths, tasks/ among them, resolve from here), with BIN
   ahead on PATH. Returns the process result."
  [dir empty-config bin]
  (p/sh {:dir dir :out :string :err :string
         :env (assoc (hermetic-git-env empty-config)
                     "PATH" (str bin java.io.File/pathSeparator (System/getenv "PATH")))}
        "bb" "--config" (.getAbsolutePath (io/file "bb.edn"))
        "-e" "(require 'fmt) (fmt/md-staged)"))

(defn ^{:stratum 1} ^:private task-at
  "EXPR, a bb program, run in DIR in its own bb process on this
   repository's bb.edn, so the tasks/ namespaces resolve from here.
   Returns the process result."
  [dir empty-config expr]
  (p/sh {:dir dir :out :string :err :string :env (hermetic-git-env empty-config)}
        "bb" "--config" (.getAbsolutePath (io/file "bb.edn")) "-e" expr))

(defn ^{:stratum 1} ^:private restage-at
  "`stratum/restage!` of FILES run in DIR, in its own bb process on this
   repository's bb.edn. Returns the process result."
  [dir empty-config files]
  (p/sh {:dir dir :out :string :err :string :env (hermetic-git-env empty-config)}
        "bb" "--config" (.getAbsolutePath (io/file "bb.edn"))
        "-e" (format "(require 'stratum) (stratum/restage! %s)" (pr-str (vec files)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-renamed-file-is-checked-under-its-new-name
  (testing "given renames with an edit, one to a non-ASCII name, and an added, a modified and a deleted file staged → the new names as they are, the added and the modified file, and not the old names or the deleted file"
    (let [tmp  (.toFile (java.nio.file.Files/createTempDirectory
                         "staged-files" (into-array java.nio.file.attribute.FileAttribute [])))
          cfg  (io/file tmp "gitconfig")
          repo (io/file tmp "repo")]
      (try
        (spit cfg "")
        (.mkdirs repo)
        (git! repo cfg "init" "-q" "-b" "main" ".")
        (doseq [[f body] {"old.clj" "(ns old)\n(def a 1)\n(def b 2)\n(def c 3)\n"
                          "two.clj" "(ns two)\n(def a 1)\n(def b 2)\n(def c 3)\n"
                          "kept.md" "kept\n" "gone.txt" "gone\n"}]
          (spit (io/file repo f) body))
        (git! repo cfg "add" "-A")
        (git! repo cfg "commit" "-qm" "base")
        (git! repo cfg "mv" "old.clj" "new.clj")
        (spit (io/file repo "new.clj") "(ns old)\n(def a 1)\n(def b 2)\n(def c 4)\n")
        (git! repo cfg "mv" "two.clj" "caf\u00e9.clj")
        (spit (io/file repo "caf\u00e9.clj") "(ns two)\n(def a 1)\n(def b 2)\n(def c 4)\n")
        (spit (io/file repo "kept.md") "kept, edited\n")
        (spit (io/file repo "added.md") "added\n")
        (git! repo cfg "rm" "-q" "gone.txt")
        (git! repo cfg "add" "-A")
        (is (= #{"new.clj" "caf\u00e9.clj" "kept.md" "added.md"} (listed-at repo cfg "(staged/files)")))
        (is (= #{} (listed-at repo cfg "(staged/unstaged)")))
        (testing "and a further unstaged edit to the non-ASCII name → listed as unstaged by the same name"
          (spit (io/file repo "caf\u00e9.clj") "(ns two)\n(def a 1)\n(def b 5)\n(def c 4)\n")
          (is (= #{"caf\u00e9.clj"} (listed-at repo cfg "(staged/unstaged)"))))
        (finally (delete-tree! tmp))))))

(deftest ^{:stratum 2} test-markdown-with-unstaged-changes-is-checked-not-restaged
  (testing "given a Markdown file with unstaged changes beyond what is staged, and a fully staged one → only the fully staged one is fixed, and the other's unstaged changes stay unstaged"
    (let [tmp  (.toFile (java.nio.file.Files/createTempDirectory
                         "staged-md" (into-array java.nio.file.attribute.FileAttribute [])))
          cfg  (io/file tmp "gitconfig")
          bin  (io/file tmp "bin")
          log  (io/file tmp "markdownlint.log")
          repo (io/file tmp "repo")]
      (try
        (spit cfg "")
        (.mkdirs bin)
        (stub-markdownlint! bin log)
        (.mkdirs repo)
        (git! repo cfg "init" "-q" "-b" "main" ".")
        (spit (io/file repo ".markdownlint.jsonc") "{}\n")
        (spit (io/file repo ".markdownlintignore") "archive/\n")
        (spit (io/file repo "part.md") "# Part\n\nfirst\n")
        (spit (io/file repo "whole.md") "# Whole\n\nfirst\n")
        (git! repo cfg "add" "-A")
        (git! repo cfg "commit" "-qm" "base")
        (spit (io/file repo "part.md") "# Part\n\nstaged\n")
        (spit (io/file repo "whole.md") "# Whole\n\nstaged\n")
        (git! repo cfg "add" "-A")
        (spit (io/file repo "part.md") "# Part\n\nstaged\n\nunstaged\n")
        (let [{:keys [exit err]} (md-staged-at repo cfg bin)]
          (is (zero? exit) err))
        (is (= "# Part\n\nstaged\n" (:out (git! repo cfg "show" ":part.md"))))
        (is (= #{"part.md"} (listed-at repo cfg "(staged/unstaged)")))
        (is (= #{"-- part.md" "--fix -- whole.md"} (set (str/split-lines (slurp log)))))
        (testing "and a finding in its staged content that the unstaged edit removes → the commit fails, and nothing more is staged"
          (spit (io/file repo "part.md") "# Part\n\nBAD\n")
          (git! repo cfg "add" "part.md")
          (spit (io/file repo "part.md") "# Part\n\nfixed\n")
          (let [{:keys [exit]} (md-staged-at repo cfg bin)]
            (is (= 1 exit)))
          (is (= "# Part\n\nBAD\n" (:out (git! repo cfg "show" ":part.md")))))
        (testing "and the finding only in a file the ignore list names → the commit passes"
          (spit (io/file repo "part.md") "# Part\n\nfixed\n")
          (git! repo cfg "add" "part.md")
          (.mkdirs (io/file repo "archive"))
          (spit (io/file repo "archive" "old.md") "# Old\n\nfirst\n")
          (git! repo cfg "add" "archive/old.md")
          (git! repo cfg "commit" "-qm" "archive")
          (spit (io/file repo "archive" "old.md") "# Old\n\nBAD\n")
          (git! repo cfg "add" "archive/old.md")
          (spit (io/file repo "archive" "old.md") "# Old\n\nfixed\n")
          (let [{:keys [exit err]} (md-staged-at repo cfg bin)]
            (is (zero? exit) err)))
        (testing "and a clean, partly staged file whose name reads as an index stage, 1:<path> → the commit passes"
          (spit (io/file repo "1:notes.md") "# Notes\n\nfirst\n")
          (git! repo cfg "add" "--" ":(literal)1:notes.md")
          (spit (io/file repo "1:notes.md") "# Notes\n\nfirst\n\nunstaged\n")
          (let [{:keys [exit err]} (md-staged-at repo cfg bin)]
            (is (zero? exit) err)))
        (finally (delete-tree! tmp))))))

(deftest ^{:stratum 2} test-markdown-is-left-alone-during-a-merge
  (testing "given a merge in progress that brings a changed Markdown file → the step neither fixes nor checks it, and says it skipped"
    (let [tmp  (.toFile (java.nio.file.Files/createTempDirectory
                         "staged-md-merge" (into-array java.nio.file.attribute.FileAttribute [])))
          cfg  (io/file tmp "gitconfig")
          bin  (io/file tmp "bin")
          log  (io/file tmp "markdownlint.log")
          repo (io/file tmp "repo")]
      (try
        (spit cfg "")
        (.mkdirs bin)
        (stub-markdownlint! bin log)
        (.mkdirs repo)
        (git! repo cfg "init" "-q" "-b" "main" ".")
        (spit (io/file repo "notes.md") "# Notes\n\nbase\n")
        (git! repo cfg "add" "-A")
        (git! repo cfg "commit" "-qm" "base")
        (git! repo cfg "checkout" "-q" "-b" "other")
        (spit (io/file repo "notes.md") "# Notes\n\nother\n")
        (git! repo cfg "commit" "-qam" "other")
        (git! repo cfg "checkout" "-q" "main")
        (git! repo cfg "merge" "-q" "--no-ff" "--no-commit" "other")
        (let [{:keys [exit out]} (md-staged-at repo cfg bin)]
          (is (zero? exit))
          (is (str/includes? out "Markdown formatting skipped")))
        (is (not (.exists log)))
        (finally (delete-tree! tmp))))))

(deftest ^{:stratum 2} test-a-fixed-file-is-restaged-by-its-literal-path
  (testing "given a fully staged Markdown file whose name is a glob, and another file it matches with unstaged changes → only the first is restaged"
    (let [tmp  (.toFile (java.nio.file.Files/createTempDirectory
                         "staged-md-glob" (into-array java.nio.file.attribute.FileAttribute [])))
          cfg  (io/file tmp "gitconfig")
          bin  (io/file tmp "bin")
          log  (io/file tmp "markdownlint.log")
          repo (io/file tmp "repo")]
      (try
        (spit cfg "")
        (.mkdirs bin)
        (stub-markdownlint! bin log)
        (.mkdirs repo)
        (git! repo cfg "init" "-q" "-b" "main" ".")
        (spit (io/file repo "draft*.md") "# Draft\n\nfirst\n")
        (spit (io/file repo "draft-notes.md") "# Notes\n\nfirst\n")
        (git! repo cfg "add" "-A")
        (git! repo cfg "commit" "-qm" "base")
        (spit (io/file repo "draft*.md") "# Draft\n\nstaged\n")
        (git! repo cfg "add" "--" ":(literal)draft*.md")
        (spit (io/file repo "draft-notes.md") "# Notes\n\nunstaged\n")
        (let [{:keys [exit err]} (md-staged-at repo cfg bin)]
          (is (zero? exit) err))
        (is (= #{"draft*.md"} (listed-at repo cfg "(staged/files)")))
        (is (= #{"draft-notes.md"} (listed-at repo cfg "(staged/unstaged)")))
        (finally (delete-tree! tmp))))))

(deftest ^{:stratum 2} test-a-fixed-file-named-like-an-option-is-passed-as-a-path
  (testing "given a fully staged rename to a name that starts with -- → markdownlint gets it after --, and the step passes"
    (let [tmp  (.toFile (java.nio.file.Files/createTempDirectory
                         "staged-md-dash" (into-array java.nio.file.attribute.FileAttribute [])))
          cfg  (io/file tmp "gitconfig")
          bin  (io/file tmp "bin")
          log  (io/file tmp "markdownlint.log")
          repo (io/file tmp "repo")]
      (try
        (spit cfg "")
        (.mkdirs bin)
        (stub-markdownlint! bin log)
        (.mkdirs repo)
        (git! repo cfg "init" "-q" "-b" "main" ".")
        (spit (io/file repo "draft.md") "# Draft\n\nfirst\n")
        (git! repo cfg "add" "-A")
        (git! repo cfg "commit" "-qm" "base")
        (git! repo cfg "mv" "--" "draft.md" "--draft.md")
        (let [{:keys [exit err]} (md-staged-at repo cfg bin)]
          (is (zero? exit) err))
        (is (= ["--fix -- --draft.md"] (str/split-lines (slurp log))))
        (finally (delete-tree! tmp))))))

(deftest ^{:stratum 2} test-a-renamed-clojure-file-is-restaged-by-its-literal-path
  (testing "given a fully staged rename of a Clojure file to a glob name, and another file it matches with unstaged changes → stratum's restage stages only the renamed file"
    (let [tmp  (.toFile (java.nio.file.Files/createTempDirectory
                         "staged-clj-glob" (into-array java.nio.file.attribute.FileAttribute [])))
          cfg  (io/file tmp "gitconfig")
          repo (io/file tmp "repo")]
      (try
        (spit cfg "")
        (.mkdirs repo)
        (git! repo cfg "init" "-q" "-b" "main" ".")
        (spit (io/file repo "draft.clj") "(ns draft)\n(def a 1)\n")
        (spit (io/file repo "draft-notes.clj") "(ns draft-notes)\n(def a 1)\n")
        (git! repo cfg "add" "-A")
        (git! repo cfg "commit" "-qm" "base")
        (git! repo cfg "mv" "--" "draft.clj" "draft*.clj")
        (spit (io/file repo "draft*.clj") "(ns draft)\n(def a 2)\n")
        (spit (io/file repo "draft-notes.clj") "(ns draft-notes)\n(def a 3)\n")
        (let [{:keys [exit err]} (restage-at repo cfg ["draft*.clj"])]
          (is (zero? exit) err))
        (is (= "(ns draft)\n(def a 2)\n" (:out (git! repo cfg "show" ":draft*.clj"))))
        (is (= "(ns draft-notes)\n(def a 1)\n" (:out (git! repo cfg "show" ":draft-notes.clj"))))
        (is (= #{"draft-notes.clj"} (listed-at repo cfg "(staged/unstaged)")))
        (finally (delete-tree! tmp))))))

(deftest ^{:stratum 2} test-a-failed-restage-fails-the-markdown-step
  (testing "given a fully staged Markdown file and an index another git holds locked → the step fails, and the staged content is unchanged"
    (let [tmp  (.toFile (java.nio.file.Files/createTempDirectory
                         "staged-md-lock" (into-array java.nio.file.attribute.FileAttribute [])))
          cfg  (io/file tmp "gitconfig")
          bin  (io/file tmp "bin")
          log  (io/file tmp "markdownlint.log")
          repo (io/file tmp "repo")]
      (try
        (spit cfg "")
        (.mkdirs bin)
        (stub-markdownlint! bin log)
        (.mkdirs repo)
        (git! repo cfg "init" "-q" "-b" "main" ".")
        (spit (io/file repo "whole.md") "# Whole\n\nfirst\n")
        (git! repo cfg "add" "-A")
        (git! repo cfg "commit" "-qm" "base")
        (spit (io/file repo "whole.md") "# Whole\n\nstaged\n")
        (git! repo cfg "add" "whole.md")
        (spit (io/file repo ".git" "index.lock") "")
        (let [{:keys [exit]} (md-staged-at repo cfg bin)]
          (is (not (zero? exit))))
        (.delete (io/file repo ".git" "index.lock"))
        (is (= "# Whole\n\nstaged\n" (:out (git! repo cfg "show" ":whole.md"))))
        (is (= ["--fix -- whole.md"] (str/split-lines (slurp log))))
        (finally (delete-tree! tmp))))))

(deftest ^{:stratum 2} test-a-staged-clojure-file-named-like-an-option-is-linted
  (testing "given a staged Clojure file named --bad.clj with an unresolved symbol → the hook's lint step fails on it"
    (let [tmp  (.toFile (java.nio.file.Files/createTempDirectory
                         "staged-kondo" (into-array java.nio.file.attribute.FileAttribute [])))
          cfg  (io/file tmp "gitconfig")
          repo (io/file tmp "repo")]
      (try
        (spit cfg "")
        (.mkdirs repo)
        (git! repo cfg "init" "-q" "-b" "main" ".")
        (spit (io/file repo "--bad.clj") "(undefined-thing)\n")
        (git! repo cfg "add" "--" "--bad.clj")
        (let [{:keys [exit out]} (task-at repo cfg "(require 'lint) (lint/clj-staged)")]
          (is (= 3 exit))
          (is (str/includes? out "./--bad.clj")))
        (finally (delete-tree! tmp))))))

(deftest ^{:stratum 2} test-the-lint-gate-lints-a-file-named-like-an-option
  (testing "given --bad.clj with an unresolved symbol beside a clean file → the :lint gate's clj-kondo step fails on it"
    (let [tmp (.toFile (java.nio.file.Files/createTempDirectory
                        "kondo-files" (into-array java.nio.file.attribute.FileAttribute [])))
          cfg (io/file tmp "gitconfig")]
      (try
        (spit cfg "")
        (spit (io/file tmp "ok.clj") "(ns ok)\n")
        (spit (io/file tmp "--bad.clj") "(undefined-thing)\n")
        (let [{:keys [exit out]} (task-at tmp cfg "(require 'lint) (System/exit (lint/kondo-files [\"ok.clj\" \"--bad.clj\"]))")]
          (is (= 3 exit))
          (is (str/includes? out "./--bad.clj")))
        (finally (delete-tree! tmp))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
