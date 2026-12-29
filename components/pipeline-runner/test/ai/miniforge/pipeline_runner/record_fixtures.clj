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
(ns ai.miniforge.pipeline-runner.record-fixtures
  "Small pipelines over in-memory connectors, for tests of what a run says
   about its records."
  (:require
   [ai.miniforge.connector.interface :as conn]
   [ai.miniforge.pipeline-runner.interface :as runner]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} quality-pack
  "Keeps out a record whose :ok? is false."
  {:pack/id    :ok-pack
   :pack/rules [{:rule/id       :must-be-ok
                 :rule/severity :error
                 :rule/check-fn (fn [record] {:valid? (not (false? (:ok? record))) :message "not ok"})}]})

(defn- ^{:stratum 0} ok-unless-boom
  "A rule's verdict: not valid when :ok? is false. It throws on :boom?, as
   a validator does that gives no answer."
  [{:keys [ok? boom?]}]
  (when boom? (throw (ex-info "no answer" {})))
  {:valid? (not (false? ok?)) :message "not ok"})

(defn- ^{:stratum 0} valid [_record]
  {:valid? true})

(def ^{:stratum 0} allow-partial
  "What a pipeline declares to publish while it leaves records out."
  {:pipeline/record-id :id :pipeline/publication :allow-partial})

(defn- ^{:stratum 0} source
  "A source connector that extracts `records`, or the value of the stage's
   name in them when they are a map."
  [records]
  (reify
    conn/Connector
    (connect [_ _config _auth] {:connection/handle :source :connector/status :connected})
    (close [_ _handle] {:connector/status :closed})
    conn/SourceConnector
    (discover [_ _handle _opts] {:schemas []})
    (extract [_ _handle schema-name _opts] {:records (if (map? records) (get records schema-name) records)})
    (checkpoint [_ _handle _connector-id _cursor-state] {})))

(defn ^{:stratum 0} sink
  "A sink connector that answers each publish with the receipt status
   `statuses` gives a record id, :acknowledged when it gives none. It
   appends the ids of each publish to the vector in atom `published`."
  [published statuses]
  (reify
    conn/Connector
    (connect [_ _config _auth] {:connection/handle :sink :connector/status :connected})
    (close [_ _handle] {:connector/status :closed})
    conn/SinkConnector
    (publish [_ _handle _schema-name _records {:publish/keys [record-ids]}]
      (swap! published conj record-ids)
      (conn/publish-result (mapv #(conn/receipt % (get statuses % :acknowledged)) record-ids)))))

(defn ^{:stratum 0} unreachable-sink []
  (reify
    conn/Connector
    (connect [_ _config _auth] (throw (ex-info "no route to sink" {})))
    (close [_ _handle] {:connector/status :closed})
    conn/SinkConnector
    (publish [_ _handle _schema-name _records _opts] (conn/publish-result []))))

(defn- ^{:stratum 0} summed
  "One record for a whole dataset."
  [records _config]
  [{:id "sum" :total (count records)}])

(defn- ^{:stratum 0} failing [_records _config]
  (throw (ex-info "transform failed" {})))

(defn- ^{:stratum 0} fragile
  "The records as they are, unless one of them has :boom?."
  [records _config]
  (if (some :boom? records) (throw (ex-info "transform failed" {})) records))

(defn- ^{:stratum 0} unskipped
  "The records without those that have :skip?."
  [records _config]
  (into [] (remove :skip?) records))

(defn- ^{:stratum 0} one-child
  "A spawn fn's request for one stage, with the config's :child/name and
   :child/family (default :publish), when there are records."
  [records config]
  (when (seq records)
    [{:spawn/name          (:child/name config)
      :spawn/family        (get config :child/family :publish)
      :spawn/connector-ref :sink}]))

(defn ^{:stratum 0} stage
  "The stage `stage-name`, whose id is its name's, after the stages named
   `after`."
  [stage-name family config after]
  (let [id-of    #(java.util.UUID/nameUUIDFromBytes (.getBytes ^String % "UTF-8"))
        datasets [#uuid "3b8f0a52-7c1d-4e6f-9a2b-5d4c3b2a1f0e"]]
    {:stage/id              (id-of stage-name)
     :stage/name            stage-name
     :stage/family          family
     :stage/connector-ref   (get {:ingest :source :publish :sink} family)
     :stage/input-datasets  (if (= :ingest family) [] datasets)
     :stage/output-datasets (if (= :publish family) [] datasets)
     :stage/dependencies    (mapv id-of after)
     :stage/config          config}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} result-after
  "The result of running `stages` on `records` with `sink-connector`, as a
   pipeline that also has the fields of `declared`, and with the keys of
   `context` in the run's context. The run goes on from the run `earlier`
   when there is one."
  ([earlier declared stages records sink-connector]
   (result-after earlier declared stages records sink-connector {}))
  ([earlier declared stages records sink-connector context]
   (runner/execute-pipeline
    (merge {:pipeline/id              #uuid "00000000-0000-4000-8000-00000000000a"
            :pipeline/name            "Records"
            :pipeline/version         "1.0.0"
            :pipeline/mode            :full-refresh
            :pipeline/stages          stages
            :pipeline/input-datasets  []
            :pipeline/output-datasets []}
           declared)
    {:source (source records) :sink sink-connector}
    (cond-> (merge {:transforms {:summed summed :failing failing :fragile fragile :unskipped unskipped}
                    :spawn-fns  {:failing failing :one-child one-child}}
                   context)
      earlier (assoc :pipeline-run/recovers earlier)))))

(def ^{:stratum 1} fragile-pack
  "Keeps out a record whose :ok? is false, and gives no answer on one with
   :boom?."
  {:pack/id    :fragile-pack
   :pack/rules [{:rule/id :must-be-ok :rule/severity :error :rule/check-fn ok-unless-boom}]})

(def ^{:stratum 1} lenient-pack
  "Keeps no record out."
  {:pack/id    :lenient-pack
   :pack/rules [{:rule/id :anything-goes :rule/severity :error :rule/check-fn valid}]})

(def ^{:stratum 1} checked-stages
  "Ingest, a quality check and a publish."
  [(stage "Ingest" :ingest {} [])
   (stage "Check" :validate {:stage/quality-pack quality-pack} ["Ingest"])
   (stage "Publish" :publish {} ["Check"])])

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} run
  "The run of `result-after` with no run before it, with or without a
   context."
  (comp :pipeline-run (partial result-after nil)))

(comment
  (run {:pipeline/record-id :id} checked-stages [{:id "a"}] (sink (atom []) {}) {:cancelled? (constantly true)}))
