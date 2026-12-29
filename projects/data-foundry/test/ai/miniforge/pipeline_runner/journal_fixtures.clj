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
(ns ai.miniforge.pipeline-runner.journal-fixtures
  "A pipeline whose run keeps a journal in a directory of the test's own.
   Its connectors and functions note each call, and a test can have a
   function of its own run during one."
  (:require [ai.miniforge.connector.interface :as conn]
            [ai.miniforge.pipeline-plan.interface :as plan]
            [ai.miniforge.pipeline-run-store.interface :as run-store]
            [ai.miniforge.pipeline-runner.interface :as runner]
            [clojure.java.io :as io])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :dynamic true :doc "A directory of this test's own."} *dir* nil)

(def ^{:stratum 0} ^:private store-directory
  "Where the test's store is, in its directory."
  ".runs")

(def ^{:stratum 0} ^:private dataset-ids
  "The one dataset that the stages hand on."
  [#uuid "3b8f0a52-7c1d-4e6f-9a2b-5d4c3b2a1f0e"])

(def ^{:stratum 0} ^:private connection
  "What a connector answers when it connects."
  {:connection/handle :open
   :connector/status  :connected})

(def ^{:stratum 0} ^:private extracted
  "What the source gives: two records and the cursor after them."
  {:records        [{:id "a"} {:id "b"}]
   :extract/cursor {:cursor/type :offset :cursor/value 2}})

(def ^{:stratum 0} admitted
  "Ingest, then Split, which spawns a stage for each record, then Publish."
  (plan/admit {:request/key      "journal"
               :request/pipeline {:pipeline/name      "Journal"
                                  :pipeline/version   "1.0.0"
                                  :pipeline/mode      :full-refresh
                                  :pipeline/record-id :id
                                  :pipeline/stages
                                  [{:stage/name   "Ingest"
                                    :stage/family :ingest}
                                   {:stage/name         "Split"
                                    :stage/family       :normalize
                                    :stage/dependencies ["Ingest"]
                                    :stage/config       {:stage/transform {:transform/type :split}
                                                         :stage/spawn-fn  :per-record}}
                                   {:stage/name         "Publish"
                                    :stage/family       :publish
                                    :stage/dependencies ["Split"]}]}}
              nil))

(defn ^{:stratum 0} in-own-directory
  "A fixture that gives each test an empty directory and deletes it."
  [test-fn]
  (let [dir (.toFile (Files/createTempDirectory "journal" (into-array FileAttribute [])))]
    (try
      (binding [*dir* dir] (test-fn))
      (finally
        (run! io/delete-file (reverse (file-seq dir)))))))

(defn- ^{:stratum 0} note!
  "Add call `k` to atom `calls`, then run what `during` has for it, if
   anything, and return its answer."
  [calls during k]
  (swap! calls conj k)
  (when-let [instead (get during k)] (instead)))

(defn- ^{:stratum 0} split
  "The Split stage's transform: what the test's function for :split
   answers, or else the records, each marked."
  [called records _config]
  (or (called :split) (mapv #(assoc % :split? true) records)))

(defn- ^{:stratum 0} part
  [_records config]
  [{:id (str "part of " (:part/of config))}])

(defn- ^{:stratum 0} part-request
  [{:keys [id]}]
  (let [child-name (str "Part " id)
        config     {:stage/transform {:transform/type :part}
                    :part/of         id}]
    {:spawn/name   child-name
     :spawn/family :normalize
     :spawn/config config}))

(defn- ^{:stratum 0} bound
  "Plan stage `stage` as a pipeline's stage: with what `configs` adds to its
   config, by stage name, with `datasets` as what it reads and writes, and
   with the connector named after its family."
  [configs datasets {:stage/keys [name family] :as stage}]
  (let [config  (merge (:stage/config stage) (get configs name))
        inputs  (if (= :ingest family) [] datasets)
        outputs (if (= :publish family) [] datasets)
        stage   (assoc stage :stage/config config :stage/input-datasets inputs :stage/output-datasets outputs)]
    (cond-> stage
      (not= :normalize family) (assoc :stage/connector-ref family))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} source
  [called]
  (reify
    conn/Connector
    (connect [_ _config _auth] connection)
    (close [_ _handle] {:connector/status :closed})
    conn/SourceConnector
    (discover [_ _handle _opts] {:schemas []})
    (extract [_ _handle _schema-name _opts] (or (called :extract) extracted))
    (checkpoint [_ _handle _connector-id _cursor-state] {})))

(defn- ^{:stratum 1} sink
  [called]
  (reify
    conn/Connector
    (connect [_ _config _auth] connection)
    (close [_ _handle] {:connector/status :closed})
    conn/SinkConnector
    (publish [_ _handle _schema-name _records {:publish/keys [record-ids]}]
      (called :publish)
      (conn/acknowledge-all record-ids))))

(defn- ^{:stratum 1} per-record
  [records _config]
  (mapv part-request records))

(defn ^{:stratum 1} store
  "The test's store, opened again each time, as a new process would."
  []
  (run-store/open-store (io/file *dir* store-directory)))

(def ^{:stratum 1} wanted
  "What a process asks the store for: a run of the admitted plan."
  {:plan           admitted
   :implementation {:runner/version 1}})

(defn- ^{:stratum 1} pipeline
  [configs]
  (let [stages (mapv (partial bound configs dataset-ids) (:plan/stages admitted))]
    (assoc (:plan/pipeline admitted)
           :pipeline/id              (:plan/run-id admitted)
           :pipeline/stages          stages
           :pipeline/input-datasets  []
           :pipeline/output-datasets [])))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run-on
  "Run the pipeline with `owned` as its journal, nil for none. Each call to
   a connector or transform is added to atom `calls`. `during` maps a call,
   :extract, :split or :publish, to a function that runs during it; what
   one for :extract or :split answers, unless nil, is what the call gives.
   `configs` adds to the stages' configs, by stage name, and `context` to
   the run's context. `owned` is released when the pipeline is over, as the
   caller of `execute-pipeline` has to; `current-state` still reads it."
  ([owned calls during] (run-on owned calls during {} {}))
  ([owned calls during configs context]
   (let [called     (partial note! calls during)
         connectors {:ingest  (source called)
                     :publish (sink called)}
         transforms {:split (partial split called)
                     :part  part}
         functions  {:transforms transforms
                     :spawn-fns  {:per-record per-record}}
         journal    (when owned {:pipeline-run/owned owned})]
     (try
       (runner/execute-pipeline (pipeline configs) connectors (merge functions context journal))
       (finally
         (some-> owned run-store/release-run!))))))

(comment
  (in-own-directory #(run-on nil (atom []) {})))
