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
   [ai.miniforge.etl.runner :as runner]
   [ai.miniforge.schema.interface :as schema]
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is testing]])
  (:import
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private records [{:id "a"} {:id "b"}])

(defn- ^{:stratum 0} stage [stage-name family after connector-ref]
  {:stage/name            stage-name
   :stage/family          family
   :stage/connector-ref   connector-ref
   :stage/input-datasets  (if (= :ingest family) [] [:ds/rows])
   :stage/output-datasets (if (= :publish family) [] [:ds/rows])
   :stage/dependencies    after})

(defn- ^{:stratum 0} write-edn! [file value]
  (spit file (pr-str value))
  (str file))

(defn- ^{:stratum 0} read-edn [file]
  (when (.exists (io/file file))
    (edn/read-string (slurp file))))

(defn- ^{:stratum 0} in-temp-dir
  "Call `f` with a new directory that is deleted afterwards."
  [f]
  (let [dir (.toFile (Files/createTempDirectory "etl-recover" (make-array FileAttribute 0)))]
    (try
      (f dir)
      (finally (run! io/delete-file (reverse (file-seq dir)))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} run-in!
  "Run the incremental pack in `dir` with `context`. It publishes to
   main.edn and then to the file `archive` names, as the archive stage's
   :file/path; nil leaves that stage unable to connect."
  [dir archive context]
  (let [pipeline {:pipeline/name            "Recover"
                  :pipeline/version         "0.1.0"
                  :pipeline/mode            :incremental
                  :pipeline/record-id       :id
                  :pipeline/stages          [(stage "Ingest" :ingest [] :conn/in)
                                             (stage "Main" :publish ["Ingest"] :conn/main)
                                             (stage "Archive" :publish ["Ingest" "Main"] :conn/archive)]
                  :pipeline/input-datasets  []
                  :pipeline/output-datasets []}
        file     (fn [file-name] {:file/path (str (io/file dir file-name)) :file/format :edn})
        env      {:env/name       "test"
                  :env/connectors {:conn/in      {:connector/type :file}
                                   :conn/main    {:connector/type :file}
                                   :conn/archive {:connector/type :file}}
                  :env/stages     {"Ingest"  (file "input.edn")
                                   "Main"    (file "main.edn")
                                   "Archive" (if archive (file archive) {:file/format :edn})}}]
    (write-edn! (io/file dir "input.edn") records)
    (runner/run-pack (write-edn! (io/file dir "pipeline.edn") pipeline)
                     (write-edn! (io/file dir "env.edn") env)
                     context)))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-recovery-sends-only-what-the-earlier-run-did-not-deliver
  (testing "the first of two sinks took the records and the second could not be opened; then the second is put right → only the second is written"
    (in-temp-dir
     (fn [dir]
       (let [failed    (run-in! dir nil {})
             run-id    (get-in failed [:pipeline-run :pipeline-run/id])
             cursor    (io/file dir ".cursors" "pipeline.edn")
             moved?    (.exists cursor)
             recovered (run-in! dir "archive.edn" {:outcomes/recover (str run-id)})
             run       (:pipeline-run recovered)]
         (is (schema/failed? failed))
         (is (not moved?))
         (is (schema/succeeded? recovered) (pr-str (:error recovered)))
         (is (= records (read-edn (io/file dir "main.edn"))))
         (is (= records (read-edn (io/file dir "archive.edn"))))
         (is (= [:completed run-id] ((juxt :pipeline-run/status :pipeline-run/recovers) run)))
         (is (= [{"Main" :delivered "Archive" :delivered} {"Main" :delivered "Archive" :delivered}]
                (map :record/deliveries (:pipeline-run/record-outcomes run))))
         (is (.exists cursor)))))))

(deftest ^{:stratum 2} test-a-recovery-admits-the-pipeline-under-the-earlier-key
  (testing "the earlier run had a request key of its own and the recovery names none → still the same pipeline"
    (in-temp-dir
     (fn [dir]
       (let [failed    (run-in! dir nil {:request/key "a-key"})
             recovered (run-in! dir "archive.edn" {:outcomes/recover (get-in failed [:pipeline-run :pipeline-run/id])})]
         (is (schema/succeeded? recovered) (pr-str (:error recovered))))))))

(deftest ^{:stratum 2} test-a-file-with-damaged-outcomes-is-refused
  (testing "the file is a run's, but its outcomes say nothing → refused, or every record would be sent again"
    (in-temp-dir
     (fn [dir]
       (let [run-id (get-in (run-in! dir nil {}) [:pipeline-run :pipeline-run/id])
             file   (io/file dir ".outcomes" "pipeline.edn" (str run-id ".edn"))
             _      (write-edn! file (assoc (read-edn file) :pipeline-run/record-outcomes [{}]))
             result (run-in! dir "archive.edn" {:outcomes/recover run-id})]
         (is (schema/failed? result))
         (is (nil? (:pipeline-run result)))
         (is (nil? (read-edn (io/file dir "archive.edn")))))))))

(deftest ^{:stratum 2} test-a-run-that-cannot-be-found-is-refused
  (in-temp-dir
   (fn [dir]
     (let [broken (random-uuid)
           other  (random-uuid)
           folder (io/file dir ".outcomes" "pipeline.edn")]
       (.mkdirs folder)
       (spit (io/file folder (str broken ".edn")) "{:pipeline-run/id ")
       (spit (io/file folder (str other ".edn")) "[]")
       (doseq [[label run-id] [["text that is no id" "../pipeline"]
                               ["a run that left no file" (random-uuid)]
                               ["a file cut short" broken]
                               ["a file that holds no run" other]]]
         (testing (str label " → refused, and nothing is published")
           (let [result (run-in! dir "archive.edn" {:outcomes/recover run-id})]
             (is (schema/failed? result))
             (is (nil? (:pipeline-run result)))
             (is (nil? (read-edn (io/file dir "main.edn")))))))))))

(comment
  (in-temp-dir (fn [dir] (run-in! dir nil {}))))
