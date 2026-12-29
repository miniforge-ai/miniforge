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
(ns ai.miniforge.etl.recover-fixtures
  "A pack that reads and writes local files, and what the tests that go on
   from an earlier run's outcomes file do with it."
  (:require
   [ai.miniforge.etl.runner :as runner]
   [clojure.edn :as edn]
   [clojure.java.io :as io])
  (:import
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} records
  "The records the pack reads."
  [{:id "a"} {:id "b"}])

(def ^{:stratum 0} pipeline
  "Reads its records, then publishes them to Main and after that to Archive."
  {:pipeline/name            "Recover"
   :pipeline/version         "0.1.0"
   :pipeline/mode            :incremental
   :pipeline/record-id       :id
   :pipeline/input-datasets  []
   :pipeline/output-datasets []
   :pipeline/stages
   [{:stage/name "Ingest" :stage/family :ingest :stage/connector-ref :conn/in :stage/dependencies []
     :stage/input-datasets [] :stage/output-datasets [:ds/rows]}
    {:stage/name "Main" :stage/family :publish :stage/connector-ref :conn/main :stage/dependencies ["Ingest"]
     :stage/input-datasets [:ds/rows] :stage/output-datasets []}
    {:stage/name "Archive" :stage/family :publish :stage/connector-ref :conn/archive
     :stage/dependencies ["Ingest" "Main"] :stage/input-datasets [:ds/rows] :stage/output-datasets []}]})

(def ^{:stratum 0} unknown-type
  "A connector type that the runner's registry does not have."
  :no-such-type)

(def ^{:stratum 0} ^:dynamic *dir*
  "The directory of the test that runs, see `in-temp-dir`."
  nil)

(defn ^{:stratum 0} in-temp-dir
  "Run `test-fn` with a new directory as `*dir*`, deleted afterwards."
  [test-fn]
  (let [dir (.toFile (Files/createTempDirectory "etl-recover" (make-array FileAttribute 0)))]
    (try
      (binding [*dir* dir] (test-fn))
      (finally (run! io/delete-file (reverse (file-seq dir)))))))

(defn ^{:stratum 0} write-edn!
  "Write `value` to `file` as EDN, and return the file's path."
  [file value]
  (spit file (pr-str value))
  (str file))

(defn ^{:stratum 0} read-edn
  "What the file `file-name` in `dir` holds, or nil when there is none."
  [dir file-name]
  (let [file (io/file dir file-name)]
    (when (.exists file)
      (edn/read-string (slurp file)))))

(defn ^{:stratum 0} outcomes-file
  "The file the run `run-id` of the pack in `dir` leaves its outcomes in."
  [dir run-id]
  (io/file dir ".outcomes" "pipeline.edn" (str run-id ".edn")))

(defn ^{:stratum 0} run-id-of
  "The id of the run that `result` is of."
  [result]
  (get-in result [:pipeline-run :pipeline-run/id]))

(defn ^{:stratum 0} env
  "The environment whose stages read and write files in `dir`. `archive`
   names the archive stage's file; nil leaves that stage unable to connect."
  [dir archive]
  (let [file     (fn [file-name] {:file/path (str (io/file dir file-name)) :file/format :edn})
        archived (if archive (file archive) {:file/format :edn})]
    {:env/name       "test"
     :env/connectors {:conn/in      {:connector/type :file}
                      :conn/main    {:connector/type :file}
                      :conn/archive {:connector/type :file}}
     :env/stages     {"Ingest" (file "input.edn") "Main" (file "main.edn") "Archive" archived}}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} run-pack!
  "Run the pack in `dir` with `context`, its archive stage writing to the
   file `archive` names; see `env`."
  [dir archive context]
  (write-edn! (io/file dir "input.edn") records)
  (runner/run-pack (write-edn! (io/file dir "pipeline.edn") pipeline)
                   (write-edn! (io/file dir "env.edn") (env dir archive))
                   context))

(comment
  (in-temp-dir #(run-pack! *dir* nil {})))
