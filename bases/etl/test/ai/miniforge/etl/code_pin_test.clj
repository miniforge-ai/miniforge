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
(ns ai.miniforge.etl.code-pin-test
  "The code pin: which file holds a namespace's source, how an archive and
   a registered function are named, and what the pin of them is."
  (:require
   [ai.miniforge.content-hash.interface :as content-hash]
   [ai.miniforge.etl.code-origin :as origin]
   [ai.miniforge.etl.code-pin :as code-pin]
   [ai.miniforge.etl.code-pin-sample :as sample-ns]
   [ai.miniforge.etl.recover-fixtures :as fx]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing use-fixtures]])
  (:import
   [java.io File]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private sample
  "A namespace with dashes in its name, kept in a .cljc file."
  'ai.miniforge.etl.code-pin-sample)

(def ^{:stratum 0} ^:private sample-file
  "The file of `sample` on the classpath."
  "ai/miniforge/etl/code_pin_sample.cljc")

(def ^{:stratum 0} ^:private clj-kept
  "A namespace kept in a .clj file, inside an archive."
  'clojure.string)

(def ^{:stratum 0} ^:private long-ago
  "A time before this process started, in milliseconds, for a file that the
   tests write to count as not written since."
  1700000000000)

(def ^{:stratum 0} ^:private before-every-write
  "A process start earlier than any file was written: each file may hold
   something else than the process loaded."
  0)

(def ^{:stratum 0} ^:private no-such-ending
  "File endings that no namespace's source has."
  [".no-such-ending"])

(def ^{:stratum 0} ^:private library
  "The name of an archive, as a library's jar has one."
  "library.jar")

(def ^{:stratum 0} ^:private missing-library
  "The name of an archive that is not there."
  "gone.jar")

(def ^{:stratum 0} ^:private missing-directory
  "The name of a classpath entry that is not there and is not named as an
   archive, as a directory that was never made."
  "gone")

(def ^{:stratum 0} ^:private abc
  "The text that the tests write as an archive's bytes."
  "abc")

(def ^{:stratum 0} ^:private abc-digest
  "The SHA-256 digest of the three bytes of `abc`, in hex."
  "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")

(def ^{:stratum 0} ^:private sources
  "The hash of some sources."
  "the hash of some sources")

(def ^{:stratum 0} ^:private made-by-another
  "A function that another function made."
  (constantly []))

(def ^{:stratum 0} ^:private without-a-name
  "A function at the top of a namespace that the compiler numbers, since no
   var holds it."
  (first [(fn [records] records)]))

(def ^{:stratum 0} ^:private typed-at-a-repl
  "The var of a top-level function whose namespace has no source file, as
   one typed at a REPL."
  (binding [*ns* (create-ns 'ai.miniforge.etl.code-pin-no-source)]
    (eval '(clojure.core/defn kept [records] records))))

(defn- ^{:stratum 0} source-hash [extensions n]
  (#'code-pin/source-hash extensions (the-ns n)))

(defn- ^{:stratum 0} sources-hash [extensions names]
  (#'code-pin/sources-hash extensions (map the-ns names)))

(defn- ^{:stratum 0} check-removed
  "What `check`, `origin/written-since?`, says of a file that is removed
   just before."
  [check & args]
  (.delete (io/file (last args)))
  (apply check args))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} removed-at-the-check
  "What `read` gives of a file that is removed after `read` took its bytes,
   just before its write time is read."
  [read]
  (with-redefs [origin/written-since? (partial check-removed origin/written-since?)]
    (read)))

(defn- ^{:stratum 1} twice-after-a-write
  "What two calls of `read` give in a process that started before every
   file was written."
  [read]
  (with-redefs [origin/started (constantly before-every-write)]
    [(read) (read)]))

(defn- ^{:stratum 1} registered-functions []
  (let [known   {:top sample-ns/kept :var #'sample-ns/kept}
        unknown {:made made-by-another :numbered without-a-name :typed typed-at-a-repl}]
    (code-pin/registered {:transforms (merge known unknown {:none nil}) :logger identity})))

(deftest ^{:stratum 1} test-a-pin-is-the-hash-of-its-namespaces-sources
  (let [endings @#'code-pin/source-extensions
        by-name (into {} [(source-hash endings sample)])]
    (testing "given one namespace → the hash of its name and its source's hash"
      (is (= (content-hash/content-hash by-name) (sources-hash endings [sample]))))
    (testing "given one more namespace → another pin"
      (is (not= (sources-hash endings [sample]) (sources-hash endings [sample clj-kept]))))
    (testing "given namespaces without a source → nil, not the hash of nothing"
      (is (nil? (sources-hash no-such-ending [sample]))))))

(deftest ^{:stratum 1} test-a-pin-covers-sources-and-archives
  (let [pin  #'code-pin/pin
        jars [[library abc-digest]]]
    (testing "given sources and archives → the hash of the sources, and the hash of the archives"
      (is (= {:code/sources sources :code/archives (content-hash/content-hash jars)} (pin sources jars))))
    (testing "given an archive with other bytes → another pin"
      (is (not= (pin sources jars) (pin sources [[library sources]]))))
    (testing "given no sources → nil, whatever the archives"
      (is (nil? (pin nil jars))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-namespace-is-hashed-from-its-source-file
  (let [endings   @#'code-pin/source-extensions
        from-file (content-hash/content-hash (slurp (io/resource sample-file)))]
    (testing "given a namespace with dashes, kept in a .cljc file → its name, and the hash of that file's text"
      (is (= [(str sample) from-file] (source-hash endings sample))))
    (testing "given a namespace kept in a .clj file → hashed as well"
      (is (= (str clj-kept) (first (source-hash endings clj-kept)))))
    (testing "given a file written since the process started → its name, and another identity at each read"
      (let [[once again] (twice-after-a-write #(source-hash endings sample))]
        (is (= [(str sample) (str sample)] (map first [once again])))
        (is (not= once again))))
    (testing "given a source inside an archive, in a process that started before every write → the same at each read"
      (is (apply = (twice-after-a-write #(source-hash endings clj-kept)))))
    (testing "given a namespace with no file of the endings → nil"
      (is (nil? (source-hash no-such-ending sample))))))

(deftest ^{:stratum 2} test-an-archive-is-named-by-its-bytes
  (let [algorithm @#'code-pin/digest-algorithm
        jar       (doto (io/file fx/*dir* library) (spit abc) (.setLastModified long-ago))
        gone      (str (io/file fx/*dir* missing-library))
        classpath (str/join File/pathSeparator [(str fx/*dir*) (str jar) (str (io/file fx/*dir* missing-directory))])]
    (testing "given a file → its name, and the digest of its bytes"
      (is (= [library abc-digest] (#'code-pin/archive algorithm (str jar)))))
    (testing "given a file written since the process started → its name, and another identity at each read"
      (let [[once again] (twice-after-a-write #(#'code-pin/archive algorithm (str jar)))]
        (is (= [library library] (map first [once again])))
        (is (not= once again))))
    (testing "given an archive that is not there → its name, and another identity at each read"
      (let [[once again] [(#'code-pin/archive algorithm gone) (#'code-pin/archive algorithm gone)]]
        (is (= [missing-library missing-library] (map first [once again])))
        (is (not= once again))))
    (testing "given a classpath with a directory, a file and an entry that is not there and no archive → the file alone"
      (is (= [[library abc-digest]] (#'code-pin/archives algorithm classpath))))
    (testing "given a file removed after it was read, before its write time is → its name, and not its digest"
      (let [removed (removed-at-the-check #(#'code-pin/archive algorithm (str jar)))]
        (is (= library (first removed)))
        (is (not= abc-digest (second removed)))))))

(deftest ^{:stratum 2} test-a-registered-function-is-known-by-its-namespaces-source
  (let [[once again] [(registered-functions) (registered-functions)]
        known        [(.getName (class sample-ns/kept)) (content-hash/content-hash (slurp (io/resource sample-file)))]]
    (testing "given a top-level function of a namespace with a source file, and its var → its class and the file's hash, at every read"
      (is (= {:top known :var known} (select-keys (:transforms once) [:top :var])))
      (is (= {:top known :var known} (select-keys (:transforms again) [:top :var]))))
    (doseq [[label k function] [["another function made" :made made-by-another]
                                ["the compiler numbered" :numbered without-a-name]
                                ["a namespace without a source file holds" :typed @typed-at-a-repl]]]
      (testing (str "given a function that " label " → its class, and an identity of that read alone")
        (is (= (.getName (class function)) (first (get-in once [:transforms k]))))
        (is (not= (get-in once [:transforms k]) (get-in again [:transforms k])))))
    (testing "given a function whose file was written since the process started → an identity of that read alone"
      (is (apply not= (map #(get-in % [:transforms :top]) (twice-after-a-write registered-functions)))))
    (testing "given a keyword that holds nothing → nothing, at every read"
      (is (contains? (:transforms once) :none))
      (is (= [nil nil] (map #(get-in % [:transforms :none]) [once again]))))
    (testing "given a registry the context does not have, and a key that is no registry → an empty registry, and the key left out"
      (is (= {} (:spawn-fns once)))
      (is (= #{:transforms :spawn-fns} (set (keys once)))))))

(use-fixtures :each fx/in-temp-dir)
