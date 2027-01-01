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
(ns ai.miniforge.etl.outcomes-integration-test
  "The file that says what became of each record, through `runner/run-pack`
   on packs that read and write local files."
  (:require
   [ai.miniforge.etl.outcomes :as outcomes]
   [ai.miniforge.etl.runner :as runner]
   [ai.miniforge.schema.interface :as schema]
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]])
  (:import
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private records
  "Two records, the second without the value the rule requires."
  [{:id "a" :value "1"} {:id "b" :value nil}])

(defn- ^{:stratum 0} stage [stage-name family after config]
  (merge {:stage/name            stage-name
          :stage/family          family
          :stage/input-datasets  (if (= :ingest family) [] [:ds/rows])
          :stage/output-datasets (if (= :publish family) [] [:ds/rows])
          :stage/dependencies    after}
         config))

(defn- ^{:stratum 0} write-edn! [file value]
  (io/make-parents file)
  (spit file (pr-str value))
  (str file))

(defn- ^{:stratum 0} temp-dir []
  (.toFile (Files/createTempDirectory "etl-outcomes" (make-array FileAttribute 0))))

(defn- ^{:stratum 0} delete-dir! [dir]
  (run! io/delete-file (reverse (file-seq dir))))

(defn- ^{:stratum 0} contents [result]
  (edn/read-string (slurp (:outcomes/path result))))

(defn- ^{:stratum 0} cursor-file [dir]
  (io/file dir ".cursors" "pipeline.edn"))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} run-in!
  "Run an incremental pack with the fields of `declared` in `dir`, and
   return the run's result."
  [dir declared]
  (let [rule     {:rule/type :required :rule/field :value}
        stages   [(stage "Ingest" :ingest [] {:stage/connector-ref :conn/in})
                  (stage "Check" :validate ["Ingest"]
                         {:stage/config {:stage/quality-pack {:pack/id :valued :pack/rules [rule]}}})
                  (stage "Publish" :publish ["Check"] {:stage/connector-ref :conn/out})]
        pipeline (merge {:pipeline/name            "Outcomes"
                         :pipeline/version         "0.1.0"
                         :pipeline/mode            :incremental
                         :pipeline/stages          stages
                         :pipeline/input-datasets  []
                         :pipeline/output-datasets []}
                        declared)
        input    (write-edn! (io/file dir "input.edn") records)
        output   (str (io/file dir "output.edn"))
        env      {:env/name       "test"
                  :env/connectors {:conn/in {:connector/type :file} :conn/out {:connector/type :file}}
                  :env/stages     {"Ingest"  {:file/path input :file/format :edn}
                                   "Publish" {:file/path output :file/format :edn}}}]
    (runner/run-pack (write-edn! (io/file dir "pipeline.edn") pipeline)
                     (write-edn! (io/file dir "env.edn") env))))

(deftest ^{:stratum 1} test-a-callers-printer-does-not-change-the-file
  (testing "print limits, unreadable strings and #= forms bound around the write → the file reads back with every record"
    (let [dir (temp-dir)]
      (try
        (let [ids      ["a" "b" "c"]
              run      {:pipeline-run/id              (random-uuid)
                        :pipeline-run/record-outcomes (mapv (fn [id] {:record/id id :record/deliveries {"Publish" :delivered}}) ids)}
              pipeline (str (io/file dir "pipeline.edn"))
              result   (binding [*print-length* 1 *print-level* 1 *print-readably* false *print-dup* true]
                         (outcomes/keep-outcomes! pipeline "key" (schema/success :pipeline-run run)))]
          (is (= (:pipeline-run/record-outcomes run)
                 (:pipeline-run/record-outcomes (contents result)))))
        (finally (delete-dir! dir))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-partial-run-leaves-a-file-naming-what-it-left-out
  (testing "a rule rejects one of two records and the pipeline allows it → the file has both, with the rule, and their totals"
    (let [dir (temp-dir)]
      (try
        (let [result (run-in! dir {:pipeline/record-id :id :pipeline/publication :allow-partial})
              saved  (contents result)
              [a b]  (:pipeline-run/record-outcomes saved)]
          (is (schema/succeeded? result) (pr-str (:error result)))
          (is (= :partial (:pipeline-run/status saved)))
          (is (= ["a" {"Publish" :delivered}] ((juxt :record/id :record/deliveries) a)))
          (is (= ["b" :rejected 1] [(:record/id b) (:record/verdict b) (count (:rule/ids b))]))
          (is (= {:rejected 1 :accepted 1} (get-in saved [:pipeline-run/record-counts :records/by-verdict])))
          (is (empty? (:pipeline-run/unfinished-stages saved)))
          (is (.exists (cursor-file dir))))
        (finally (delete-dir! dir))))))

(deftest ^{:stratum 2} test-a-refused-run-leaves-the-file-too
  (testing "the same run under the default policy → it fails for its own reason, and the file says which record and which stage"
    (let [dir (temp-dir)]
      (try
        (let [result (run-in! dir {:pipeline/record-id :id})
              saved  (contents result)]
          (is (schema/failed? result))
          (is (= [:accepted :rejected] (map :record/verdict (:pipeline-run/record-outcomes saved))))
          (is (= [["Publish" :publication]]
                 (map (juxt :stage/name :error-kind) (:pipeline-run/unfinished-stages saved)))))
        (finally (delete-dir! dir))))))

(deftest ^{:stratum 2} test-a-file-that-cannot-be-written-fails-the-run
  (doseq [[label declared reasons] [["a run that ended partial" {:pipeline/publication :allow-partial} 1]
                                    ["a run that had failed" {} 2]]]
    (testing (str label ", with a plain file where the directory should be → a failure that keeps the run and marks it as not over, and the cursor stays")
      (let [dir (temp-dir)]
        (try
          (spit (io/file dir ".outcomes") "in the way")
          (let [result (run-in! dir (assoc declared :pipeline/record-id :id))]
            (is (schema/failed? result))
            (is (= reasons (count (str/split (:error result) #"; "))) (:error result))
            (is (some? (:pipeline-run result)))
            (is (true? (:run/unfinished? result)))
            (is (nil? (:outcomes/path result)))
            (is (not (.exists (cursor-file dir)))))
          (finally (delete-dir! dir)))))))

(deftest ^{:stratum 2} test-a-pipeline-without-a-record-id-writes-nothing
  (testing "no :pipeline/record-id → no file, and the result names none"
    (let [dir (temp-dir)]
      (try
        (is (nil? (:outcomes/path (run-in! dir {}))))
        (is (not (.exists (io/file dir ".outcomes"))))
        (finally (delete-dir! dir))))))

(comment
  (run-in! (temp-dir) {:pipeline/record-id :id}))
