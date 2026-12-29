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
(ns ai.miniforge.etl.runner-test
  "The key that names a pack's run. The tests that run a pack are in
   projects/data-foundry."
  (:require
   [ai.miniforge.etl.runner :as runner]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private pipeline
  "The path of a pipeline's file, as it is typed."
  "pack/pipeline.edn")

(def ^{:stratum 0} ^:private pipeline-otherwise
  "The same file by another path."
  "pack/pipelines/../pipeline.edn")

(def ^{:stratum 0} ^:private environment
  "The path of an environment's file."
  "pack/envs/dev.edn")

(def ^{:stratum 0} ^:private other-environment
  "The path of another environment's file."
  "pack/envs/prod.edn")

(def ^{:stratum 0} ^:private callers-key
  "A request key that a caller gives."
  "the caller's key")

(defn- ^{:stratum 0} run-key [pipeline-path env-path context]
  (#'runner/run-key pipeline-path env-path context))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-pack-and-an-environment-have-one-key
  (let [typed (run-key pipeline environment {})]
    (testing "given no key of the caller's → both files' whole paths, one to a line"
      (is (= (mapv #(.getCanonicalPath (io/file %)) [pipeline environment]) (str/split-lines typed))))
    (testing "given the same pipeline by another path → the same key"
      (is (= typed (run-key pipeline-otherwise environment {}))))
    (testing "given another environment → another key"
      (is (not= typed (run-key pipeline other-environment {}))))
    (testing "given a key of the caller's → that key, whatever the paths"
      (is (= callers-key (run-key pipeline environment {:request/key callers-key}))))))
