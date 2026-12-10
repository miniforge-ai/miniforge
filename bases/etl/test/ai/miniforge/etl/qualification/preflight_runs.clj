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
(ns ai.miniforge.etl.qualification.preflight-runs
  "Runs the preflight gate's fixtures and returns what happened as plain
   data. Through the pipeline runner, recording connectors count every
   call. Through the ETL entry point, file connectors read a small input
   and write one output file per fixture, so the file's existence shows
   whether the sink ran. Also validates the shipped packs and reads what
   the config hash pins."
  (:require
   [ai.miniforge.connector.interface :as conn]
   [ai.miniforge.etl.qualification.preflight-fixtures :as fx]
   [ai.miniforge.etl.qualification.preflight-pipelines :as pipelines]
   [ai.miniforge.etl.runner :as runner]
   [ai.miniforge.pipeline-runner.interface :as pr-run]
   [clojure.java.io :as io]
   [clojure.string :as str])
  (:import
   (java.io File)
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute)))

;------------------------------------------------------------------------------ Layer 0

;; Recording connectors
(defrecord ^{:stratum 0} RecordingConnector [calls records]
  conn/Connector
  (connect [_ _config _auth]
    (swap! calls conj :connect)
    {:connection/handle "recording" :connector/status :connected})
  (close [_ _handle]
    (swap! calls conj :close)
    {:connector/status :closed})

  conn/SourceConnector
  (discover [_ _handle _opts] {:schemas [] :discover/total-count 0})
  (extract [_ _handle _schema-name _opts]
    (swap! calls conj :extract)
    {:records records :extract/cursor nil :extract/has-more false})
  (checkpoint [_ _handle _connector-id _cursor-state]
    {:checkpoint/status :committed})

  conn/SinkConnector
  (publish [_ _handle _schema-name published _opts]
    (swap! calls conj :publish)
    {:publish/records-written (count published) :publish/records-failed 0}))

(defrecord ^{:stratum 0} SourceOnlyConnector [calls]
  conn/Connector
  (connect [_ _config _auth]
    (swap! calls conj :connect)
    {:connection/handle "source-only" :connector/status :connected})
  (close [_ _handle]
    (swap! calls conj :close)
    {:connector/status :closed})

  conn/SourceConnector
  (discover [_ _handle _opts] {:schemas [] :discover/total-count 0})
  (extract [_ _handle _schema-name _opts]
    (swap! calls conj :extract)
    {:records [] :extract/cursor nil :extract/has-more false})
  (checkpoint [_ _handle _connector-id _cursor-state]
    {:checkpoint/status :committed}))

;; Observation as plain data
(defn- ^{:stratum 0} problem-summary [result]
  (mapv #(select-keys % [:stage/id :stage/name :preflight/problem :preflight/ref])
        (:preflight/problems result)))

(defn- ^{:stratum 0} stage-run-summary
  "A stage run's status and rule errors and, for a stage that ran a quality
   pack, the report's counts and each rejected record's index and rule."
  [stage-run]
  (let [rule-errors (mapv :error/kind (:quality/rule-errors stage-run))
        report      (:quality-report stage-run)
        violations  (mapv #(select-keys % [:record-index :rule-id]) (:report/violations report))
        quality     {:total      (:report/total report)
                     :passed     (:report/passed report)
                     :failed     (:report/failed report)
                     :violations violations}
        summary     (select-keys stage-run [:stage/name :status :error-kind :pass-through?])]
    (cond-> (assoc summary :rule-errors rule-errors)
      report (assoc :quality quality))))

;; Files
(defn ^{:stratum 0} workspace-root
  "The nearest directory at or above the current one holding
   workspace.edn, or \".\" when none does."
  []
  (loop [dir (.getAbsoluteFile (io/file "."))]
    (cond
      (nil? dir)                              "."
      (.exists (io/file dir "workspace.edn")) (.getPath dir)
      :else                                   (recur (.getParentFile dir)))))

(defn- ^{:stratum 0} write-edn! [dir file-name value]
  (let [f (io/file dir file-name)]
    (spit f (pr-str value))
    (.getPath f)))

(defn ^{:stratum 0} with-temp-dir
  "Call `f` with a fresh temp directory, deleted afterwards."
  [f]
  (let [dir (.toFile (Files/createTempDirectory "preflight-gate" (make-array FileAttribute 0)))]
    (try
      (f dir)
      (finally
        (doseq [f (reverse (file-seq dir))]
          (io/delete-file f true))))))

(defn ^{:stratum 0} read-docs
  "The user guide's text, or nil when the file is missing."
  [root]
  (let [f (io/file root fx/docs-path)]
    (when (.isFile f) (slurp f))))

(defn- ^{:stratum 0} pipeline-file? [^File f]
  (and (.isFile f)
       (str/ends-with? (.getName f) ".edn")
       (= "pipelines" (.getName (.getParentFile f)))))

(defn- ^{:stratum 0} file-texts [root paths]
  (into {} (map (juxt identity #(slurp (io/file root %)))) paths))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} run-summary [result]
  (let [stage-runs (get-in result [:pipeline-run :pipeline-run/stage-runs])]
    {:success?   (true? (:success? result))
     :scheduled? (some? (:pipeline-run result))
     :problems   (problem-summary result)
     :stage-runs (mapv stage-run-summary stage-runs)}))

(defn- ^{:stratum 1} sink-connector [kind calls]
  (case kind
    :recording   (->RecordingConnector calls [])
    :source-only (->SourceOnlyConnector calls)))

(defn ^{:stratum 1} unlisted-packs
  "Pipelines under packs/data-foundry that the fixtures' shipped-pack list
   leaves out."
  [root]
  (let [base   (.normalize (.toPath (io/file root)))
        listed (set (map first fx/shipped-packs))]
    (->> (file-seq (io/file root "packs/data-foundry"))
         (filter pipeline-file?)
         (map #(str (.relativize base (.normalize (.toPath ^File %)))))
         (remove listed)
         sort
         vec)))

(defn ^{:stratum 1} validate-shipped
  "Validate one shipped pack through `etl.runner/validate-pack`."
  [root [pipeline env]]
  (let [result (runner/validate-pack (str (io/file root pipeline)) (str (io/file root env)))
        stages (get-in result [:pipeline :pipeline/stages])]
    {:pipeline pipeline
     :valid?   (true? (:success? result))
     :stages   (count stages)
     :problems (problem-summary result)}))

(defn ^{:stratum 1} config
  "What the run was configured with: the registered names and the text of
   every shipped pack and the user guide, so the config hash pins them."
  [root]
  (let [pack-texts (file-texts root (flatten fx/shipped-packs))
        docs       {fx/docs-path (read-docs root)}]
    {:registered    fx/registered
     :shipped-packs pack-texts
     :docs          docs}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run-in-runner
  "Run `fixture` through `pipeline-runner/execute-pipeline` with recording
   connectors."
  [fixture]
  (let [source-calls (atom [])
        sink-calls   (atom [])
        source       (->RecordingConnector source-calls fx/input-records)
        sink         (sink-connector (get fixture :fixture/sink :recording) sink-calls)
        connectors   {(:source fx/ids) source
                      (:sink fx/ids)   sink}
        pipeline     (pipelines/runner-pipeline fixture)
        result       (pr-run/execute-pipeline pipeline connectors (pipelines/runner-context fixture))]
    (assoc (run-summary result)
           :source-calls @source-calls
           :sink-calls   @sink-calls)))

(defn ^{:stratum 2} run-through-etl
  "Run `fixture` through `etl.runner/run-pack` with files under `dir`."
  [dir fixture]
  (let [fixture-name (name (:fixture/id fixture))
        input        (write-edn! dir "input.edn" fx/input-records)
        output       (io/file dir (str fixture-name "-output.edn"))
        env          (write-edn! dir (str fixture-name "-env.edn") (pipelines/pack-env input (.getPath output)))
        pipeline     (write-edn! dir (str fixture-name "-pipeline.edn") (pipelines/pack-pipeline fixture))]
    (assoc (run-summary (runner/run-pack pipeline env {}))
           :published? (.exists output))))

(comment
  (run-in-runner (fx/by-id :unresolved-transform))
  (with-temp-dir #(run-through-etl % (first fx/named-faults))))
