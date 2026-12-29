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
(ns ai.miniforge.etl.inputs-test
  "What `etl.inputs` reads from the two files of a pack, and which it
   refuses."
  (:require
   [ai.miniforge.etl.inputs :as inputs]
   [ai.miniforge.etl.messages :as msg]
   [ai.miniforge.etl.recover-fixtures :as fx]
   [ai.miniforge.etl.registry :as registry]
   [ai.miniforge.pipeline-config.interface :as pc]
   [ai.miniforge.schema.interface :as schema]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is testing use-fixtures]]))

(use-fixtures :each fx/in-temp-dir)

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private absent
  "The name of a file that the test's directory does not have."
  "absent.edn")

(def ^{:stratum 0} ^:private placeholder-env
  "An environment with a placeholder that every process can resolve."
  {:env/name       "test"
   :env/connectors {:conn/in {:connector/type :file}}
   :env/stages     {"Ingest" {:file/path "${PATH}"}}})

(defn- ^{:stratum 0} path-of
  "The path of the file `file-name` in the test's directory."
  [file-name]
  (str (io/file fx/*dir* file-name)))

(defn- ^{:stratum 0} write-pack!
  "Write the fixtures' pipeline and `env` to the test's directory. Returns
   the two paths."
  [env]
  {:pipeline (fx/write-edn! (io/file fx/*dir* "pipeline.edn") fx/pipeline)
   :env      (fx/write-edn! (io/file fx/*dir* "env.edn") env)})

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-file-that-is-not-there-fails-as-its-reader-says
  (let [{:keys [pipeline env]} (write-pack! placeholder-env)
        nowhere                (path-of absent)
        no-pipeline            (:error (pc/load-pipeline nowhere))
        no-env                 (:error (pc/read-env-config nowhere))]
    (testing "given no pipeline file → the pipeline loader's error, for the inputs and for the run configuration"
      (is (schema/failed? (inputs/load-inputs nowhere env)))
      (is (= no-pipeline (:error (inputs/load-inputs nowhere env))))
      (is (= no-pipeline (:error (inputs/load-run-configuration nowhere env)))))
    (testing "given no environment file → the environment reader's error"
      (is (schema/failed? (inputs/load-inputs pipeline nowhere)))
      (is (= no-env (:error (inputs/load-inputs pipeline nowhere)))))))

(deftest ^{:stratum 1} test-the-environment-is-kept-as-written-and-resolved
  (testing "given a placeholder in the environment → :written keeps it, and the other forms have its value"
    (let [{:keys [pipeline env]} (write-pack! placeholder-env)
          resolved               (pc/resolve-env-config placeholder-env)
          loaded                 (:inputs (inputs/load-inputs pipeline env))
          configuration          (:run-configuration (inputs/load-run-configuration pipeline env))]
      (is (not= placeholder-env resolved))
      (is (= [placeholder-env resolved] [(:written loaded) (:env-config loaded)]))
      (is (= (:pipeline (pc/load-pipeline pipeline)) (:pipeline loaded) (:pipeline configuration)))
      (is (= resolved (:environment configuration))))))

(deftest ^{:stratum 1} test-a-connector-type-the-runner-lacks-is-refused
  (testing "given an environment that names an unknown connector type → a failure that names it and the types there are"
    (let [unknown                (assoc-in placeholder-env [:env/connectors :conn/in :connector/type] fx/unknown-type)
          {:keys [pipeline env]} (write-pack! unknown)
          params                 {:unknown   (pr-str [fx/unknown-type])
                                  :supported (pr-str (registry/supported-types))}
          result                 (inputs/load-inputs pipeline env)]
      (is (schema/failed? result))
      (is (= (msg/t :run/connector-types-unsupported params) (:error result))))))
