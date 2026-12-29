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
  "Going on from an earlier run's outcomes file, through `runner/run-pack`
   on packs that read and write local files."
  (:require
   [ai.miniforge.etl.messages :as msg]
   [ai.miniforge.etl.runner :as runner]
   [ai.miniforge.schema.interface :as schema]
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is testing use-fixtures]])
  (:import
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private records
  "The records the pack reads."
  [{:id "a"} {:id "b"}])

(def ^{:stratum 0} ^:private pipeline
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

(def ^{:stratum 0} ^:dynamic ^:private *dir*
  "The directory of the test that runs, see `in-temp-dir`."
  nil)

(defn- ^{:stratum 0} in-temp-dir
  "Run `test-fn` with a new directory as `*dir*`, deleted afterwards."
  [test-fn]
  (let [dir (.toFile (Files/createTempDirectory "etl-recover" (make-array FileAttribute 0)))]
    (try
      (binding [*dir* dir] (test-fn))
      (finally (run! io/delete-file (reverse (file-seq dir)))))))

(defn- ^{:stratum 0} write-edn! [file value]
  (spit file (pr-str value))
  (str file))

(defn- ^{:stratum 0} read-edn [dir file-name]
  (let [file (io/file dir file-name)]
    (when (.exists file)
      (edn/read-string (slurp file)))))

(defn- ^{:stratum 0} outcomes-file [dir run-id]
  (io/file dir ".outcomes" "pipeline.edn" (str run-id ".edn")))

(defn- ^{:stratum 0} reading-error
  "What the EDN reader says of `text` that it cannot read, or nil."
  [text]
  (try
    (edn/read-string text)
    nil
    (catch Exception e (ex-message e))))

(defn- ^{:stratum 0} run-id-of [result]
  (get-in result [:pipeline-run :pipeline-run/id]))

(defn- ^{:stratum 0} env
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

(defn- ^{:stratum 1} run-pack!
  "Run the pack in `dir` with `context`, its archive stage writing to the
   file `archive` names; see `env`."
  [dir archive context]
  (write-edn! (io/file dir "input.edn") records)
  (runner/run-pack (write-edn! (io/file dir "pipeline.edn") pipeline)
                   (write-edn! (io/file dir "env.edn") (env dir archive))
                   context))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-recovery-sends-only-what-the-earlier-run-did-not-deliver
  (testing "one sink took the records, the other could not be opened and is then put right → only that one is written"
    (let [failed    (run-pack! *dir* nil {})
          run-id    (run-id-of failed)
          cursor    (io/file *dir* ".cursors" "pipeline.edn")
          moved?    (.exists cursor)
          recovered (run-pack! *dir* "archive.edn" {:outcomes/recover (str run-id)})
          run       (:pipeline-run recovered)]
      (is (schema/failed? failed))
      (is (not moved?))
      (is (schema/succeeded? recovered) (pr-str (:error recovered)))
      (is (= [records records] (map (partial read-edn *dir*) ["main.edn" "archive.edn"])))
      (is (= [:completed run-id] ((juxt :pipeline-run/status :pipeline-run/recovers) run)))
      (is (= [{"Main" :delivered "Archive" :delivered} {"Main" :delivered "Archive" :delivered}]
             (map :record/deliveries (:pipeline-run/record-outcomes run))))
      (is (.exists cursor)))))

(deftest ^{:stratum 2} test-a-recovery-admits-the-pipeline-under-the-earlier-key
  (testing "the earlier run had a request key of its own and the recovery names none → still the same pipeline"
    (let [failed    (run-pack! *dir* nil {:request/key "a-key"})
          recovered (run-pack! *dir* "archive.edn" {:outcomes/recover (run-id-of failed)})]
      (is (schema/succeeded? recovered) (pr-str (:error recovered))))))

(deftest ^{:stratum 2} test-a-file-with-damaged-outcomes-is-refused
  (testing "the file is a run's, but its outcomes say nothing → refused, or every record would be sent again"
    (let [run-id  (run-id-of (run-pack! *dir* nil {}))
          file    (outcomes-file *dir* run-id)
          damaged (assoc (edn/read-string (slurp file)) :pipeline-run/record-outcomes [{}])
          _       (write-edn! file damaged)
          result  (run-pack! *dir* "archive.edn" {:outcomes/recover run-id})]
      (is (schema/failed? result))
      (is (nil? (:pipeline-run result)))
      (is (nil? (read-edn *dir* "archive.edn"))))))

(deftest ^{:stratum 2} test-a-file-that-holds-another-run-is-refused
  (testing "the file named for the run holds another run's outcomes → refused, or that run's deliveries would count"
    (let [found  (run-id-of (run-pack! *dir* nil {}))
          asked  (random-uuid)
          file   (outcomes-file *dir* asked)
          _      (io/copy (outcomes-file *dir* found) file)
          result (run-pack! *dir* "archive.edn" {:outcomes/recover asked})]
      (is (= (msg/t :run/recover-another-run {:path (str file) :run asked :found found}) (:error result)))
      (is (nil? (:pipeline-run result)))
      (is (nil? (read-edn *dir* "archive.edn"))))))

(deftest ^{:stratum 2} test-a-run-that-cannot-be-found-is-refused
  (let [[missing broken other] (repeatedly random-uuid)
        path  (comp str (partial outcomes-file *dir*))
        no-id "../pipeline"
        cut   "{:pipeline-run/id "]
    (.mkdirs (.getParentFile (outcomes-file *dir* broken)))
    (spit (outcomes-file *dir* broken) cut)
    (spit (outcomes-file *dir* other) "[]")
    (doseq [[label run-id reason params]
            [["text that is no id" no-id :run/recover-id-invalid {:value no-id}]
             ["a run that left no file" missing :run/recover-not-found {:run missing :path (path missing)}]
             ["a file cut short" broken :run/recover-unreadable {:path (path broken) :error (reading-error cut)}]
             ["a file that holds no run" other :run/recover-not-a-run {:path (path other)}]]]
      (testing (str label " → refused for that reason, and nothing is published")
        (let [result (run-pack! *dir* "archive.edn" {:outcomes/recover run-id})]
          (is (= (msg/t reason params) (:error result)))
          (is (nil? (:pipeline-run result)))
          (is (nil? (read-edn *dir* "main.edn"))))))))

(use-fixtures :each in-temp-dir)

(comment
  (in-temp-dir #(run-pack! *dir* nil {})))
