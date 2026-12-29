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
(ns ai.miniforge.etl.recover-test
  "A recovery that names a run it cannot go on from is refused, through
   `runner/run-pack` on the pack of `recover-fixtures`."
  (:require
   [ai.miniforge.etl.inputs :as inputs]
   [ai.miniforge.etl.messages :as msg]
   [ai.miniforge.etl.recover-fixtures :as fx]
   [ai.miniforge.etl.runner :as runner]
   [ai.miniforge.schema.interface :as schema]
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is testing use-fixtures]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} reading-error
  "What the EDN reader says of `text` that it cannot read, or nil."
  [text]
  (try
    (edn/read-string text)
    nil
    (catch Exception e (ex-message e))))

(deftest ^{:stratum 0} test-a-file-with-damaged-outcomes-is-refused
  (testing "the file is a run's, but its outcomes say nothing → refused, or every record would be sent again"
    (let [run-id  (fx/run-id-of (fx/run-pack! fx/*dir* nil {}))
          file    (fx/outcomes-file fx/*dir* run-id)
          damaged (assoc (edn/read-string (slurp file)) :pipeline-run/record-outcomes [{}])
          _       (fx/write-edn! file damaged)
          result  (fx/run-pack! fx/*dir* "archive.edn" {:outcomes/recover run-id})]
      (is (schema/failed? result))
      (is (nil? (:pipeline-run result)))
      (is (nil? (fx/read-edn fx/*dir* "archive.edn"))))))

(deftest ^{:stratum 0} test-a-file-that-holds-another-run-is-refused
  (testing "the file named for the run holds another run's outcomes → refused, or that run's deliveries would count"
    (let [found  (fx/run-id-of (fx/run-pack! fx/*dir* nil {}))
          asked  (random-uuid)
          file   (fx/outcomes-file fx/*dir* asked)
          _      (io/copy (fx/outcomes-file fx/*dir* found) file)
          result (fx/run-pack! fx/*dir* "archive.edn" {:outcomes/recover asked})]
      (is (= (msg/t :run/recover-another-run {:path (str file) :run asked :found found}) (:error result)))
      (is (nil? (:pipeline-run result)))
      (is (nil? (fx/read-edn fx/*dir* "archive.edn"))))))

(deftest ^{:stratum 0} test-an-unknown-connector-type-is-reported-before-the-earlier-run
  (testing "given an unknown connector type and a recovery from a run that left no file → the failure of the inputs"
    (let [unknown  (assoc-in (fx/env fx/*dir* nil) [:env/connectors :conn/main :connector/type] fx/unknown-type)
          pipeline (fx/write-edn! (io/file fx/*dir* "pipeline.edn") fx/pipeline)
          env      (fx/write-edn! (io/file fx/*dir* "env.edn") unknown)
          result   (runner/run-pack pipeline env {:outcomes/recover (random-uuid)})]
      (is (schema/failed? result))
      (is (nil? (:pipeline-run result)))
      (is (= (:error (inputs/load-inputs pipeline env)) (:error result))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-run-that-cannot-be-found-is-refused
  (let [[missing broken other] (repeatedly random-uuid)
        path  (comp str (partial fx/outcomes-file fx/*dir*))
        no-id "../pipeline"
        cut   "{:pipeline-run/id "]
    (.mkdirs (.getParentFile (fx/outcomes-file fx/*dir* broken)))
    (spit (fx/outcomes-file fx/*dir* broken) cut)
    (spit (fx/outcomes-file fx/*dir* other) "[]")
    (doseq [[label run-id reason params]
            [["text that is no id" no-id :run/recover-id-invalid {:value no-id}]
             ["a run that left no file" missing :run/recover-not-found {:run missing :path (path missing)}]
             ["a file cut short" broken :run/recover-unreadable {:path (path broken) :error (reading-error cut)}]
             ["a file that holds no run" other :run/recover-not-a-run {:path (path other)}]]]
      (testing (str label " → refused for that reason, and nothing is published")
        (let [result (fx/run-pack! fx/*dir* "archive.edn" {:outcomes/recover run-id})]
          (is (= (msg/t reason params) (:error result)))
          (is (nil? (:pipeline-run result)))
          (is (nil? (fx/read-edn fx/*dir* "main.edn"))))))))

(use-fixtures :each fx/in-temp-dir)
