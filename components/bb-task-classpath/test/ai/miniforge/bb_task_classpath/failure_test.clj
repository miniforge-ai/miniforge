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
(ns ai.miniforge.bb-task-classpath.failure-test
  (:require [ai.miniforge.bb-task-classpath.failure :as sut]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} parse-message
  "The message of a read error, whose data names the file it is in."
  "EOF while reading, expected ) to match ( at [2,1]")

(def ^{:stratum 0} parse-cause
  "parse-message as a cause line holds it, without the reader's position."
  "EOF while reading, expected ) to match (")

(def ^{:stratum 0} unmatched-message
  "The reader's message for an unmatched delimiter, before and after an
   edit above the opening one moves it."
  {:before "Unmatched delimiter: ), expected: ] to match [ at [2 8]"
   :after  "Unmatched delimiter: ), expected: ] to match [ at [4 8]"})

(def ^{:stratum 0} positioned-message
  "A message that names a position after `to match` and no delimiter,
   before and after the position changes."
  {:before "Failed to match input at [1,2]" :after "Failed to match input at [3,4]"})

(def ^{:stratum 0} source-file
  "The file parse-message's data names, from the checkout's root."
  "src/a/broken.clj")

(def ^{:stratum 0} other-file
  "A second file a chain's data names."
  "src/a/other.clj")

(def ^{:stratum 0} message-start
  "The first line of a message that spans lines."
  "dependency load failed")

(def ^{:stratum 0} message-rest
  "The last line of that message, and the same line after a change to it."
  {:before "Required version1/interface" :after "Required version2/interface"})

(def ^{:stratum 0} report-like-lines
  "Message lines that read like the section rules and fields of
   Babashka's printed report, each naming (:before message-version)."
  ["----- Dependencies version1 -----" "Data: required version1/interface" "Location: version1.clj:1:2"])

(def ^{:stratum 0} message-version
  "The version report-like-lines name, and what a change to one names."
  {:before "version1" :after "version2"})

(def ^{:stratum 0} unreadable-file-message
  "The start of a message that names a file by its absolute path."
  "Could not read ")

(def ^{:stratum 0} escaped-newline
  "How a cause line shows a line break inside a message."
  "\\n")

(def ^{:stratum 0} startup-error
  "Output of a child that failed before its program ran."
  "Exception in thread \"main\" java.lang.NoClassDefFoundError: a/B")

(def ^{:stratum 0} checkout-dir
  "A directory whose name holds a backslash, so its path has one on
   every platform, as a Windows checkout's path does."
  "checkout\\copy")

(defn ^{:stratum 0} failure-output
  "What a check's child prints to stderr for the exception chain CHAIN."
  [chain]
  (binding [*print-namespace-maps* false]
    (pr-str {sut/failure-key chain})))

(defn ^{:stratum 0} absolute
  "FILE under ROOT, as an absolute path."
  [root file]
  (str (.getCanonicalPath (io/file root)) java.io.File/separator file))

(defn ^{:stratum 0} message-causes
  "The cause-lines under ROOT of a failure whose message is LINES joined
   by newlines."
  [root & lines]
  (sut/cause-lines root [{:message (str/join "\n" lines) :file nil}]))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} failure-chain-test
  (let [chain [{:message parse-message :file source-file}]]
    (testing "the chain on the failure line, among the child's other output"
      (is (= chain (sut/failure-chain (str startup-error "\n" (failure-output chain) "\n")))))
    (testing "the last failure line when there are several"
      (is (= chain (sut/failure-chain (str (failure-output []) "\n" (failure-output chain))))))
    (testing "nil when no line is a failure line"
      (is (nil? (sut/failure-chain startup-error)))
      (is (nil? (sut/failure-chain nil))))))

(deftest ^{:stratum 1} cause-lines-test
  (let [root     (.toFile (java.nio.file.Files/createTempDirectory
                           "bb-task-classpath"
                           (make-array java.nio.file.attribute.FileAttribute 0)))
        checkout (doto (io/file root checkout-dir) .mkdirs)
        changes? #(not= (apply message-causes root %1) (apply message-causes root %2))
        paired   #(frequencies (sut/cause-lines root [{:message parse-message :file %1} {:message message-start :file %2}]))]
    (testing "each exception once, its message beside its file, from the checkout's root"
      (is (= [(pr-str [parse-cause source-file]) (pr-str [parse-cause])]
             (sut/cause-lines checkout [{:message parse-message :file (absolute checkout source-file)}
                                        {:message parse-message :file nil}]))))
    (testing "files swapped between two messages change the lines, counted as the gate counts them"
      (is (not= (paired source-file other-file) (paired other-file source-file))))
    (testing "the file Babashka names for a form read from no file is left out"
      (is (= [(pr-str [message-start])] (sut/cause-lines root [{:message message-start :file sut/no-source-file}]))))
    (testing "no line holds the position of an opening delimiter, which an edit above it moves"
      (is (= (message-causes root (:before unmatched-message)) (message-causes root (:after unmatched-message)))))
    (testing "a position after other text than an opening delimiter stays in the message"
      (is (changes? [(:before positioned-message)] [(:after positioned-message)])))
    (testing "a message that spans lines is one line, which a change to any line, or to where they break, changes"
      (is (= [(str "[\"" message-start escaped-newline (:before message-rest) "\"]")]
             (message-causes root message-start (:before message-rest))))
      (is (changes? [message-start (:before message-rest)] [message-start (:after message-rest)]))
      (is (changes? [message-start (:before message-rest)]
                    [(str message-start escaped-newline (:before message-rest))])))
    (testing "a line that reads like a report field or section rule stays in the message"
      (doseq [inner report-like-lines]
        (is (changes? [message-start inner]
                      [message-start (str/replace inner (:before message-version) (:after message-version))]))))
    (testing "a message names a file from the checkout's root, whatever backslashes the root's path holds"
      (is (= [(pr-str [(str unreadable-file-message source-file)])]
             (message-causes checkout (str unreadable-file-message (absolute checkout source-file))))))
    (run! io/delete-file (reverse (file-seq root)))))
