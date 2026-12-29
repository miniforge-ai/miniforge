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
(ns ai.miniforge.etl.code-origin-test
  "What a process can tell of where its code came from: a namespace's
   source file, a file written since a time, and the file that defined a
   function."
  (:require
   [ai.miniforge.etl.code-origin :as origin]
   [ai.miniforge.etl.code-pin-sample :as sample-ns]
   [ai.miniforge.etl.recover-fixtures :as fx]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is testing use-fixtures]])
  (:import
   [java.lang.management ManagementFactory]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private endings
  "The endings that a namespace's source file can have."
  [".clj" ".cljc"])

(def ^{:stratum 0} ^:private no-such-ending
  "File endings that no namespace's source has."
  [".no-such-ending"])

(def ^{:stratum 0} ^:private sample
  "A namespace with dashes in its name, kept in a .cljc file."
  'ai.miniforge.etl.code-pin-sample)

(def ^{:stratum 0} ^:private sample-path
  "The path that `sample` is loaded from on the classpath."
  "ai/miniforge/etl/code_pin_sample.cljc")

(def ^{:stratum 0} ^:private in-an-archive
  "The path of a source that the classpath has inside an archive."
  "clojure/core.clj")

(def ^{:stratum 0} ^:private repl-file
  "The file that a var defined at a REPL is said to come from."
  "NO_SOURCE_PATH")

(def ^{:stratum 0} ^:private written-file
  "The name of the file that the tests write."
  "written")

(def ^{:stratum 0} ^:private missing-file
  "The name of a file that is not there, and is not named as an archive."
  "gone")

(def ^{:stratum 0} ^:private missing-archives
  "Names of archives that are not there, with the ending in either case."
  ["gone.jar" "GONE.JAR"])

(def ^{:stratum 0} ^:private after-every-write
  "A time later than any file was written."
  Long/MAX_VALUE)

(def ^{:stratum 0} ^:private written-at
  "A time that the tests write a file at, in milliseconds: a whole second,
   which every file system keeps."
  1700000000000)

(def ^{:stratum 0} ^:private one-second
  "A second, in milliseconds: the grain that a process start is taken back
   to."
  1000)

(def ^{:stratum 0} ^:private made-by-another
  "A function that another function made."
  (constantly []))

(def ^{:stratum 0} ^:private without-a-name
  "A function at the top of a namespace that the compiler numbers, since no
   var holds it."
  (first [(fn [records] records)]))

(def ^{:stratum 0} ^:private without-a-source
  "A top-level function of a namespace that has no source file, in a var
   that names no file."
  (binding [*ns* (create-ns 'ai.miniforge.etl.code-origin-no-source)]
    (deref (doto (eval '(clojure.core/defn kept [records] records)) (alter-meta! dissoc :file)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-the-start-of-this-process-is-taken-back-to-a-whole-second
  (let [jvm-start (.getStartTime (ManagementFactory/getRuntimeMXBean))
        started   (origin/started)]
    (testing "given this process → its start, less than a second earlier, on a whole second"
      (is (<= started jvm-start))
      (is (< (- jvm-start started) one-second))
      (is (zero? (mod started one-second))))))

(defn- ^{:stratum 1} written [at]
  (doto (io/file fx/*dir* written-file)
    (spit "")
    (.setLastModified at)))

(defn- ^{:stratum 1} define-again!
  "Define the function `called` in `sample` again, as code that is evaluated
   under the file name `file` does."
  [file called]
  (binding [*ns*   (the-ns sample)
            *file* file]
    (eval (list 'clojure.core/defn called '[records _config] 'records))))

(deftest ^{:stratum 1} test-a-namespaces-source-is-found-under-the-path-it-loads-from
  (testing "given a namespace with dashes, kept in a .cljc file → its path with underscores, and that file"
    (is (= [sample-path (io/resource sample-path)] (origin/source endings (the-ns sample)))))
  (testing "given a namespace with no file of the endings → nil"
    (is (nil? (origin/source no-such-ending (the-ns sample))))))

(deftest ^{:stratum 1} test-an-archive-of-the-classpath-that-is-gone-is-told
  (let [entry (partial io/file fx/*dir*)]
    (testing "given an entry named as an archive that is not there, in either case → true"
      (is (= [true true] (map (comp origin/lost-archive? entry) missing-archives))))
    (testing "given an entry that is not there and is not named as an archive → false"
      (is (false? (origin/lost-archive? (entry missing-file)))))
    (testing "given an archive that is there → false"
      (is (false? (origin/lost-archive? (doto (entry (first missing-archives)) (spit ""))))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-file-written-since-a-time-is-told
  (let [file (written written-at)
        url  (.toURL (.toURI file))]
    (testing "given a file written before the time → false, for the file and for its URL"
      (is (= [false false] (map (partial origin/written-since? (inc written-at)) [file url]))))
    (testing "given a file written at the time, or after it → true"
      (is (= [true true] (map #(origin/written-since? % file) [written-at (dec written-at)])))
      (is (true? (origin/written-since? written-at url))))
    (testing "given a source inside an archive → false, whatever the time"
      (is (false? (origin/written-since? 0 (io/resource in-an-archive)))))
    (testing "given a file that is not there → true, whatever the time"
      (is (true? (origin/written-since? after-every-write (io/file fx/*dir* missing-file)))))
    (testing "given no time → since the start of this process"
      (is (false? (origin/written-since? file)))
      (is (true? (with-redefs [origin/started (constantly written-at)] (origin/written-since? file)))))))

(deftest ^{:stratum 2} test-the-file-that-defined-a-function-is-told
  (let [before (deref #'sample-ns/replaced)]
    (define-again! repl-file 'defined-again)
    (define-again! sample-path 'replaced)
    (testing "given a top-level function that its namespace's file defined, with a dash in its name or without → that namespace"
      (is (= (the-ns sample) (origin/defined-in endings sample-ns/kept)))
      (is (= (the-ns sample) (origin/defined-in endings sample-ns/left-alone))))
    (testing "given files of other endings → nil"
      (is (nil? (origin/defined-in no-such-ending sample-ns/kept))))
    (testing "given a function defined again at a REPL → nil"
      (is (nil? (origin/defined-in endings (deref #'sample-ns/defined-again)))))
    (testing "given a function that its var no longer holds → nil"
      (is (nil? (origin/defined-in endings before))))
    (testing "given a function that another made, one that the compiler numbered, and one of a namespace without a source → nil"
      (is (= [nil nil nil] (map (partial origin/defined-in endings) [made-by-another without-a-name without-a-source]))))))

(use-fixtures :each fx/in-temp-dir)
