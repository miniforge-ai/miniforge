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
(ns ai.miniforge.gate.lint.base-test
  "Reading a linter's findings, and exporting the base tree they are
   compared with. The export tests are integration tests: they write
   temp git repos and read the exported files back."
  (:require [ai.miniforge.gate.git-change :as git-change]
            [ai.miniforge.gate.git-fixtures :as git-fixture]
            [ai.miniforge.gate.lint.base :as base]
            [ai.miniforge.gate.lint.command :as command]
            [ai.miniforge.gate.lint.finding :as finding]
            [clojure.java.io :as io]
            [clojure.java.shell :as shell]
            [clojure.test :refer [deftest is testing]])
  (:import (java.nio.file Files)
           (java.nio.file.attribute FileAttribute)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} sl003
  "stratum-lint's finding for a file over the layer budget, after its
   path and position."
  "SL003 file uses 4 distinct layers (max 3)")

(def ^{:stratum 0} key-of
  "Line keys for a run over the one file src/a.clj and its `./` form."
  (partial base/line-key #{"src/a.clj" "./src/a.clj"}))

(def ^{:stratum 0} unreadable-commit
  "A full-length commit id no fixture repo holds."
  (apply str (repeat 40 "0")))

(defn ^{:stratum 0} status-of
  "DIR's `git status --porcelain`."
  [dir]
  (:out (shell/sh "git" "-C" dir "status" "--porcelain")))

(deftest ^{:stratum 0} with-base-tree-exports-only-when-read-test
  (let [dir  (git-fixture/temp-git-repo {"src/a.clj" "(ns a)\n"})
        ctx  {:execution/worktree-path dir}
        seen (base/with-base-tree ctx (git-fixture/head-of dir) (fn [export] (:dir @export)))]
    (testing "given F reads the export → it was made, and is gone once F returns"
      (is (string? seen))
      (is (not (.exists (io/file seen)))))
    (testing "given F never reads it → nothing is exported"
      (is (false? (base/with-base-tree ctx (git-fixture/head-of dir) realized?))))))

(deftest ^{:stratum 0} a-governed-run-exports-through-the-executor-test
  (let [dir    (git-fixture/temp-git-repo {"src/a.clj" "(ns a)\n"})
        ctx    (git-fixture/capsule-ctx dir)
        export (base/export! ctx (git-fixture/head-of dir))]
    (testing "given an executor → the export is written and removed where it runs"
      (is (= "(ns a)\n" (slurp (io/file (:tree export) "src/a.clj"))))
      (base/remove! ctx export)
      (is (not (.exists (io/file (:dir export))))))))

(def ^{:stratum 0} check-files
  "The files a stand-in linter is given."
  ["src/a.clj"])

(def ^{:stratum 0} check-tool
  "A file-scoped linter whose runs the tests supply."
  {:id :stand-in :command ["stand-in"]})

(def ^{:stratum 0} failed-run
  "A run that ended on its own, exited non-zero and names none of
   `check-files`."
  {:outcome :exited :exit 1 :out "missing 12" :err ""})

(def ^{:stratum 0} head-dir
  "The checkout the head run happens in."
  "/work/task-79ac7742")

(def ^{:stratum 0} base-tree
  "The exported base tree the base run happens in."
  "/tmp/base.Xk2/tree")

(def ^{:stratum 0} regular-file
  "The mode `git ls-tree` prints first for a regular file."
  "100644")

(def ^{:stratum 0} symlink
  "The mode `git ls-tree` prints first for a symlink."
  "120000")

(defn ^{:stratum 0} real-path
  "DIR as a program run in it is told where it is: with relative parts
   and symbolic links resolved."
  [dir]
  (.getCanonicalPath (io/file dir)))

(defn ^{:stratum 0} link-to
  "A new symbolic link to DIR beside it, as a string."
  [dir]
  (str (Files/createSymbolicLink (.toPath (io/file (str dir "-link")))
                                 (.toPath (io/file dir))
                                 (make-array FileAttribute 0))))

(defn ^{:stratum 0} task-failure
  "Lines babashka prints when a task cannot start its program, as dogfood
   run da5b640c recorded them: the task file under DIR, the directory of
   the run, and a namespace named for TASK-ID, that run's own UUID."
  [dir task-id]
  (str "Message:  Cannot run program \"clj-kondo\": Exec failed, error: 2 (No such file or directory)\n"
       "Location: " dir "/tasks/lint.clj:92:9\n"
       "user-" task-id " - NO_SOURCE_PATH:38:14"))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} compare-runs
  "`base/outcome` for HEAD, the failed run of `check-tool` over
   `check-files` in `head-dir`, when the base run is ORIGINAL: its
   entries, whether it exported the base tree, and the paths each base
   run was given. LISTING is what git prints for each file at the base,
   or a function of the file to that, TREE what the export returns,
   CHECKOUT the worktree path the context names, when it is not
   `head-dir`, and FILES the linter's files, when not `check-files`."
  [head original & {:keys [listing tree checkout files]
                    :or   {listing regular-file tree {:tree base-tree} checkout head-dir files check-files}}]
  (let [export  (delay tree)
        calls   (atom [])
        ctx     {:execution/worktree-path checkout}
        listed  (if (fn? listing) listing (constantly listing))]
    (with-redefs [git-change/run     (fn [_ argv & _] (listed (last argv)))
                  command/run-linter (fn [_ _ paths] (swap! calls conj paths) original)]
      {:entries   (base/outcome ctx "HEAD" export check-tool files head)
       :exported? (realized? export)
       :calls     @calls})))

(defn ^{:stratum 1} plain-error
  "The error RUN gets when nothing shows the base shares its failure."
  [run]
  (finding/run-error finding/lint-kind check-tool check-files run))

(deftest ^{:stratum 1} line-key-reads-path-and-message-test
  (testing "given path:line:column: message → [path message], position left out"
    (is (= ["src/a.clj" sl003] (key-of (str "src/a.clj:40:1: " sl003))))
    (is (= ["src/a.clj" sl003] (key-of (str "src/a.clj:7: " sl003)))))
  (testing "given the ./ form a linter prints for an option-like name → its own key"
    (is (= ["./src/a.clj" sl003] (key-of (str "./src/a.clj:40:1: " sl003)))))
  (testing "given a finding on a file the linter was not given → the line, numbers as N"
    (is (= "src/b.clj:N:N: SLN file uses N distinct layers (max N)"
           (key-of (str "src/b.clj:40:1: " sl003)))))
  (testing "given a summary or explanation line → the line, numbers as N"
    (is (= "linting took Nms, errors: N, warnings: N" (key-of "linting took 12ms, errors: 2, warnings: 0")))
    (is (= "Error: Stratified-design findings remain after autofix."
           (key-of "Error: Stratified-design findings remain after autofix.")))))

(deftest ^{:stratum 1} split-by-base-excuses-each-base-finding-once-test
  (let [lines  ["Error: findings remain"
                (str "src/a.clj:40:1: " sl003)
                (str "src/a.clj:52:1: " sl003)]
        counts {["src/a.clj" sl003] 1}]
    (testing "given the base reports a finding once and the change twice → one excused, one kept"
      (is (= {:kept    ["Error: findings remain" (str "src/a.clj:52:1: " sl003)]
              :excused [(str "src/a.clj:40:1: " sl003)]}
             (base/split-by-base key-of counts lines))))
    (testing "given no base findings → every line kept"
      (is (= lines (:kept (base/split-by-base key-of nil lines)))))))

(deftest ^{:stratum 1} export-holds-the-base-tree-test
  (let [dir    (git-fixture/temp-git-repo {"src/a.clj" "(ns a)\n"})
        commit (git-fixture/head-of dir)
        _      (spit (io/file dir "src/a.clj") "(ns a)\n(def changed 1)\n")
        status (status-of dir)
        ctx    {:execution/worktree-path dir}
        export (base/export! ctx commit)]
    (try
      (testing "given a worktree that changes a file → the export holds the base's copy"
        (is (= "(ns a)\n" (slurp (io/file (:tree export) "src/a.clj")))))
      (testing "the checkout's index and files are left as they were"
        (is (= status (status-of dir))))
      (finally (base/remove! ctx export)))
    (testing "remove! deletes the whole export"
      (is (not (.exists (io/file (:dir export))))))
    (testing "given a commit git cannot read → nil"
      (is (nil? (base/export! ctx unreadable-commit))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} shared-failure-counts-lines-test
  (let [head     (assoc failed-run :err "offline\nmissing 12")
        original (assoc failed-run :out "extra\nmissing 12\nmissing 12\noffline")
        result   (compare-runs head original)
        [error]  (:entries result)]
    (testing "given a base run that fails with each head line as often → one unfinished error, after one base run"
      (is (= [check-files] (:calls result)))
      (is (= 1 (count (:entries result))))
      (is (seq (:check/unfinished error))))
    (testing "given that error → its message is the reason, then the head run's output"
      (is (= (str (:check/unfinished error) "\nmissing 12\noffline\nmissing 12") (:message error))))
    (testing "given a base run with one of two equal head lines → the plain error"
      (is (= [(plain-error head)]
             (:entries (compare-runs head (assoc failed-run :err "offline"))))))
    (testing "given base lines that differ only in a digit → the plain error"
      (is (= [(plain-error head)]
             (:entries (compare-runs head (assoc failed-run :out "missing 13\nmissing 13\noffline"))))))))

(deftest ^{:stratum 2} shared-failure-reads-past-the-run-directory-and-uuids-test
  (let [head     (assoc failed-run :out (task-failure head-dir "6d458d64-97ee-4b84-aae5-7a31a715d1df"))
        original #(assoc failed-run :out (task-failure % "0b6f8a1e-3c2d-4e5f-9a7b-1c2d3e4f5a6b"))]
    (testing "given failures that differ only in each run's directory and UUID → unfinished"
      (is (seq (:check/unfinished (first (:entries (compare-runs head (original base-tree))))))))
    (testing "given a checkout named with a `/` at its end → unfinished"
      (is (seq (:check/unfinished (first (:entries (compare-runs head (original base-tree) :checkout (str head-dir "/"))))))))
    (testing "given a checkout at the root, whose run prints paths from there → unfinished"
      (let [at-root (assoc failed-run :out (task-failure "" "6d458d64-97ee-4b84-aae5-7a31a715d1df"))]
        (is (seq (:check/unfinished (first (:entries (compare-runs at-root (original base-tree) :checkout "/"))))))))
    (doseq [[given ending] [["the end of a line" ""] ["a period" "."] ["a quote" "\""]]]
      (testing (str "given each run's directory before " given " → unfinished")
        (let [named #(assoc failed-run :out (str "cannot start in " % ending))]
          (is (seq (:check/unfinished (first (:entries (compare-runs (named head-dir) (named base-tree))))))))))
    (testing "given both runs naming a directory beside the checkout, whose name starts with the checkout's → unfinished"
      (let [beside (assoc failed-run :out (str "cannot run " head-dir "-tools/bin/clj-kondo"))]
        (is (seq (:check/unfinished (first (:entries (compare-runs beside beside))))))))
    (testing "given a base failure in a task file elsewhere in its tree → the plain error"
      (is (= [(plain-error head)]
             (:entries (compare-runs head (original (str base-tree "/vendor")))))))))

(deftest ^{:stratum 2} shared-failure-reads-the-run-directory-by-its-real-path-test
  (let [real     (git-fixture/temp-git-repo {"src/a.clj" "(ns a)\n"})
        head     #(assoc failed-run :out (task-failure (real-path %) "6d458d64-97ee-4b84-aae5-7a31a715d1df"))
        original (assoc failed-run :out (task-failure base-tree "0b6f8a1e-3c2d-4e5f-9a7b-1c2d3e4f5a6b"))]
    (doseq [[given checkout] [["a relative path" "."] ["a symbolic link" (link-to real)]]]
      (testing (str "given a checkout named by " given " and a head run that prints its real path → unfinished")
        (is (seq (:check/unfinished (first (:entries (compare-runs (head checkout) original :checkout checkout))))))))
    (testing "given a relative checkout and lines that differ in a period → the plain error"
      (let [dotted (assoc failed-run :out "cannot load v1.2")]
        (is (= [(plain-error dotted)]
               (:entries (compare-runs dotted (assoc failed-run :out "cannot load v12") :checkout "."))))))))

(deftest ^{:stratum 2} named-file-keeps-plain-error-test
  (doseq [stream [:out :err]
          prefix ["" "./"]]
    (let [named (update failed-run stream str "\nfailed [" prefix (first check-files) "]")]
      (testing (str "given a head run naming " prefix "path on " (name stream) " → the plain error, no base run or export")
        (is (= {:entries [(plain-error named)] :exported? false :calls []}
               (compare-runs named named))))
      (testing (str "given a base run naming " prefix "path on " (name stream) " → the plain error")
        (is (= [(plain-error failed-run)] (:entries (compare-runs failed-run named))))))))

(deftest ^{:stratum 2} inconclusive-base-keeps-plain-error-test
  (let [plain  [(plain-error failed-run)]
        unread [(assoc (plain-error failed-run) :check/from-failed-read true)]
        blank  (assoc failed-run :out " \n" :err "\t")]
    (testing "given a head run that printed only blank lines → the plain error, no base run or export"
      (is (= {:entries [(plain-error blank)] :exported? false :calls []}
             (compare-runs blank blank))))
    (doseq [[given listing] [["no entry for the file" ""] ["a symlink" symlink]]]
      (testing (str "given a base with " given " → the plain error, no base run or export")
        (is (= {:entries plain :exported? false :calls []}
               (compare-runs failed-run failed-run :listing listing)))))
    (testing "given a base listing git could not read → the plain error, marked as from a failed read"
      (is (= {:entries unread :exported? false :calls []}
             (compare-runs failed-run failed-run :listing nil))))
    (testing "given a base tree that could not be exported → the same mark, no base run"
      (is (= {:entries unread :exported? true :calls []}
             (compare-runs failed-run failed-run :tree nil))))
    (testing "given two files, one whose base listing git could not read, and the same failure at the base → the same mark"
      (let [files   (conj check-files "src/b.clj")
            listing #(when (= "src/b.clj" %) regular-file)]
        (is (= {:entries   [(assoc (finding/run-error finding/lint-kind check-tool files failed-run)
                                   :check/from-failed-read true)]
                :exported? true
                :calls     [["src/b.clj"]]}
               (compare-runs failed-run failed-run :files files :listing listing)))))
    (doseq [[given original] [["timed out" (assoc failed-run :outcome :timed-out)]
                              ["a signal ended" (assoc failed-run :exit finding/first-signal-exit)]
                              ["passed" (assoc failed-run :exit 0)]]]
      (testing (str "given a base run that " given " → the plain error")
        (is (= plain (:entries (compare-runs failed-run original))))))))
