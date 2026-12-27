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
  (:require [ai.miniforge.gate.git-fixtures :as git-fixture]
            [ai.miniforge.gate.lint.base :as base]
            [clojure.java.io :as io]
            [clojure.java.shell :as shell]
            [clojure.test :refer [deftest is testing]]))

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

;------------------------------------------------------------------------------ Layer 1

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
