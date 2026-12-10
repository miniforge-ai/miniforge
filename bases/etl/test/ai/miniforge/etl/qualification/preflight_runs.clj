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
   whether the sink ran."
  (:require
   [ai.miniforge.connector.interface :as conn]
   [ai.miniforge.data-quality.interface :as dq]
   [ai.miniforge.etl.qualification.preflight-fixtures :as fx]
   [ai.miniforge.etl.runner :as runner]
   [ai.miniforge.pipeline-runner.interface :as pr-run]
   [clojure.java.io :as io]
   [clojure.string :as str])
  (:import
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute)
   (java.time Instant)))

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

(defn- ^{:stratum 0} stage-run-summary [stage-run]
  (assoc (select-keys stage-run [:stage/name :status :error-kind :pass-through?])
         :rule-errors (mapv :error/kind (:quality/rule-errors stage-run))))

;; Building the fixture pipelines
(defn- ^{:stratum 0} keep-records [records _config] records)

(defn- ^{:stratum 0} middle-stage
  "The middle stage's family and config: a validate stage whose one rule
   runs the check fn :fixture/rule names, or the fixture's :fixture/middle
   over a declared pass-through."
  [fixture]
  (if-let [rule (:fixture/rule fixture)]
    {:stage/family :validate
     :stage/config {:stage/quality-pack
                    {:pack/id    :fixture-pack
                     :pack/rules [(dq/custom-rule :fixture-rule
                                                  (case rule
                                                    :throws            (fn [_record] (throw (IllegalStateException.)))
                                                    :assertion-error   (fn [_record] (assert false))
                                                    :malformed-verdict (constantly {:valid? "yes"})))]}}}
    (merge {:stage/family :normalize :stage/config {:stage/pass-through? true}}
           (:fixture/middle fixture))))

(defn- ^{:stratum 0} pack-pipeline
  "The pipeline EDN the ETL entry point loads for `fixture`."
  [fixture]
  (let [{:keys [ingest middle publish]} fx/stage-names]
    {:pipeline/name            "Preflight Gate"
     :pipeline/version         "1.0.0"
     :pipeline/mode            :full-refresh
     :pipeline/input-datasets  []
     :pipeline/output-datasets []
     :pipeline/stages
     [{:stage/name ingest :stage/family :ingest :stage/connector-ref :conn/in
       :stage/input-datasets [] :stage/output-datasets [:ds/raw] :stage/dependencies []
       :stage/config (get fixture :fixture/ingest {})}
      (merge {:stage/name middle :stage/family :normalize :stage/config {:stage/pass-through? true}
              :stage/input-datasets [:ds/raw] :stage/output-datasets [:ds/mid] :stage/dependencies [ingest]}
             (:fixture/middle fixture))
      {:stage/name publish :stage/family :publish :stage/connector-ref :conn/out
       :stage/input-datasets [:ds/mid] :stage/output-datasets [] :stage/dependencies [middle]}]}))

(defn- ^{:stratum 0} pack-env [input output]
  {:env/name       "preflight-gate"
   :env/connectors {:conn/in  {:connector/type :file}
                    :conn/out {:connector/type :file}}
   :env/stages     {(:ingest fx/stage-names)  {:file/path input :file/format :edn}
                    (:publish fx/stage-names) {:file/path output :file/format :edn}}})

;; Files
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
        (run! io/delete-file (reverse (file-seq dir)))))))

(defn ^{:stratum 0} read-docs
  "The user guide's text, or nil when the file is missing."
  [root]
  (let [f (io/file root fx/docs-path)]
    (when (.isFile f) (slurp f))))

(defn ^{:stratum 0} unlisted-packs
  "Pipelines under packs/data-foundry that the fixtures' shipped-pack list
   leaves out."
  [root]
  (let [base   (.normalize (.toPath (io/file root)))
        listed (set (map first fx/shipped-packs))]
    (->> (file-seq (io/file root "packs/data-foundry"))
         (filter #(and (.isFile ^java.io.File %)
                       (str/ends-with? (.getName ^java.io.File %) ".edn")
                       (= "pipelines" (.getName (.getParentFile ^java.io.File %)))))
         (map #(str (.relativize base (.normalize (.toPath ^java.io.File %)))))
         (remove listed)
         sort
         vec)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} run-summary [result]
  {:success?   (true? (:success? result))
   :scheduled? (some? (:pipeline-run result))
   :problems   (problem-summary result)
   :stage-runs (mapv stage-run-summary (get-in result [:pipeline-run :pipeline-run/stage-runs]))})

(defn- ^{:stratum 1} runner-pipeline [fixture]
  (let [{:keys [source sink ingest middle publish raw mid]} fx/ids
        names fx/stage-names]
    {:pipeline/id #uuid "00000000-0000-4000-8000-000000000000"
     :pipeline/name "Preflight Gate" :pipeline/version "1.0.0" :pipeline/mode :full-refresh
     :pipeline/input-datasets [] :pipeline/output-datasets []
     :pipeline/created-at Instant/EPOCH :pipeline/updated-at Instant/EPOCH
     :pipeline/stages
     [{:stage/id ingest :stage/name (:ingest names) :stage/family :ingest :stage/connector-ref source
       :stage/input-datasets [] :stage/output-datasets [raw] :stage/dependencies []
       :stage/config (get fixture :fixture/ingest {})}
      (merge {:stage/id middle :stage/name (:middle names)
              :stage/input-datasets [raw] :stage/output-datasets [mid] :stage/dependencies [ingest]}
             (middle-stage fixture))
      {:stage/id publish :stage/name (:publish names) :stage/family :publish :stage/connector-ref sink
       :stage/input-datasets [mid] :stage/output-datasets [] :stage/dependencies [middle]}]}))

(defn- ^{:stratum 1} runner-context [fixture]
  {:transforms {:registered-transform keep-records}
   :spawn-fns  {:registered-spawn (fn [_records _config] [(:fixture/spawn fixture)])}})

(defn ^{:stratum 1} validate-shipped
  "Validate one shipped pack through `etl.runner/validate-pack`."
  [root [pipeline env]]
  (let [result (runner/validate-pack (str (io/file root pipeline)) (str (io/file root env)))]
    {:pipeline pipeline
     :valid?   (true? (:success? result))
     :stages   (count (get-in result [:pipeline :pipeline/stages]))
     :problems (problem-summary result)}))

(defn ^{:stratum 1} config
  "What the run was configured with: the registered names and the text of
   every shipped pack and the user guide, so the config hash pins them."
  [root]
  {:registered    fx/registered
   :shipped-packs (into {}
                        (for [path (flatten fx/shipped-packs)]
                          [path (slurp (io/file root path))]))
   :docs          {fx/docs-path (read-docs root)}})

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run-in-runner
  "Run `fixture` through `pipeline-runner/execute-pipeline` with recording
   connectors."
  [fixture]
  (let [source-calls (atom [])
        sink-calls   (atom [])
        sink         (case (get fixture :fixture/sink :recording)
                       :recording   (->RecordingConnector sink-calls [])
                       :source-only (->SourceOnlyConnector sink-calls))
        connectors   {(:source fx/ids) (->RecordingConnector source-calls fx/input-records)
                      (:sink fx/ids)   sink}
        result       (pr-run/execute-pipeline (runner-pipeline fixture) connectors (runner-context fixture))]
    (assoc (run-summary result)
           :source-calls @source-calls
           :sink-calls   @sink-calls)))

(defn ^{:stratum 2} run-through-etl
  "Run `fixture` through `etl.runner/run-pack` with files under `dir`."
  [dir fixture]
  (let [fixture-name (name (:fixture/id fixture))
        input        (write-edn! dir "input.edn" fx/input-records)
        output       (io/file dir (str fixture-name "-output.edn"))
        env          (write-edn! dir (str fixture-name "-env.edn") (pack-env input (.getPath output)))
        pipeline     (write-edn! dir (str fixture-name "-pipeline.edn") (pack-pipeline fixture))]
    (assoc (run-summary (runner/run-pack pipeline env {}))
           :published? (.exists output))))
