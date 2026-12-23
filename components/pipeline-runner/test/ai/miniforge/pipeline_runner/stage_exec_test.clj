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
            [ai.miniforge.data-quality.interface :as dq]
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

(def ^{:stratum 0} pass-through
  {:stage/pass-through? true})

(def ^{:stratum 0} running
  {:cancelled? (constantly false)})

(def ^{:stratum 0} cancelled
  {:cancelled? (constantly true)})

(defn- ^{:stratum 0} ok-check
  "Passes a record whose :ok? is true."
  [record]
  {:valid?  (:ok? record)
   :message "record is not ok"})

(defn- ^{:stratum 0} throwing-check [_record]
  (throw (IllegalStateException. "rule broke")))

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
    (publish [_ _handle _schema-name _batch opts]
      (swap! calls conj :publish)
      (conn/acknowledge-all (:publish/record-ids opts)))))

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

(defn- ^{:stratum 0} pipeline
  "A pipeline of `stages` with the fields validation requires."
  [stages]
  (let [id  (random-uuid)
        now (java.time.Instant/now)]
    {:pipeline/id              id
     :pipeline/name            "Stage outcomes"
     :pipeline/version         "1.0.0"
     :pipeline/stages          stages
     :pipeline/mode            :full-refresh
     :pipeline/input-datasets  []
     :pipeline/output-datasets []
     :pipeline/created-at      now
     :pipeline/updated-at      now}))

(defn- ^{:stratum 0} refuse-not-ok
  "A per-record transform step that throws on a record that is not ok."
  [record]
  (if (:ok? record)
    record
    (throw (ex-info "record is not ok" {:record record}))))

(defn- ^{:stratum 0} record-call
  "A transform that notes each call in `calls` and returns its records."
  [calls records _config]
  (swap! calls conj :transform)
  records)

(defn- ^{:stratum 0} outcome-kind [result]
  (get-in result [:stage/outcome :stage.outcome/kind]))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} extracts []
  {:records records})

(defn- ^{:stratum 1} extract-and-cancel
  "Extract the records, then set `flag` so later stages see a cancel."
  [flag]
  (reset! flag true)
  {:records records})

(def ^{:stratum 1} rejecting-rule
  (dq/custom-rule :ok ok-check))

(def ^{:stratum 1} warning-rule
  (dq/custom-rule :ok ok-check :severity :warning))

(def ^{:stratum 1} throwing-rule
  (dq/custom-rule :throws throwing-check))

(defn- ^{:stratum 1} ingest
  "Run an ingest stage whose connector logs to `calls` and answers extract
   with `extract-fn`."
  [calls extract-fn context]
  (let [connector-ref (random-uuid)
        ingest-def    (assoc (stage :ingest {}) :stage/connector-ref connector-ref)
        connectors    {connector-ref (source calls extract-fn)}]
    (runner/execute-stage ingest-def connectors context (inputs-of []))))

(defn- ^{:stratum 1} validate
  "Run a validate stage holding `rule` over `batch`."
  [rule batch]
  (let [quality-pack {:pack/id    :pack
                      :pack/rules [rule]}
        validate-def (stage :validate {:stage/quality-pack quality-pack})]
    (runner/execute-stage validate-def {} {} (inputs-of batch))))

(defn- ^{:stratum 1} two-stage-run
  "Run ingest then a pass-through normalize through the local scheduler."
  [calls extract-fn context]
  (let [connector-ref (random-uuid)
        raw           [(random-uuid)]
        clean         [(random-uuid)]
        ingest-def    (assoc (stage :ingest {})
                             :stage/connector-ref connector-ref
                             :stage/output-datasets raw)
        dependencies  [(:stage/id ingest-def)]
        normalize-def (assoc (stage :normalize pass-through)
                             :stage/dependencies dependencies
                             :stage/input-datasets raw
                             :stage/output-datasets clean)
        connectors    {connector-ref (source calls extract-fn)}]
    (runner/execute-pipeline (pipeline [ingest-def normalize-def]) connectors context)))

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

(defn- ^{:stratum 1} lazy-refusing-extract
  "An extract answer whose records are lazy and throw when read."
  []
  {:records (map refuse-not-ok records)})

(defn- ^{:stratum 1} lazy-refusing-transform
  "A transform whose records are lazy: refusal happens when they are read."
  [records _config]
  (map refuse-not-ok records))

(deftest ^{:stratum 1} test-an-unknown-family-fails-before-dispatch
  (testing "given a stage whose family is missing or not a stage family → a permanent failure, and its transform never runs"
    (doseq [family [:no-such-family nil]]
      (let [calls     (atom [])
            stage-def (assoc (stage :transform {:stage/transform {:transform/type :record-call}})
                             :stage/family family)
            context   {:transforms {:record-call (partial record-call calls)}}
            result    (runner/execute-stage stage-def {} context (inputs-of records))]
        (is (= :permanent-failure (outcome-kind result)) (pr-str family))
        (is (empty? @calls) (pr-str family))))
    (let [stage-def (assoc (stage :transform pass-through) :stage/family :no-such-family)
          result    (runner/execute-stage stage-def {} {} (inputs-of records))]
      (is (= :permanent-failure (outcome-kind result))))))

(deftest ^{:stratum 1} test-a-transform-whose-assert-fails-fails-its-stage
  (doseq [[label transform-fn]
          [["directly" (fn [_records _config] (assert false "no records"))]
           ["in its lazy records" (fn [records _config] (map (fn [_] (assert false "late")) records))]]]
    (testing (str "given a transform whose assert fails " label " → the stage fails as permanent, nothing throws")
      (let [transform-def (stage :transform {:stage/transform {:transform/type :asserting}})
            context       {:transforms {:asserting transform-fn}}
            result        (runner/execute-stage transform-def {} context (inputs-of records))]
        (is (= :failed (:status result)))
        (is (= :permanent-failure (outcome-kind result)))
        (is (= "java.lang.AssertionError" (:error-type result)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-failures-are-classified
  (testing "given a connector failure → transient only when its category says a retry may succeed"
    (doseq [[description extract-fn kind]
            [["an unavailable answer" answers-unavailable :transient-failure]
             ["an incorrect answer" answers-incorrect :permanent-failure]
             ["a thrown timeout anomaly" throws-timeout :transient-failure]
             ["a thrown plain exception" throws-plain :permanent-failure]
             ["lazy records that throw when read" lazy-refusing-extract :permanent-failure]]]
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

(deftest ^{:stratum 2} test-rejected-records-are-counted
  (testing "given an error rule that rejects one record → succeeded, the rejection counted"
    (let [outcome    (:stage/outcome (validate rejecting-rule records))
          [artifact] (:stage.outcome/artifacts outcome)
          rejected   (count (remove :ok? records))]
      (is (= :succeeded (:stage.outcome/kind outcome)))
      (is (= rejected (:stage.outcome/rejected outcome)))
      (is (= (- (count records) rejected) (:artifact/count artifact))))))

(deftest ^{:stratum 2} test-a-failed-spawn-keeps-the-rejected-count
  (testing "given a rule that rejects one record, and a spawn fn that throws → the stage fails with one rejection"
    (let [validate-def (stage :validate {:stage/quality-pack {:pack/id :pack :pack/rules [rejecting-rule]}
                                         :stage/spawn-fn     :notes})
          throws       (fn [_ _] (throw (ex-info "no notes" {})))
          result       (runner/execute-stage validate-def {} {:spawn-fns {:notes throws}} (inputs-of records))]
      (is (= :permanent-failure (outcome-kind result)))
      (is (= (count (remove :ok? records)) (get-in result [:stage/outcome :stage.outcome/rejected]))))))

(deftest ^{:stratum 2} test-warnings-are-not-rejections
  (testing "given a warning rule that flags one record → nothing rejected, every record kept"
    (let [outcome    (:stage/outcome (validate warning-rule records))
          [artifact] (:stage.outcome/artifacts outcome)]
      (is (zero? (:stage.outcome/rejected outcome)))
      (is (= (count records) (:artifact/count artifact))))))

(deftest ^{:stratum 2} test-a-throwing-rule-is-a-permanent-failure
  (testing "given a rule that throws → a permanent execution failure, not a rejection"
    (let [result (validate throwing-rule records)]
      (is (= :permanent-failure (outcome-kind result)))
      (is (zero? (get-in result [:stage/outcome :stage.outcome/rejected]))))))

(deftest ^{:stratum 2} test-stage-runs-carry-outcomes
  (testing "given a two-stage run → each stage run carries its outcome"
    (let [result     (two-stage-run (atom []) extracts {})
          stage-runs (get-in result [:pipeline-run :pipeline-run/stage-runs])]
      (is (:success? result))
      (is (= :completed (get-in result [:pipeline-run :pipeline-run/status])))
      (is (= [:succeeded :succeeded] (mapv outcome-kind stage-runs))))))

(deftest ^{:stratum 2} test-a-cancelled-stage-halts-the-run
  (testing "given a run whose context cancels → the first stage is cancelled, the rest skipped"
    (let [calls      (atom [])
          result     (two-stage-run calls extracts cancelled)
          stage-runs (get-in result [:pipeline-run :pipeline-run/stage-runs])]
      (is (not (:success? result)))
      (is (= :cancelled (get-in result [:pipeline-run :pipeline-run/status])))
      (is (= [:cancelled] (mapv outcome-kind stage-runs)))
      (is (empty? @calls)))))

(deftest ^{:stratum 2} test-a-cancel-mid-run-keeps-finished-stages
  (testing "given a cancel during the first stage → it succeeds, the next is cancelled, the run ends cancelled"
    (let [flag       (atom false)
          context    {:cancelled? (partial deref flag)}
          result     (two-stage-run (atom []) (partial extract-and-cancel flag) context)
          stage-runs (get-in result [:pipeline-run :pipeline-run/stage-runs])]
      (is (= :cancelled (get-in result [:pipeline-run :pipeline-run/status])))
      (is (= [:succeeded :cancelled] (mapv outcome-kind stage-runs)))
      (is (= (:error-message (second stage-runs)) (:error result))))))

(deftest ^{:stratum 2} test-a-lazy-transform-that-throws-fails-its-stage
  (testing "given a transform whose lazy records throw when read → the stage fails as permanent, nothing throws"
    (let [transform-def (stage :transform {:stage/transform {:transform/type :lazy-refusing}})
          context       {:transforms {:lazy-refusing lazy-refusing-transform}}
          result        (runner/execute-stage transform-def {} context (inputs-of records))]
      (is (= :failed (:status result)))
      (is (= :permanent-failure (outcome-kind result))))))
