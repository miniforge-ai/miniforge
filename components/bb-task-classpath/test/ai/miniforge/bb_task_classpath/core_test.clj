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
            [ai.miniforge.bb-task-classpath.failure :as failure]
            [ai.miniforge.bb-task-classpath.remedy :as remedy]
            [clojure.java.io :as io]
            [clojure.set :as set]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]])
  (:import (java.nio.file Files)
           (java.nio.file.attribute FileAttribute)))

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

(def ^{:stratum 0} missing-namespace-message
  "Babashka's message for a require of a namespace no classpath entry holds."
  (str "Could not locate ai/miniforge/tech_version_predicates/interface.bb, "
       "ai/miniforge/tech_version_predicates/interface.clj or "
       "ai/miniforge/tech_version_predicates/interface.cljc on classpath."))

(def ^{:stratum 0} missing-resource-path
  "The classpath path, without extension, of missing-namespace-message's namespace."
  "ai/miniforge/tech_version_predicates/interface")

(def ^{:stratum 0} holding-src
  "The src directory of the missing namespace's brick: the entry the remedy names."
  "components/tech-version-predicates/src")

(def ^{:stratum 0} holding-resources
  "The resources directory of that brick, which the remedy line leaves
   out, so the line reads the same whether the brick has one."
  "components/tech-version-predicates/resources")

(def ^{:stratum 0} cli-main-file
  "A base's source file: bases are searched, and it stands in for a file a failure names."
  "bases/cli/src/ai/miniforge/cli/main.clj")

(def ^{:stratum 0} failed-task
  "The task whose failed check the failure-lines tests report."
  'miniforge)

(def ^{:stratum 0} bb-edn-file
  "The bb.edn path the failure-lines tests pass and the remedy line names."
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

(def ^{:stratum 0} crashed-exit
  "The exit code Java gives on Windows for a process that crashed with an
   access violation, status 0xC0000005."
  -1073741819)

(def ^{:stratum 0} startup-error
  "Output of a child that failed before its program ran: no failure line."
  "Exception in thread \"main\" java.lang.NoClassDefFoundError: a/B")

(def ^{:stratum 0} other-startup-error
  "Another such failure, which differs from startup-error."
  "Exception in thread \"main\" java.lang.NoClassDefFoundError: c/D")

(def ^{:stratum 0} unnamed-failure
  "Output of a check that names no missing namespace."
  "Syntax error")

(def ^{:stratum 0} remedy-prefix
  "The remedy line for failed-task in bb-edn-file, up to the entries it names."
  "Task miniforge in bb.edn needs these in its :extra-paths, each with its brick's resources directory if it has one: ")

(def ^{:stratum 0} hint-line
  "The line the :findings report prints for failed-task in bb-edn-file
   when its check cannot locate a namespace, whether a brick holds it."
  "Task miniforge in bb.edn needs in its :extra-paths the src directory of each brick holding a namespace it could not locate, with the brick's resources directory if it has one; `bb check:bb-classpaths` lists them")

(def ^{:stratum 0} absent-namespace
  "A namespace no directory of a check-repo! holds, and how Babashka's
   message for a require of it starts."
  {:ns 'ai.miniforge.absent.interface :message-start "Could not locate ai/miniforge/absent/interface.bb"})

(def ^{:stratum 0} check-src
  "The one :extra-paths entry of a check-repo!'s task."
  "src")

(def ^{:stratum 0} broken-file
  "A source file a fresh bb child cannot read: its namespace, its path
   under check-src, and its content, which is missing a closing paren."
  {:ns 'a.broken :path "a/broken.clj" :source "(ns a.broken)\n(defn f [] (let [x 1] x)\n"})

(def ^{:stratum 0} object-file
  "A source whose load throws with a java.io.File, not a string, as its data's
   file: its namespace, path under check-src, message, file name and content."
  (let [message   "thrown on load"
        file-name "named-by-data.clj"
        source    (str "(ns a.thrown)\n(throw (ex-info " (pr-str message)
                       " {:file (java.io.File. " (pr-str file-name) ")}))\n")]
    {:ns        'a.thrown
     :path      "a/thrown.clj"
     :message   message
     :file-name file-name
     :source    source}))

(def ^{:stratum 0} divided-file
  "A source whose load sets the printer's *print-dup* and *print-readably*
   roots, prints to stderr with no line end, then throws with no data or
   file: its namespace, path under check-src, message and content."
  {:ns 'a.divided :path "a/divided.clj" :message "Divide by zero"
   :source (str "(ns a.divided)\n(alter-var-root #'*print-dup* (constantly true))\n"
                "(alter-var-root #'*print-readably* (constantly false))\n"
                "(binding [*out* *err*] (print \"no line end\") (flush))\n(/ 1 0)\n")})

(defn ^{:stratum 0} failure-output
  "What a check's child prints to stderr for a failure whose exception
   chain is CHAIN, each link a message and the file its data names."
  [chain]
  (binding [*print-namespace-maps* false]
    (pr-str {failure/failure-key chain})))

(defn ^{:stratum 0} brick-tree!
  "A new temporary repository root holding FILES and DIRS, relative to it."
  [files dirs]
  (let [root (.toFile (Files/createTempDirectory "bb-task-classpath" (make-array FileAttribute 0)))]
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

(def ^{:stratum 1} missing-namespace-error
  "What a check's child prints for a require of a namespace no classpath
   entry holds: the message alone, as its data names no file."
  (failure-output [{:message missing-namespace-message :file nil}]))

(defn ^{:stratum 1} check-repo!
  "A new temporary repository root whose bb.edn has one task, failed-task,
   loading NAMESPACE from src, which holds FILES (path to content)."
  [namespace files]
  (let [root (brick-tree! [] [check-src])]
    (spit (io/file root bb-edn-file)
          (pr-str {:tasks {failed-task {:extra-paths [check-src]
                                        :requires    [[namespace]]
                                        :task        nil}}}))
    (doseq [[file content] files]
      (io/make-parents (io/file root check-src file))
      (spit (io/file root check-src file) content))
    root))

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
        [catch-head class]    (last steps)]
    (testing "runs every step inside one try, whose catch, marked :sci/error, prints the failure"
      (is (= 'try head))
      (is (= 'catch catch-head))
      (is (:sci/error (meta class))))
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
    (testing "1 when a check exits below zero, as a crashed process does on Windows"
      (is (= 1 (exit-of 0 crashed-exit))))
    (testing "a check a signal ended gives its code, so the caller sees the checks did not finish"
      (is (= killed-exit (exit-of 1 killed-exit 0))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} missing-resource-test
  (testing "the namespace path without its extension"
    (is (= missing-resource-path
           (remedy/missing-resource missing-namespace-error))))
  (testing "nil when the output names no missing namespace"
    (is (nil? (remedy/missing-resource "Syntax error compiling at (core.clj:1:1).")))
    (is (nil? (remedy/missing-resource nil)))))

(deftest ^{:stratum 2} failure-lines-test
  (let [holding-file (str holding-src "/" missing-resource-path ".clj")
        root         (brick-tree! [holding-file] [holding-resources])
        bare-root    (brick-tree! [holding-file] [])
        no-brick     (brick-tree! [] [])
        remedy-line  (str remedy-prefix (pr-str holding-src))
        findings-for #(sut/failure-lines :findings root bb-edn-file
                                         {:task failed-task :exit 1 :out "" :err %1 :paths %2})
        findings-of  #(findings-for % nil)
        changes?     #(not= (findings-of %1) (findings-of %2))
        after-other  (str unnamed-failure "\n" missing-namespace-error)
        logged-other (str missing-namespace-message "\n"
                          (failure-output [{:message unnamed-failure :file nil}]))
        cause-line   (pr-str [missing-namespace-message])
        other-line   (pr-str [unnamed-failure])]
    (testing "names the :extra-paths entry that holds the missing namespace"
      (is (= [failed-header cause-line remedy-line]
             (sut/failure-lines :full root bb-edn-file
                                {:task failed-task :exit 1 :out "" :err missing-namespace-error}))))
    (testing "under :findings, the message the child printed, after the task's name, then what to add"
      (is (= [failed-header (task-cause cause-line) hint-line]
             (findings-of missing-namespace-error)
             (findings-of after-other))))
    (testing "the full report keeps the child's other output, with the failure line shown as its cause lines"
      (is (= [failed-header unnamed-failure cause-line remedy-line]
             (sut/failure-lines :full root bb-edn-file
                                {:task failed-task :exit 1 :out "" :err after-other}))))
    (testing "under :findings, no line of a task's failure matches one of another task's with the same cause"
      (let [lines-of #(sut/failure-lines :findings root bb-edn-file
                                         {:task % :exit 1 :out "" :err missing-namespace-error})]
        (is (= (count (lines-of failed-task)) (count (lines-of other-task))))
        (is (empty? (set/intersection (set (lines-of failed-task)) (set (lines-of other-task)))))))
    (testing "under :findings, output with no failure line is shown whole, each line after the task's name"
      (is (= [failed-header (task-cause startup-error)] (findings-of startup-error)))
      (is (changes? startup-error other-startup-error)))
    (testing "under :findings, the same lines whether a brick holds the namespace, has a resources directory, or is listed"
      (is (= (findings-of missing-namespace-error)
             (findings-for missing-namespace-error [holding-resources])
             (findings-for missing-namespace-error [holding-src])))
      (is (= (findings-of missing-namespace-error)
             (sut/failure-lines :findings bare-root bb-edn-file
                                {:task failed-task :exit 1 :out "" :err missing-namespace-error})
             (sut/failure-lines :findings no-brick bb-edn-file
                                {:task failed-task :exit 1 :out "" :err missing-namespace-error}))))
    (testing "a namespace logged before a failure line that names none gets no remedy or hint"
      (is (= [failed-header (task-cause other-line)] (findings-of logged-other)))
      (is (= [failed-header missing-namespace-message other-line]
             (sut/failure-lines :full root bb-edn-file
                                {:task failed-task :exit 1 :out "" :err logged-other}))))
    (testing "the full report drops the remedy line once the task lists the src directory"
      (is (= [failed-header cause-line]
             (sut/failure-lines :full root bb-edn-file
                                {:task failed-task :exit 1 :out "" :err missing-namespace-error :paths [holding-src]}))))
    (testing "the header and output alone when no brick holds the namespace"
      (is (= [failed-header unnamed-failure]
             (sut/failure-lines :full root bb-edn-file {:task failed-task :exit 1 :out unnamed-failure :err ""}))))
    (testing "paths in the output are relative to the repository root"
      (let [err (str (.getCanonicalPath (io/file root)) java.io.File/separator cli-main-file)]
        (is (= cli-main-file
               (second (sut/failure-lines :full root bb-edn-file
                                          {:task failed-task :exit 1 :out "" :err err}))))))
    (delete-tree! no-brick)
    (delete-tree! bare-root)
    (delete-tree! root)))

(deftest ^{:stratum 2} task-lines-test
  (let [loaded {:task failed-task :exit 0 :out "" :err ""}
        failed {:task failed-task :exit 1 :out "" :err missing-namespace-error}]
    (testing "a task that loads is named in the full report"
      (is (= [loaded-line] (sut/task-lines :full "." bb-edn-file loaded))))
    (testing "the :findings report leaves out a task that loads"
      (is (= [] (sut/task-lines :findings "." bb-edn-file loaded))))
    (testing "a failed task prints its failure-lines"
      (is (= (sut/failure-lines :findings "." bb-edn-file failed)
             (sut/task-lines :findings "." bb-edn-file failed))))))

(deftest ^{:stratum 2} check-all-test
  (let [findings-of #(with-out-str (sut/check-all! {:repo-root % :report :findings}))
        missing     (check-repo! (:ns absent-namespace) {})
        unreadable  (check-repo! (:ns broken-file) {(:path broken-file) (:source broken-file)})
        object-data (check-repo! (:ns object-file) {(:path object-file) (:source object-file)})
        no-data     (check-repo! (:ns divided-file) {(:path divided-file) (:source divided-file)})]
    (testing "a fresh bb child prints the message of a namespace it cannot locate, naming no file for its own program"
      (let [findings (findings-of missing)]
        (is (str/includes? findings (task-cause (str "[\"" (:message-start absent-namespace)))))
        (is (not (str/includes? findings failure/no-source-file)))))
    (testing "and of a file it cannot read, naming the file from the checkout's root"
      (is (str/includes? (findings-of unreadable) (str " " (pr-str (str check-src "/" (:path broken-file))) "]"))))
    (testing "and of an exception whose data holds its file as an object, printed as text, and the file that threw it"
      (let [findings (findings-of object-data)]
        (is (str/includes? findings (task-cause (pr-str [(:message object-file) (:file-name object-file)]))))
        (is (str/includes? findings (task-cause (pr-str [(:message object-file) (str check-src "/" (:path object-file))]))))))
    (delete-tree! missing)
    (delete-tree! unreadable)
    (testing "and of an exception with no data, after printer roots changed and output with no line end, naming the file that threw it, so the error moved to another file changes the line"
      (is (str/includes? (findings-of no-data) (task-cause (pr-str [(:message divided-file) (str check-src "/" (:path divided-file))])))))
    (delete-tree! object-data)
    (delete-tree! no-data)))
