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
            [clojure.set :as set]
            [clojure.string :as str]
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

(def ^{:stratum 0} missing-resource-path
  "The classpath path, without an extension, of the namespace
   missing-namespace-error names."
  "ai/miniforge/tech_version_predicates/interface")

(def ^{:stratum 0} holding-src
  "The src directory of the brick that holds the missing namespace: the
   :extra-paths entry the remedy names."
  "components/tech-version-predicates/src")

(def ^{:stratum 0} holding-resources
  "The resources directory of that brick, which the remedy line leaves
   out, so the line reads the same whether the brick has one."
  "components/tech-version-predicates/resources")

(def ^{:stratum 0} cli-main-file
  "A source file of a base, to show bases are searched and to stand in
   for a file Babashka names in its output."
  "bases/cli/src/ai/miniforge/cli/main.clj")

(def ^{:stratum 0} location-prefix
  "How Babashka's report starts the line that says where an error is."
  "Location: ")

(def ^{:stratum 0} require-position
  "Where in cli-main-file Babashka places a require, as line:column."
  ":41:3")

(def ^{:stratum 0} failed-task
  "The task whose failed check the failure-lines tests report."
  'miniforge)

(def ^{:stratum 0} bb-edn-file
  "The bb.edn path the failure-lines tests pass, which the remedy line
   names."
  "bb.edn")

(def ^{:stratum 0} failed-header
  "The header failure-lines prints for failed-task's check exiting 1."
  "✗ miniforge — entry namespaces failed to load (exit 1)")

(def ^{:stratum 0} loaded-line
  "The line the full report prints for failed-task when it loads."
  "✓ miniforge")

(def ^{:stratum 0} other-task
  "A second task, whose check fails with the same cause as failed-task's."
  'cli)

(def ^{:stratum 0} killed-exit
  "The exit code of a check SIGKILL ended: 128 plus 9."
  137)

(def ^{:stratum 0} spanning-message-start
  "The first line of a message that spans two, as Babashka labels it."
  "Message:  dependency load failed")

(def ^{:stratum 0} spanning-message-rest
  "The second line of that message, which Babashka prints unlabelled."
  "Required version1/interface")

(def ^{:stratum 0} changed-message-rest
  "spanning-message-rest after a change to it."
  "Required version2/interface")

(def ^{:stratum 0} field-like-message-line
  "A line of a message that starts the way the report's Phase field does."
  "Phase: resolving version1")

(def ^{:stratum 0} rule-like-message-line
  "A line of a message that starts the way a section rule does."
  "-----")

(def ^{:stratum 0} stack-trace-rule
  "The rule that starts the stack section of Babashka's report."
  "----- Stack trace -----")

(def ^{:stratum 0} escaped-newline
  "How a cause line shows a line break inside a message."
  "\\n")

(def ^{:stratum 0} other-file
  "A second source file the same task loads, where the same message can
   come from."
  "bases/cli/src/ai/miniforge/cli/color.clj")

(def ^{:stratum 0} moved-position
  "Where cli-main-file's require is after an edit above it."
  ":44:3")

(def ^{:stratum 0} startup-error
  "Output of a check whose child failed before Babashka's report, with no
   line that names a cause."
  "Exception in thread \"main\" java.lang.NoClassDefFoundError: a/B")

(def ^{:stratum 0} other-startup-error
  "Another such failure, which differs from startup-error."
  "Exception in thread \"main\" java.lang.NoClassDefFoundError: c/D")

(def ^{:stratum 0} checkout-dir
  "A directory under a test root whose name holds a backslash, so its
   path has one on every platform, as a Windows checkout's path does."
  "checkout\\copy")

(def ^{:stratum 0} unreadable-file-message
  "The start of a Babashka message that names a file by its absolute
   path."
  "Message:  Could not read ")

(def ^{:stratum 0} unnamed-failure
  "Output of a check that names no missing namespace."
  "Syntax error")

(def ^{:stratum 0} remedy-prefix
  "The start of the remedy line for failed-task in bb-edn-file, before
   the entries it names."
  "Task miniforge in bb.edn needs these in its :extra-paths, each with its brick's resources directory if it has one: ")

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

(defn ^{:stratum 1} task-cause
  "CAUSE as the :findings report prints it for failed-task."
  [cause]
  (str failed-task ": " cause))

(def ^{:stratum 1} missing-namespace-cause
  "The line of missing-namespace-error that names the cause."
  (second (str/split-lines missing-namespace-error)))

(def ^{:stratum 1} spanning-message-error
  "Babashka's report for an error whose message spans two lines, up to the
   start of its next section."
  (str "Type:     clojure.lang.ExceptionInfo\n"
       spanning-message-start "\n"
       spanning-message-rest "\n"
       "Data:     {}\n"
       location-prefix cli-main-file require-position "\n"
       "\n"
       "----- Context -----\n"))

(def ^{:stratum 1} missing-namespace-report
  "Babashka's whole report for missing-namespace-error: the cause, then
   where the require is and the stack, whose positions an edit elsewhere
   moves."
  (str missing-namespace-error
       location-prefix cli-main-file require-position "\n"
       "\n"
       stack-trace-rule "\n"
       "ai.miniforge.cli.main - " cli-main-file require-position "\n"))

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
  (let [spec                  (second (sut/check-specs sample-bb-edn))
        [head & steps]        (read-string (sut/load-program spec))
        [deps paths requires] steps
        [catch-head]          (last steps)]
    (testing "runs every step inside one try, whose catch prints the failure"
      (is (= 'try head))
      (is (= 'catch catch-head)))
    (testing "adds the merged deps first"
      (is (= (list 'babashka.deps/add-deps (list 'quote {:deps (:deps spec)}))
             deps)))
    ;; Syntax-quoted as load-program writes it, so the class name
    ;; resolves the same way on the JVM and in Babashka.
    (testing "adds the full path list with the child's path separator"
      (is (= (list 'babashka.classpath/add-classpath
                   (list 'clojure.string/join
                         `(System/getProperty "path.separator")
                         (:paths spec)))
             paths)))
    (testing "requires every entry namespace"
      (is (= '(clojure.core/require (quote ai.miniforge.mcp-context-server.main))
             requires)))))

(deftest ^{:stratum 1} missing-resource-test
  (testing "the namespace path without its extension"
    (is (= missing-resource-path
           (remedy/missing-resource missing-namespace-error))))
  (testing "nil when the output names no missing namespace"
    (is (nil? (remedy/missing-resource "Syntax error compiling at (core.clj:1:1).")))
    (is (nil? (remedy/missing-resource nil)))))

(deftest ^{:stratum 1} extra-paths-for-test
  (let [holding-file (str holding-src "/" missing-resource-path ".clj")
        root         (brick-tree! [holding-file
                                   "components/plain/src/ai/miniforge/plain/core.cljc"
                                   cli-main-file]
                                  [holding-resources])]
    (testing "a component's src directory, not its resources directory"
      (is (= [holding-src]
             (remedy/extra-paths-for root missing-resource-path))))
    (testing "whatever the source file's extension"
      (is (= ["components/plain/src"] (remedy/extra-paths-for root "ai/miniforge/plain/core"))))
    (testing "bases are searched too"
      (is (= ["bases/cli/src"] (remedy/extra-paths-for root "ai/miniforge/cli/main"))))
    (testing "nothing for a namespace no brick holds"
      (is (= [] (remedy/extra-paths-for root "ai/miniforge/absent/interface"))))
    (delete-tree! root)))

(deftest ^{:stratum 1} exit-code-test
  (let [exit-of (fn [& exits] (sut/exit-code (mapv #(hash-map :exit %) exits)))]
    (testing "0 when every task loads"
      (is (zero? (exit-of 0 0))))
    (testing "1 when a task fails to load"
      (is (= 1 (exit-of 0 1))))
    (testing "a check a signal ended gives its code, so the caller sees the checks did not finish"
      (is (= killed-exit (exit-of 1 killed-exit 0))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} failure-lines-test
  (let [holding-file  (str holding-src "/" missing-resource-path ".clj")
        root          (brick-tree! [holding-file] [holding-resources checkout-dir])
        bare-root     (brick-tree! [holding-file] [])
        remedy-line   (str remedy-prefix (pr-str holding-src))
        location-line (task-cause (str location-prefix cli-main-file))
        findings-for  #(sut/failure-lines :findings root bb-edn-file
                                          {:task failed-task :exit 1 :out "" :err %1 :paths %2})
        findings-of   #(findings-for % nil)]
    (testing "names the :extra-paths entry that holds the missing namespace"
      (is (= [failed-header missing-namespace-error remedy-line]
             (sut/failure-lines :full root bb-edn-file
                                {:task failed-task :exit 1 :out "" :err missing-namespace-error}))))
    (testing "under :findings, only the output lines that name the cause and the file, each after the task's name"
      (is (= [failed-header (task-cause missing-namespace-cause) location-line remedy-line]
             (findings-of missing-namespace-report))))
    (testing "under :findings, no line of a task's failure matches one of another task's with the same cause"
      (let [lines-of #(sut/failure-lines :findings root bb-edn-file
                                         {:task % :exit 1 :out "" :err missing-namespace-report})]
        (is (= (count (lines-of failed-task)) (count (lines-of other-task))))
        (is (empty? (set/intersection (set (lines-of failed-task)) (set (lines-of other-task)))))))
    (testing "under :findings, the same message from another file is another cause, and a moved position is not"
      (is (not= (findings-of missing-namespace-report)
                (findings-of (str/replace missing-namespace-report cli-main-file other-file))))
      (is (= (findings-of missing-namespace-report)
             (findings-of (str/replace missing-namespace-report require-position moved-position)))))
    (testing "under :findings, output with no line that names a cause is shown whole, each line after the task's name"
      (is (= [failed-header (task-cause startup-error)] (findings-of startup-error)))
      (is (not= (findings-of startup-error) (findings-of other-startup-error))))
    (testing "under :findings, a message that spans lines is one cause line, which a change to any of them, or to where they break, changes"
      (is (= [failed-header
              (task-cause (str spanning-message-start escaped-newline spanning-message-rest))
              location-line]
             (findings-of spanning-message-error)))
      (is (not= (findings-of spanning-message-error)
                (findings-of (str/replace spanning-message-error spanning-message-rest changed-message-rest))))
      (is (not= (findings-of spanning-message-error)
                (findings-of (str/replace spanning-message-error
                                          (str spanning-message-start "\n" spanning-message-rest)
                                          (str spanning-message-start escaped-newline spanning-message-rest))))))
    (testing "under :findings, a message line that starts like a report field or rule stays in the message"
      (doseq [inner [field-like-message-line rule-like-message-line]]
        (let [with-inner #(str/replace spanning-message-error spanning-message-rest (str inner "\n" %))]
          (is (= [failed-header
                  (task-cause (str spanning-message-start escaped-newline inner escaped-newline spanning-message-rest))
                  location-line]
                 (findings-of (with-inner spanning-message-rest))))
          (is (not= (findings-of (with-inner spanning-message-rest))
                    (findings-of (with-inner changed-message-rest)))))))
    (testing "while the task lacks the src directory, the base's line, whether the task or the brick has a resources directory"
      (is (= (findings-of missing-namespace-report)
             (findings-for missing-namespace-report [holding-resources])))
      (is (= (findings-of missing-namespace-report)
             (sut/failure-lines :findings bare-root bb-edn-file
                                {:task failed-task :exit 1 :out "" :err missing-namespace-report}))))
    (testing "no remedy line once the task lists the src directory"
      (is (= (butlast (findings-of missing-namespace-report))
             (findings-for missing-namespace-report [holding-src]))))
    (testing "the header and output alone when no brick holds the namespace"
      (is (= [failed-header unnamed-failure]
             (sut/failure-lines :full root bb-edn-file {:task failed-task :exit 1 :out unnamed-failure :err ""}))))
    (testing "paths in the output are relative to the repository root"
      (let [location (str cli-main-file require-position)
            err      (str location-prefix (.getCanonicalPath (io/file root)) java.io.File/separator location)]
        (is (= (str location-prefix location)
               (second (sut/failure-lines :full root bb-edn-file
                                          {:task failed-task :exit 1 :out "" :err err}))))))
    (testing "under :findings, a message names a file from the checkout's root, whatever backslashes the root's path holds"
      (let [checkout (io/file root checkout-dir)
            err      (str unreadable-file-message (.getCanonicalPath checkout)
                          java.io.File/separator cli-main-file)]
        (is (= [failed-header (task-cause (str unreadable-file-message cli-main-file))]
               (sut/failure-lines :findings (str checkout) bb-edn-file
                                  {:task failed-task :exit 1 :out "" :err err})))))
    (delete-tree! bare-root)
    (delete-tree! root)))

(deftest ^{:stratum 2} task-lines-test
  (let [loaded {:task failed-task :exit 0 :out "" :err ""}
        failed {:task failed-task :exit 1 :out "" :err missing-namespace-report}]
    (testing "a task that loads is named in the full report"
      (is (= [loaded-line] (sut/task-lines :full "." bb-edn-file loaded))))
    (testing "the :findings report leaves out a task that loads"
      (is (= [] (sut/task-lines :findings "." bb-edn-file loaded))))
    (testing "a failed task prints its failure-lines"
      (is (= (sut/failure-lines :findings "." bb-edn-file failed)
             (sut/task-lines :findings "." bb-edn-file failed))))))
