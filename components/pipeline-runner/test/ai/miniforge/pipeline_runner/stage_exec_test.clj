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
(ns ai.miniforge.pipeline-runner.stage-exec-test
  (:require [clojure.test :refer [deftest is testing]]
            [ai.miniforge.connector.interface :as conn]
            [ai.miniforge.pipeline-runner.interface :as runner]
            [ai.miniforge.response.interface :as response]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} records
  "Three input records; the middle one fails the ok check."
  [{:id  "a"
    :ok? true}
   {:id  "b"
    :ok? false}
   {:id  "c"
    :ok? true}])

(def ^{:stratum 0} running
  {:cancelled? (constantly false)})

(def ^{:stratum 0} cancelled
  {:cancelled? (constantly true)})

(defn- ^{:stratum 0} answers-unavailable []
  (response/make-anomaly :anomalies/unavailable "source is down"))

(defn- ^{:stratum 0} answers-incorrect []
  (response/make-anomaly :anomalies/incorrect "bad query"))

(defn- ^{:stratum 0} throws-timeout []
  (throw (ex-info "source timed out" {:anomaly/category :anomalies/timeout})))

(defn- ^{:stratum 0} throws-plain []
  (throw (IllegalStateException. "source broke")))

(defn- ^{:stratum 0} source
  "A source connector that logs each connect and extract to `calls` and
   answers extract with `extract-fn`."
  [calls extract-fn]
  (reify
    conn/Connector
    (connect [_ _config _auth]
      (swap! calls conj :connect)
      {:connection/handle :source-handle})
    (close [_ _handle]
      {:connector/status :closed})
    conn/SourceConnector
    (discover [_ _handle _opts]
      {:schemas []})
    (extract [_ _handle _schema-name _opts]
      (swap! calls conj :extract)
      (extract-fn))
    (checkpoint [_ _handle _connector-id _cursor-state]
      {})))

(defn- ^{:stratum 0} sink
  "A sink connector that logs each connect and publish to `calls`."
  [calls]
  (reify
    conn/Connector
    (connect [_ _config _auth]
      (swap! calls conj :connect)
      {:connection/handle :sink-handle})
    (close [_ _handle]
      {:connector/status :closed})
    conn/SinkConnector
    (publish [_ _handle _schema-name batch _opts]
      (swap! calls conj :publish)
      {:publish/records-written (count batch)})))

(defn- ^{:stratum 0} stage
  "A stage of `family` with `config`, shaped as the resolver emits it."
  [family config]
  (let [id         (random-uuid)
        stage-name (name family)]
    {:stage/id              id
     :stage/name            stage-name
     :stage/family          family
     :stage/input-datasets  []
     :stage/output-datasets []
     :stage/dependencies    []
     :stage/config          config}))

(defn- ^{:stratum 0} inputs-of
  "Executor inputs carrying `batch` as one upstream dataset."
  [batch]
  {:datasets {"ingest" batch}
   :records  batch})

(defn- ^{:stratum 0} outcome-kind [result]
  (get-in result [:stage/outcome :stage.outcome/kind]))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} extracts []
  {:records records})

(defn- ^{:stratum 1} ingest
  "Run an ingest stage whose connector logs to `calls` and answers extract
   with `extract-fn`."
  [calls extract-fn context]
  (let [connector-ref (random-uuid)
        ingest-def    (assoc (stage :ingest {}) :stage/connector-ref connector-ref)
        connectors    {connector-ref (source calls extract-fn)}]
    (runner/execute-stage ingest-def connectors context (inputs-of []))))

(deftest ^{:stratum 1} test-a-missing-connector-is-permanent
  (testing "given an ingest stage whose connector is not bound → a permanent failure"
    (let [ingest-def (assoc (stage :ingest {}) :stage/connector-ref (random-uuid))
          result     (runner/execute-stage ingest-def {} {} (inputs-of []))]
      (is (= :permanent-failure (outcome-kind result))))))

(deftest ^{:stratum 1} test-a-publish-stage-references-no-records
  (testing "given a publish stage → succeeded, with no record artifact"
    (let [calls         (atom [])
          connector-ref (random-uuid)
          publish-def   (assoc (stage :publish {}) :stage/connector-ref connector-ref)
          connectors    {connector-ref (sink calls)}
          result        (runner/execute-stage publish-def connectors {} (inputs-of records))]
      (is (= [:connect :publish] @calls))
      (is (= :succeeded (outcome-kind result)))
      (is (empty? (get-in result [:stage/outcome :stage.outcome/artifacts]))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-failures-are-classified
  (testing "given a connector failure → transient only when its category says a retry may succeed"
    (doseq [[description extract-fn kind]
            [["an unavailable answer" answers-unavailable :transient-failure]
             ["an incorrect answer" answers-incorrect :permanent-failure]
             ["a thrown timeout anomaly" throws-timeout :transient-failure]
             ["a thrown plain exception" throws-plain :permanent-failure]]]
      (is (= kind (outcome-kind (ingest (atom []) extract-fn {}))) description))))

(deftest ^{:stratum 2} test-a-cancelled-stage-does-not-start
  (testing "given a context whose :cancelled? fn returns true → cancelled, no connector call"
    (let [calls  (atom [])
          result (ingest calls extracts cancelled)]
      (is (= :cancelled (:status result)))
      (is (= :cancelled (outcome-kind result)))
      (is (empty? @calls)))))

(deftest ^{:stratum 2} test-a-completed-stage-references-its-records
  (testing "given a context that does not cancel → the stage runs and references its records"
    (let [calls      (atom [])
          result     (ingest calls extracts running)
          [artifact] (get-in result [:stage/outcome :stage.outcome/artifacts])]
      (is (= [:connect :extract] @calls))
      (is (= :succeeded (outcome-kind result)))
      (is (= :records (:artifact/kind artifact)))
      (is (= (count records) (:artifact/count artifact)))
      (is (= (:stage/id result) (:artifact/stage-id artifact))))))
