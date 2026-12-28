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
(ns oss-experiment-test
  (:require [babashka.fs :as fs]
            [cheshire.core :as json]
            [clojure.test :refer [deftest is]]
            [oss-experiment :as experiment]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} write! [root path text]
  (let [file (fs/path root path)]
    (fs/create-dirs (fs/parent file))
    (spit (str file) text)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} candidate-test-inputs-are-identical-while-production-stays-at-each-revision
  (let [root (str (fs/create-temp-dir {:prefix "catalog-input-fixture-"}))
        git (partial experiment/execute! root "git")
        source "components/example/src/example/core.clj"
        test "components/example/test/example/core_test.cljc"
        resource "components/fixtures/test-resources/expected.edn"
        obsolete "components/obsolete/test/old.clj"]
    (try
      (git "init" "-b" "main")
      (doseq [[key value] {"user.name" "Fixture" "user.email" "fixture@miniforge.ai" "commit.gpgsign" "false"}]
        (git "config" key value))
      (doseq [path [source test resource obsolete]] (write! root path "baseline"))
      (git "add" ".")
      (git "commit" "-m" "Baseline")
      (let [baseline (git "rev-parse" "HEAD")]
        (doseq [path [source test resource]] (write! root path "candidate"))
        (fs/delete (fs/path root obsolete))
        (git "add" ".")
        (git "commit" "-m" "Candidate")
        (let [head (git "rev-parse" "HEAD")
              candidate (experiment/frozen-tests! root baseline head)]
          (git "reset" "--hard" baseline)
          (let [before (experiment/frozen-tests! root baseline head)]
            (is (= candidate before))
            (is (= baseline (git "rev-parse" "HEAD")))
            (is (= "baseline" (slurp (str (fs/path root source)))))
            (doseq [path [test resource]] (is (= "candidate" (slurp (str (fs/path root path))))))
            (is (not (fs/exists? (fs/path root obsolete))))
            (is (= [test] (:tests before)))
            (is (= (experiment/digest (pr-str before)) (experiment/digest (pr-str candidate)))))))
      (finally (fs/delete-tree root)))))

(deftest ^{:stratum 1} real-variant-processes-write-bound-receipts-for-a-production-improvement
  (let [root (str (fs/create-temp-dir {:prefix "catalog-receipt-fixture-"}))
        git (partial experiment/execute! root "git")
        source "components/example/src/example/core.clj"
        test "components/example/test/example/core_test.cljc"
        resource "components/example/test-resources/expected.edn"
        cases (str "(ns example.core-test (:require [clojure.test :refer [deftest is]] "
                   "[clojure.edn :as edn] [clojure.java.io :as io] [example.core :as core]))\n"
                   "(deftest improvement (is (= 1 (core/value))) "
                   "(is (= :candidate (edn/read-string (slurp (io/resource \"expected.edn\"))))))\n")]
    (try
      (git "init" "-b" "main")
      (doseq [[key value] {"user.name" "Fixture" "user.email" "fixture@miniforge.ai" "commit.gpgsign" "false"}]
        (git "config" key value))
      (write! root "deps.edn" (pr-str {:paths ["components/example/src"]
                                       :deps {'org.clojure/clojure {:mvn/version "1.12.0"}}
                                       :aliases {:test {:extra-paths ["components/example/test"]}
                                                 :dev {:extra-paths ["components/example/test-resources"]}}}))
      (write! root source "(ns example.core)\n(defn value [] 0)\n")
      (write! root test "(ns example.core-test)\n")
      (write! root resource ":baseline")
      (git "add" ".")
      (git "commit" "-m" "Baseline")
      (let [baseline (git "rev-parse" "HEAD")]
        (write! root source "(ns example.core)\n(defn value [] 1)\n")
        (write! root test cases)
        (write! root resource ":candidate")
        (git "add" ".")
        (git "commit" "-m" "Candidate")
        (let [head (git "rev-parse" "HEAD")
              identity {:attempt_id "fixture-attempt" :baseline_commit baseline :head_commit head}
              receipts (mapv (fn [variant]
                               (git "reset" "--hard" (if (= "baseline" variant) baseline head))
                               (let [path (str (fs/path root (str variant ".json")))
                                     opts (assoc identity :variant variant :source (str (fs/cwd))
                                                 :checkout root :output path)]
                                 ;; The baseline's failure is expected. Printed, verify would count it as
                                 ;; this suite's own.
                                 (with-out-str
                                   (experiment/run-experiment! (mapcat (fn [[key value]] [(str "--" (name key)) value]) opts)))
                                 (json/parse-string (slurp path) true))) ["baseline" "candidate"])
              [before after] receipts]
          (doseq [receipt receipts]
            (is (= identity (select-keys receipt (keys identity))))
            (is (= 1 (:schema_version receipt)))
            (is (= [test] (:test_paths receipt)))
            (is (= 1 (get-in receipt [:counts :test])))
            (is (= 0 (get-in receipt [:counts :error])))
            (is (= 2 (+ (get-in receipt [:counts :pass]) (get-in receipt [:counts :fail])))))
          (is (= baseline (:observed_commit before)))
          (is (= head (:observed_commit after)))
          (is (= (:test_digest before) (:test_digest after)))
          (is (re-matches #"[a-f0-9]{64}" (:test_digest before)))
          (is (= [1 0] (mapv :exit receipts)))
          (is (= [1 0] (mapv #(get-in % [:counts :fail]) receipts)))))
      (finally (fs/delete-tree root)))))
