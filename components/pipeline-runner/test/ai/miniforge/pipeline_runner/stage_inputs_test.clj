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
(ns ai.miniforge.pipeline-runner.stage-inputs-test
  "What a stage is given when several stages come before it."
  (:require
   [ai.miniforge.connector.interface :as conn]
   [ai.miniforge.pipeline-runner.interface :as runner]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.util UUID]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private source
  "A source whose one record says which stage extracted it."
  (reify
    conn/Connector
    (connect [_ _config _auth] {:connection/handle :source :connector/status :connected})
    (close [_ _handle] {:connector/status :closed})
    conn/SourceConnector
    (discover [_ _handle _opts] {:schemas []})
    (extract [_ _handle stage-name _opts] {:records [{:from stage-name}]})
    (checkpoint [_ _handle _connector-id _cursor-state] {})))

(defn- ^{:stratum 0} sink
  "A sink that puts what its publish stage gave it in atom `given`: the
   stages that extracted the :records, and those of each of the :datasets.
   It acknowledges every record."
  [given]
  (reify
    conn/Connector
    (connect [_ _config _auth] {:connection/handle :sink :connector/status :connected})
    (close [_ _handle] {:connector/status :closed})
    conn/SinkConnector
    (publish [_ _handle _schema-name records {:publish/keys [datasets record-ids]}]
      (reset! given {:records  (mapv :from records)
                     :datasets (update-vals datasets (partial mapv :from))})
      (conn/acknowledge-all record-ids))))

(defn- ^{:stratum 0} stage
  "The stage `stage-name`, whose id is its name's, after the stages named
   `after`."
  [stage-name family config after]
  (let [id-of   #(UUID/nameUUIDFromBytes (.getBytes ^String % "UTF-8"))
        dataset #uuid "3b8f0a52-7c1d-4e6f-9a2b-5d4c3b2a1f0e"]
    (cond-> {:stage/id              (id-of stage-name)
             :stage/name            stage-name
             :stage/family          family
             :stage/input-datasets  (if (= :ingest family) [] [dataset])
             :stage/output-datasets (if (= :publish family) [] [dataset])
             :stage/dependencies    (mapv id-of after)
             :stage/config          config}
      (#{:ingest :publish} family) (assoc :stage/connector-ref family))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} given-to-last-stage
  "Run an ingest stage for each of `stage-names`, with `config`, and a
   publish stage after them all. Returns what its sink was given, see
   `sink`, and the run's :status."
  [stage-names config spawn-fns]
  (let [given   (atom nil)
        ingest  (mapv #(stage % :ingest config []) stage-names)
        publish (stage "Publish" :publish {} stage-names)
        result  (runner/execute-pipeline
                 {:pipeline/id              #uuid "5b6c7d8e-9f0a-4b1c-8d2e-3f4a5b6c7d8e"
                  :pipeline/name            "Inputs"
                  :pipeline/version         "1.0.0"
                  :pipeline/mode            :full-refresh
                  :pipeline/stages          (conj ingest publish)
                  :pipeline/input-datasets  []
                  :pipeline/output-datasets []}
                 {:ingest source :publish (sink given)}
                 {:spawn-fns spawn-fns})]
    (assoc @given :status (get-in result [:pipeline-run :pipeline-run/status]))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-stages-that-share-a-name-keep-their-records
  (testing "two stages each spawn a child named Page 1, which passes its parent's record on → the records of both children arrive, and the sink has them in one dataset"
    (let [page (fn [_records _config]
                 [{:spawn/name "Page 1" :spawn/family :normalize :spawn/config {:stage/pass-through? true}}])]
      (is (= {:records ["A" "B" "A" "B"] :datasets {"A" ["A"] "B" ["B"] "Page 1" ["A" "B"]} :status :completed}
             (given-to-last-stage ["A" "B"] {:stage/spawn-fn :page} {:page page}))))))

(deftest ^{:stratum 2} test-records-arrive-in-the-order-of-the-stages
  (testing "more stages than a small map keeps in order → their records come in the order the stage lists them"
    (let [stage-names (mapv #(str "Source " %) (range 12))]
      (is (= [stage-names :completed] ((juxt :records :status) (given-to-last-stage stage-names {} {})))))))

(comment
  (given-to-last-stage ["A" "B"] {} {}))
