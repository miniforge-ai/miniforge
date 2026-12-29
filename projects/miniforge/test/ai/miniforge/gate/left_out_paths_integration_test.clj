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
(ns ai.miniforge.gate.left-out-paths-integration-test
  "The :lint and :format gates, as registered, over changed files that no
   declared command may be given, with the lint not required: a file with
   a second link, to a file under .git/, and a file git names in a case
   that is not its own on disk each deny, naming it, with nothing
   rewritten; a symbolic link passes with a warning naming it."
  (:require [ai.miniforge.gate.git-fixtures :refer [contents head-of link! temp-git-repo]]
            [ai.miniforge.gate.interface :as gate]
            [babashka.fs :as fs]
            [clojure.java.io :as io]
            [clojure.test :refer [deftest is testing]])
  (:import (java.nio.file Files)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} config
  "A repo-local config declaring a linter and a formatter of Clojure
   files that each replace every file they are given, the lint not
   required."
  (let [rewrite ["sh" "-c" "for f; do printf 'rewritten\\n' > \"$f\"; done" "sh"]]
    (pr-str {:lint/linters      [{:id :stand-in :extensions ["clj"] :command rewrite :scope :changed-files}]
             :format/formatters [{:id :stand-in :extensions ["clj"] :command rewrite}]})))

(def ^{:stratum 0} gates
  "Each gate, with the type of the entry it names each kind of path with."
  {:lint   {:hard-linked :lint-hard-linked :misnamed :lint-misnamed :left-out :lint-left-out}
   :format {:hard-linked :format-hard-linked :misnamed :format-misnamed :left-out :format-left-out}})

(defn ^{:stratum 0} outcome
  "[passed? {type files} of the errors, {type files} of the warnings] of
   gate G over the checkout DIR, measured from the commit BASE."
  [g dir base]
  (let [{:keys [passed? errors warnings]} (gate/check-gate g {:code/base-refs [base]}
                                                           {:execution/worktree-path  dir
                                                            :execution/task-base-refs [base]})
        files-by-type                     #(into {} (map (juxt :type :files)) %)]
    [passed? (files-by-type errors) (files-by-type warnings)]))

(defn ^{:stratum 0} case-folding?
  "Whether the file system holding DIR finds a file by a name in another
   case, as macOS's does by default."
  [dir]
  (let [probe (io/file dir "case-probe")]
    (spit probe "")
    (try (.exists (io/file dir "CASE-PROBE"))
         (finally (io/delete-file probe)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} repo
  "A repo whose base commit holds `config` and FILES: [dir base]."
  [files]
  (let [dir (temp-git-repo (assoc files ".miniforge/config.edn" config))]
    [dir (head-of dir)]))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-changed-file-with-a-second-link-denies
  (doseq [[g {:keys [hard-linked]}] gates]
    (let [[dir base] (repo {"src/a.clj" "(ns a)\n"})
          git-config (io/file dir ".git/config")
          before     (slurp git-config)]
      (try
        (Files/createLink (.toPath (io/file dir "src/b.clj")) (.toPath git-config))
        (Files/createLink (.toPath (io/file dir "notes.md")) (.toPath git-config))
        (testing (str "given a new src/b.clj and a new notes.md, each a second link to .git/config, the lint not "
                      "required → the " (name g) " gate denies, naming src/b.clj and not notes.md, which no "
                      "command is declared for, and .git/config is unchanged")
          (is (= [false {hard-linked ["src/b.clj"]} {}] (outcome g dir base)))
          (is (= before (slurp git-config))))
        (finally (fs/delete-tree dir))))))

(deftest ^{:stratum 2} test-a-changed-file-git-names-in-another-case-denies
  (doseq [[g {:keys [misnamed]}] gates]
    (let [[dir base] (repo {"src/Case.clj" "(ns case)\n"})]
      (try
        ;; Only a file system that ignores case finds src/case.clj by the
        ;; name git lists, src/Case.clj; elsewhere git lists two paths.
        (when (case-folding? dir)
          (io/delete-file (io/file dir "src/Case.clj"))
          (spit (io/file dir "src/case.clj") "(ns changed)\n")
          (testing (str "given src/Case.clj at the base, changed on disk as src/case.clj on a file system that "
                        "ignores case, the lint not required → the " (name g) " gate denies, naming src/Case.clj, "
                        "and the file is unchanged")
            (is (= [false {misnamed ["src/Case.clj"]} {}] (outcome g dir base)))
            (is (= "(ns changed)\n" (contents dir "src/case.clj")))))
        (finally (fs/delete-tree dir))))))

(deftest ^{:stratum 2} test-a-changed-symbolic-link-passes-with-a-warning
  (doseq [[g {:keys [left-out]}] gates]
    (let [[dir base] (repo {"src/a.clj" "(ns a)\n"})]
      (try
        (link! dir "src/alias.clj" "a.clj")
        (testing (str "given a new src/alias.clj linking to the unchanged src/a.clj, the lint not required → the "
                      (name g) " gate passes, with a warning naming the link, and src/a.clj is unchanged")
          (is (= [true {} {left-out ["src/alias.clj"]}] (outcome g dir base)))
          (is (= "(ns a)\n" (contents dir "src/a.clj"))))
        (finally (fs/delete-tree dir))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
