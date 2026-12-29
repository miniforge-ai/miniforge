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
(ns ai.miniforge.gate.syntax-test
  "The :syntax gate reads every Clojure-family source a change leaves: the
   artifact's own content and each changed file in its checkout, here a
   temporary git repository."
  (:require [ai.miniforge.gate.git-fixtures :refer [capsule-ctx fifo-link! head-of temp-git-repo
                                                    without-blocking]]
            [ai.miniforge.gate.interface :as gate]
            [babashka.fs :as fs]
            [clojure.java.shell :as shell]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} check
  "Run the :syntax gate on ARTIFACT with CTX."
  [artifact ctx]
  (gate/check-gate :syntax artifact ctx))

(defn ^{:stratum 0} worktree-ctx
  "A local run's context: its checkout is the host directory DIR."
  [dir]
  {:execution/worktree-path dir})

(def ^{:stratum 0} paths-only
  "The implement phase's artifact: paths, no content."
  {:code/files [{:path "src/demo/core.clj" :action :modify}]})

(def ^{:stratum 0} core-ns
  "The file `paths-only` names, as committed at the base."
  {"src/demo/core.clj" "(ns demo.core)\n"})

(defn ^{:stratum 0} error-types
  [result]
  (mapv :type (:errors result)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} artifact-content-is-read-test
  (is (:passed? (check {:content "(defn f [] 42)"} {})))
  (testing "a reader error names its position"
    (let [error (-> (check {:content "(def s\n  \"a \\ b\")\n"} {}) :errors first)]
      (is (= :syntax-error (:type error)))
      (is (= {:file nil :line 2 :column 8} (:location error)))
      (is (str/starts-with? (:message error) "artifact content:2:8 "))))
  (testing "source a plain clojure.core/read refuses, but the compiler reads"
    (is (:passed? (check {:content "(ns a (:require [b :as b]))\n(def x ::b/k)\n(def y #?(:clj 1 :cljs 2))\n"} {})))))

(deftest ^{:stratum 1} code-files-content-is-read-test
  (let [artifact {:code/files [{:path "src/a.clj" :content "(ns a)\n(defn f [x]\n"}
                               {:path "README.md" :content "(unbalanced"}]}
        result   (check artifact {})]
    (is (= [:syntax-error] (error-types result)) "the Markdown file is not read as Clojure")
    (is (= "src/a.clj" (-> result :errors first :location :file)))))

(deftest ^{:stratum 1} a-changed-file-that-does-not-read-fails-test
  (testing "the implement phase's paths-only artifact: the file on disk is read"
    (let [dir (temp-git-repo core-ns)]
      (spit (str dir "/src/demo/core.clj") "(ns demo.core)\n\n(defn f [x]\n  (inc x)\n")
      (let [result (check paths-only (worktree-ctx dir))]
        (is (= [:syntax-error] (error-types result)))
        (is (= "src/demo/core.clj" (-> result :errors first :location :file))))))
  (testing "a committed change is measured from the task base, not HEAD"
    (let [dir  (temp-git-repo core-ns)
          base (head-of dir)]
      (spit (str dir "/src/demo/core.clj") "(ns demo.core)\n(def c \\foo)\n")
      (shell/sh "git" "-C" dir "commit" "-qam" "implement")
      (is (= [:syntax-error] (error-types (check (assoc paths-only :code/base-refs [base])
                                                 (worktree-ctx dir)))))))
  (testing "an untracked file, on the host and in a capsule"
    (let [dir (temp-git-repo core-ns)]
      (spit (str dir "/src/demo/new.cljc") "(ns demo.new)\n(def m {:a 1 :a 2})\n")
      (is (= [:syntax-error] (error-types (check paths-only (worktree-ctx dir)))))
      (is (= [:syntax-error] (error-types (check paths-only (capsule-ctx dir))))))))

(deftest ^{:stratum 1} only-changed-clojure-files-are-read-test
  (let [dir (temp-git-repo {"src/demo/broken.clj" "(ns demo.broken\n"
                            "src/demo/gone.clj"   "(ns demo.gone)\n"})]
    (spit (str dir "/README.md") "(an unbalanced aside\n")
    (fs/create-sym-link (fs/path dir "docs.md") (fs/path dir "missing.md"))
    (fs/delete (str dir "/src/demo/gone.clj"))
    (is (:passed? (check paths-only (worktree-ctx dir)))
        "an unchanged broken file, a deleted file and Markdown files, readable or not, are not read")))

(deftest ^{:stratum 1} what-cannot-be-read-fails-the-gate-test
  (testing "given a changed file that links to a directory → its unreadable error, at its path"
    (let [dir (temp-git-repo core-ns)]
      (fs/create-sym-link (fs/path dir "src/demo/link.clj") (fs/path dir "src/demo"))
      (let [result (check paths-only (worktree-ctx dir))]
        (is (= [:file-unreadable] (error-types result)))
        (is (= "src/demo/link.clj" (-> result :errors first :location :file))))))
  (testing "a changed file that links to a FIFO, which a reader would wait on"
    (let [dir  (temp-git-repo core-ns)
          fifo (fifo-link! dir "src/demo/pipe.clj")]
      (is (= [:file-unreadable]
             (error-types (without-blocking fifo #(check paths-only (worktree-ctx dir))))))))
  (testing "a worktree git cannot read"
    (let [dir (str (fs/create-temp-dir {:prefix "mf-syntax-not-git-"}))]
      (is (= [:syntax-git-unfinished] (error-types (check paths-only (worktree-ctx dir)))))))
  (testing "a named file the artifact carries no content for"
    (is (= [:file-unreadable] (error-types (check {:artifact/path "src/a.clj"} {}))))
    (is (:passed? (check {:artifact/path "README.md"} {})) "Markdown is not read as Clojure"))
  (testing "neither content nor a worktree"
    (is (= [:nothing-to-check] (error-types (check paths-only {}))))
    (is (= [:nothing-to-check] (error-types (check {} {}))))))
