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
(ns ai.miniforge.pipeline-runner.record-identity-test
  "Records are named by the pipeline's declared record id, and a stage whose
   records cannot be named fails before its rules or its sink see them."
  (:require
   [ai.miniforge.connector.interface :as conn]
   [ai.miniforge.pipeline-runner.interface :as runner]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private quality-pack
  "Keeps out a record whose :ok? is not true."
  {:pack/id    :ok-pack
   :pack/rules [{:rule/id       :must-be-ok
                 :rule/severity :error
                 :rule/check-fn (fn [record] {:valid? (true? (:ok? record)) :message "not ok"})}]})

(defn- ^{:stratum 0} sink
  "A sink that appends the record ids of each publish to `published`."
  [published]
  (reify
    conn/Connector
    (connect [_ _config _auth] {:connection/handle :sink :connector/status :connected})
    (close [_ _handle] {:connector/status :closed})
    conn/SinkConnector
    (publish [_ _handle _schema-name _records opts]
      (swap! published conj (:publish/record-ids opts))
      (conn/acknowledge-all (:publish/record-ids opts)))))

(defn- ^{:stratum 0} source
  "A source whose extract gives `records`."
  [records]
  (reify
    conn/Connector
    (connect [_ _config _auth] (conn/connect-result :source))
    (close [_ _handle] (conn/close-result))
    conn/SourceConnector
    (discover [_ _handle _opts] (conn/discover-result []))
    (extract [_ _handle _schema-name _opts] (conn/extract-result records nil false))
    (checkpoint [_ _handle _connector-id _cursor-state] (conn/checkpoint-result nil))))

(defn- ^{:stratum 0} stage [family config]
  {:stage/id            (random-uuid)
   :stage/name          (name family)
   :stage/family        family
   :stage/connector-ref :conn/sink
   :stage/config        config})

(defn- ^{:stratum 0} wired
  "`stage-def` run after the stage `after`, reading the dataset `input` and
   writing the dataset `output`. Nil means none."
  [stage-def after input output]
  (assoc stage-def
         :stage/dependencies    (if after [(:stage/id after)] [])
         :stage/input-datasets  (if input [input] [])
         :stage/output-datasets (if output [output] [])))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} run-stage
  "Run a `family` stage on `records` under the declared `record-id`.
   Returns [result published-ids]."
  [family config record-id records]
  (let [published (atom [])
        result    (runner/execute-stage (stage family config)
                                        {:conn/sink (sink published)}
                                        {:pipeline/record-id record-id}
                                        {:datasets {"upstream" records} :records records})]
    [result @published]))

(defn- ^{:stratum 1} run-pipeline
  "Run ingest → validate → publish on the `records` a source gives, in a
   pipeline that declares `record-id` and publishes what its rules let
   through. Returns [pipeline-run published-ids]."
  [record-id records]
  (let [published         (atom [])
        [extracted valid] [(random-uuid) (random-uuid)]
        ingest            (wired (assoc (stage :ingest {}) :stage/connector-ref :conn/source) nil nil extracted)
        validate          (wired (dissoc (stage :validate {:stage/quality-pack quality-pack}) :stage/connector-ref)
                                 ingest extracted valid)
        result            (runner/execute-pipeline
                           {:pipeline/id              (random-uuid)
                            :pipeline/name            "Named records"
                            :pipeline/version         "1.0.0"
                            :pipeline/mode            :full-refresh
                            :pipeline/record-id       record-id
                            :pipeline/publication     :allow-partial
                            :pipeline/stages          [ingest validate (wired (stage :publish {}) validate valid nil)]
                            :pipeline/input-datasets  []
                            :pipeline/output-datasets []}
                           {:conn/source (source records) :conn/sink (sink published)}
                           {})]
    [(:pipeline-run result) @published]))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-pipeline-hands-its-record-id-to-its-stages
  (testing "ingest → validate → publish under :id → the rejection and the sink use the records' own ids"
    (let [[run published] (run-pipeline :id [{:id "a" :ok? true} {:id "b" :ok? false} {:id "c" :ok? true}])
          [_ validate publish] (:pipeline-run/stage-runs run)]
      (is (= :partial (:pipeline-run/status run)))
      (is (= [{:record/id "b" :rule/ids [:must-be-ok]}] (:quality/rejections validate)))
      (is (= [["a" "c"]] published))
      (is (= ["a" "c"] (map :record/id (:publish/deliveries publish))))))
  (testing "an ingested record without its id → the ingest stage fails and nothing is published"
    (let [[run published] (run-pipeline :id [{:id "a" :ok? true} {:ok? true}])]
      (is (= :failed (:pipeline-run/status run)))
      (is (= :record-identity (:error-kind (first (:pipeline-run/stage-runs run)))))
      (is (= [] published)))))

(deftest ^{:stratum 2} test-records-are-named-by-the-declared-fields
  (doseq [[description record-id expected]
          [["one field" :id ["7" "8"]]
           ["two fields" [:series :date] ["GDP/2026-01" "GDP/2026-02"]]
           ["nothing declared, so by position" nil ["0" "1"]]]]
    (testing (str "a record id of " description " → the sink gets those ids")
      (let [records [{:id 7 :series "GDP" :date "2026-01"} {:id 8 :series "GDP" :date "2026-02"}]]
        (is (= [expected] (second (run-stage :publish {} record-id records))))))))

(deftest ^{:stratum 2} test-joined-values-are-told-apart
  (testing "values that hold the separator, or what it is escaped to → each record keeps an id of its own"
    (let [records [{:a "x/y" :b "z"} {:a "x" :b "y/z"} {:a "x%2Fy" :b "z"}]
          [result published] (run-stage :publish {} [:a :b] records)]
      (is (= :completed (:status result)))
      (is (= [["x%2Fy/z" "x/y%2Fz" "x%252Fy/z"]] published))))
  (testing "one field → its value as it is"
    (is (= [["x/y%"]] (second (run-stage :publish {} :a [{:a "x/y%"}]))))))

(deftest ^{:stratum 2} test-a-publish-stage-names-every-record-before-its-sink-sees-any
  (doseq [[description records repeated]
          [["one record without an id" [{:id "a"} {:title "no id"}] nil]
           ["one record with a blank id" [{:id "a"} {:id " "}] nil]
           ["two records with one id" [{:id "a"} {:id "b"} {:id "a"}] ["a"]]]]
    (testing (str "given " description " → the stage fails and nothing is published")
      (let [[result published] (run-stage :publish {} :id records)]
        (is (= :failed (:status result)))
        (is (= :record-identity (:error-kind result)))
        (is (= repeated (:record/repeated-ids result)))
        (is (= [] published))))))

(deftest ^{:stratum 2} test-rejected-records-are-named
  (testing "a quality rule keeps out one record → it is listed by its id with the rule"
    (let [[result _] (run-stage :validate {:stage/quality-pack quality-pack} :id
                                [{:id "a" :ok? true} {:id "b" :ok? false}])]
      (is (= [{:id "a" :ok? true}] (:records result)))
      (is (= [{:record/id "b" :rule/ids [:must-be-ok]}] (:quality/rejections result)))
      (is (= 1 (get-in result [:stage/outcome :stage.outcome/rejected])))))
  (testing "two records with one id → the stage fails instead of saying one of them was rejected"
    (let [[result _] (run-stage :validate {:stage/quality-pack quality-pack} :id
                                [{:id "a" :ok? true} {:id "a" :ok? false}])]
      (is (= :record-identity (:error-kind result))))))

(deftest ^{:stratum 2} test-a-stage-may-not-produce-a-record-without-an-id
  (testing "a pass-through stage given a record without its id → it fails and hands nothing on"
    (let [[result _] (run-stage :normalize {:stage/pass-through? true} :id [{:id "a"} {:title "no id"}])]
      (is (= :failed (:status result)))
      (is (= :record-identity (:error-kind result)))
      (is (nil? (:records result)))))
  (testing "two records with one id → allowed, since a later stage may merge them"
    (let [[result _] (run-stage :normalize {:stage/pass-through? true} :id [{:id "a"} {:id "a"}])]
      (is (= :completed (:status result))))))

(comment
  (run-pipeline :id [{:id "a" :ok? true}]))
