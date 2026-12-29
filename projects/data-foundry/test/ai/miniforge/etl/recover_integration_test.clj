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
(ns ai.miniforge.etl.recover-integration-test
  "Going on from an earlier run's outcomes file: each test runs the pack of
   `recover-fixtures` twice, through `runner/run-pack` on local files."
  (:require
   [ai.miniforge.etl.messages :as msg]
   [ai.miniforge.etl.recover-fixtures :as fx]
   [ai.miniforge.schema.interface :as schema]
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is testing use-fixtures]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-a-recovery-sends-only-what-the-earlier-run-did-not-deliver
  (testing "one sink took the records, the other could not be opened and is then put right → only that one is written"
    (let [failed    (fx/run-pack! fx/*dir* nil {})
          run-id    (fx/run-id-of failed)
          cursor    (io/file fx/*dir* ".cursors" "pipeline.edn")
          moved?    (.exists cursor)
          recovered (fx/run-pack! fx/*dir* "archive.edn" {:outcomes/recover (str run-id)})
          run       (:pipeline-run recovered)]
      (is (schema/failed? failed))
      (is (not moved?))
      (is (schema/succeeded? recovered) (pr-str (:error recovered)))
      (is (= [fx/records fx/records] (map (partial fx/read-edn fx/*dir*) ["main.edn" "archive.edn"])))
      (is (= [:completed run-id] ((juxt :pipeline-run/status :pipeline-run/recovers) run)))
      (is (= [{"Main" :delivered "Archive" :delivered} {"Main" :delivered "Archive" :delivered}]
             (map :record/deliveries (:pipeline-run/record-outcomes run))))
      (is (.exists cursor)))))

(deftest ^{:stratum 0} test-a-recovery-admits-the-pipeline-under-the-earlier-key
  (testing "the earlier run had a request key of its own and the recovery names none → still the same pipeline"
    (let [failed    (fx/run-pack! fx/*dir* nil {:request/key "a-key"})
          recovered (fx/run-pack! fx/*dir* "archive.edn" {:outcomes/recover (fx/run-id-of failed)})]
      (is (schema/succeeded? recovered) (pr-str (:error recovered))))))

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

(use-fixtures :each fx/in-temp-dir)
