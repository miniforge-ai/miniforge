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
  "The code pin: which file holds a namespace's source, and what the pin of
   a set of namespaces is."
  (:require
   [ai.miniforge.content-hash.interface :as content-hash]
   [ai.miniforge.etl.code-pin :as code-pin]
   [ai.miniforge.etl.code-pin-sample]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private sample
  "A namespace with dashes in its name, kept in a .cljc file."
  'ai.miniforge.etl.code-pin-sample)

(def ^{:stratum 0} ^:private sample-file
  "The file of `sample` on the classpath."
  "ai/miniforge/etl/code_pin_sample.cljc")

(def ^{:stratum 0} ^:private clj-kept
  "A namespace kept in a .clj file."
  'ai.miniforge.etl.code-pin)

(def ^{:stratum 0} ^:private no-such-ending
  "File endings that no namespace's source has."
  [".no-such-ending"])

(defn- ^{:stratum 0} source-hash [extensions n]
  (#'code-pin/source-hash extensions (the-ns n)))

(defn- ^{:stratum 0} sources-hash [extensions names]
  (#'code-pin/sources-hash extensions (map the-ns names)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-namespace-is-hashed-from-its-source-file
  (let [endings   @#'code-pin/source-extensions
        from-file (content-hash/content-hash (slurp (io/resource sample-file)))]
    (testing "given a namespace with dashes, kept in a .cljc file → its name, and the hash of that file's text"
      (is (= [(str sample) from-file] (source-hash endings sample))))
    (testing "given a namespace kept in a .clj file → hashed as well"
      (is (= (str clj-kept) (first (source-hash endings clj-kept)))))
    (testing "given a namespace with no file of the endings → nil"
      (is (nil? (source-hash no-such-ending sample))))))

(deftest ^{:stratum 1} test-a-pin-is-the-hash-of-its-namespaces-sources
  (let [endings @#'code-pin/source-extensions
        by-name (into {} [(source-hash endings sample)])]
    (testing "given one namespace → the hash of its name and its source's hash"
      (is (= (content-hash/content-hash by-name) (sources-hash endings [sample]))))
    (testing "given one more namespace → another pin"
      (is (not= (sources-hash endings [sample]) (sources-hash endings [sample clj-kept]))))
    (testing "given namespaces without a source → nil, not the hash of nothing"
      (is (nil? (sources-hash no-such-ending [sample]))))))
