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
(ns ai.miniforge.bb-task-classpath.core-test
  (:require [ai.miniforge.bb-task-classpath.core :as sut]
            [ai.miniforge.bb-task-classpath.remedy :as remedy]
            [clojure.java.io :as io]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

;; Mirrors the real bb.edn shape: top-level :requires/:init keyword
;; entries alongside symbol-keyed tasks, root :paths/:deps, and a task
;; carrying :extra-paths + :extra-deps + :requires.
(def ^{:stratum 0} sample-bb-edn
  '{:paths ["tasks"]
    :deps  {ai.miniforge/bb-utils {:local/root "projects/bb-utils"}}
    :tasks
    {:requires ([babashka.fs :as fs])
     :init     (do)
     lint:clj  {:requires ([lint])
                :task (lint/clj-staged)}
     mcp-context-server
     {:extra-paths ["bases/mcp-context-server/src"
                    "components/codex/src"]
      :extra-deps  {cheshire/cheshire {:mvn/version "5.13.0"}}
      :requires    ([ai.miniforge.mcp-context-server.main :as mcp])
      :task        (apply mcp/-main *command-line-args*)}
     extract:artifact
     {:extra-paths ["components/evidence-bundle/src"]
      :requires    ([ai.miniforge.evidence-bundle.extraction-bulk :as eb]
                    [babashka.fs :as fs])
      :task        (eb/extract-artifact-from-file nil)}}})

;; What Babashka prints when a require names a namespace no directory on
;; the classpath holds.
(def ^{:stratum 0} missing-namespace-error
  (str "Type:     java.io.FileNotFoundException\n"
       "Message:  Could not locate ai/miniforge/tech_version_predicates/interface.bb, "
       "ai/miniforge/tech_version_predicates/interface.clj or "
       "ai/miniforge/tech_version_predicates/interface.cljc on classpath.\n"))

(defn ^{:stratum 0} brick-tree!
  "A new temporary repository root holding FILES and DIRS, both given
   relative to it."
  [files dirs]
  (let [root (.toFile (java.nio.file.Files/createTempDirectory
                       "bb-task-classpath"
                       (make-array java.nio.file.attribute.FileAttribute 0)))]
    (doseq [file files]
      (io/make-parents (io/file root file))
      (spit (io/file root file) "(ns placeholder)"))
    (doseq [dir dirs]
      (.mkdirs (io/file root dir)))
    (str root)))

(defn ^{:stratum 0} delete-tree!
  "Delete ROOT and everything under it."
  [root]
  (run! io/delete-file (reverse (file-seq (io/file root)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} check-specs-test
  (let [specs (sut/check-specs sample-bb-edn)]
    (testing "only tasks with both :extra-paths and :requires are checked"
      (is (= '[extract:artifact mcp-context-server] (mapv :task specs))))
    (testing "root paths precede the task's extra paths"
      (is (= ["tasks" "bases/mcp-context-server/src" "components/codex/src"]
             (:paths (second specs)))))
    (testing "root deps merge with the task's extra deps"
      (is (= '{ai.miniforge/bb-utils {:local/root "projects/bb-utils"}
               cheshire/cheshire {:mvn/version "5.13.0"}}
             (:deps (second specs)))))
    (testing "entry namespaces come from each libspec head"
      (is (= '[ai.miniforge.evidence-bundle.extraction-bulk babashka.fs]
             (:namespaces (first specs)))))))

(deftest ^{:stratum 1} load-program-test
  (let [spec  (second (sut/check-specs sample-bb-edn))
        forms (read-string (str "[" (sut/load-program spec) "]"))]
    (testing "adds the merged deps first"
      (is (= (list 'babashka.deps/add-deps (list 'quote {:deps (:deps spec)}))
             (first forms))))
    (testing "adds the full path list with the child's path separator"
      (is (= (list 'babashka.classpath/add-classpath
                   (list 'clojure.string/join
                         '(System/getProperty "path.separator")
                         (:paths spec)))
             (second forms))))
    (testing "requires every entry namespace"
      (is (= '(require (quote ai.miniforge.mcp-context-server.main))
             (nth forms 2))))))

(deftest ^{:stratum 1} missing-resource-test
  (testing "the namespace path without its extension"
    (is (= "ai/miniforge/tech_version_predicates/interface"
           (remedy/missing-resource missing-namespace-error))))
  (testing "nil when the output names no missing namespace"
    (is (nil? (remedy/missing-resource "Syntax error compiling at (core.clj:1:1).")))
    (is (nil? (remedy/missing-resource nil)))))

(deftest ^{:stratum 1} extra-paths-for-test
  (let [root (brick-tree! ["components/tech-version-predicates/src/ai/miniforge/tech_version_predicates/interface.clj"
                           "components/plain/src/ai/miniforge/plain/core.cljc"
                           "bases/cli/src/ai/miniforge/cli/main.clj"]
                          ["components/tech-version-predicates/resources"])]
    (testing "a component's src directory, then its resources directory"
      (is (= ["components/tech-version-predicates/src" "components/tech-version-predicates/resources"]
             (remedy/extra-paths-for root "ai/miniforge/tech_version_predicates/interface"))))
    (testing "src alone for a brick without resources, whatever the extension"
      (is (= ["components/plain/src"] (remedy/extra-paths-for root "ai/miniforge/plain/core"))))
    (testing "bases are searched too"
      (is (= ["bases/cli/src"] (remedy/extra-paths-for root "ai/miniforge/cli/main"))))
    (testing "nothing for a namespace no brick holds"
      (is (= [] (remedy/extra-paths-for root "ai/miniforge/absent/interface"))))
    (delete-tree! root)))

(deftest ^{:stratum 1} failure-lines-test
  (let [root (brick-tree! ["components/tech-version-predicates/src/ai/miniforge/tech_version_predicates/interface.clj"]
                          ["components/tech-version-predicates/resources"])]
    (testing "names the :extra-paths entries that hold the missing namespace"
      (is (= ["✗ miniforge — entry namespaces failed to load (exit 1)"
              missing-namespace-error
              (str "Add to the :extra-paths of task miniforge in bb.edn: "
                   "\"components/tech-version-predicates/src\" "
                   "\"components/tech-version-predicates/resources\"")]
             (sut/failure-lines root "bb.edn" {:task 'miniforge :exit 1 :out "" :err missing-namespace-error}))))
    (testing "leaves out an entry the task already lists"
      (is (= (str "Add to the :extra-paths of task miniforge in bb.edn: "
                  "\"components/tech-version-predicates/src\"")
             (last (sut/failure-lines root "bb.edn"
                                      {:task 'miniforge :exit 1 :out "" :err missing-namespace-error
                                       :paths ["tasks" "components/tech-version-predicates/resources"]})))))
    (testing "the header and output alone when no brick holds the namespace"
      (is (= ["✗ miniforge — entry namespaces failed to load (exit 1)" "Syntax error"]
             (sut/failure-lines root "bb.edn" {:task 'miniforge :exit 1 :out "Syntax error" :err ""}))))
    (testing "paths in the output are relative to the repository root"
      (let [err (str "Location: " (.getCanonicalPath (io/file root)) java.io.File/separator
                     "bases/cli/src/ai/miniforge/cli/main.clj:41:3")]
        (is (= "Location: bases/cli/src/ai/miniforge/cli/main.clj:41:3"
               (second (sut/failure-lines root "bb.edn"
                                          {:task 'miniforge :exit 1 :out "" :err err}))))))
    (delete-tree! root)))
