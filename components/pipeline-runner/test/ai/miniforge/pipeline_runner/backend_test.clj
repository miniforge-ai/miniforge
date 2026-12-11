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
(ns ai.miniforge.pipeline-runner.backend-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [ai.miniforge.connector.interface :as conn]
            [ai.miniforge.pipeline-plan.interface :as plan]
            [ai.miniforge.pipeline-runner.interface :as runner]
            [ai.miniforge.pipeline-runner.interface.backend :as backend]
            [ai.miniforge.schema.interface :as schema]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} issues-plan
  "An admitted plan of two ingest stages, the second after the first."
  (plan/admit {:request/key      "backend-test"
               :request/pipeline {:pipeline/name   "Issues"
                                  :pipeline/stages [{:stage/name   "Issues"
                                                     :stage/family :ingest}
                                                    {:stage/name         "More issues"
                                                     :stage/family       :ingest
                                                     :stage/dependencies ["Issues"]}]}}
              nil))

(defn- ^{:stratum 0} gated-source
  "A source whose extract delivers `started`, then waits for `release`
   before it answers one issue."
  [started release]
  (reify
    conn/Connector
    (connect [_ _config _auth]
      {:connection/handle :issues-handle})
    (close [_ _handle]
      {:connector/status :closed})
    conn/SourceConnector
    (discover [_ _handle _opts]
      {:schemas []})
    (extract [_ _handle _schema-name _opts]
      (deliver started true)
      (deref release 10000 nil)
      {:records [{:iid 1}]})
    (checkpoint [_ _handle _connector-id _cursor-state]
      {})))

(defn- ^{:stratum 0} bind-issues
  "Bind `admitted` as a worker would: each stage an ingest stage over the
   :issues connector, with the plan's ids and dependencies. Notes each
   plan it binds in `bound`."
  [bound admitted]
  (swap! bound conj admitted)
  (schema/success :pipeline
                  {:pipeline/id              (:plan/run-id admitted)
                   :pipeline/name            (get-in admitted [:plan/pipeline :pipeline/name])
                   :pipeline/version         "1.0.0"
                   :pipeline/stages          (mapv (fn [stage]
                                                     {:stage/id              (:stage/id stage)
                                                      :stage/name            (:stage/name stage)
                                                      :stage/family          :ingest
                                                      :stage/connector-ref   :issues
                                                      :stage/input-datasets  []
                                                      :stage/output-datasets [#uuid "9e8d7c6b-5a4f-4e3d-8c2b-1a0f9e8d7c6b"]
                                                      :stage/dependencies    (:stage/dependencies stage)
                                                      :stage/config          {}})
                                                   (:plan/stages admitted))
                   :pipeline/mode            :full-refresh
                   :pipeline/input-datasets  []
                   :pipeline/output-datasets [#uuid "9e8d7c6b-5a4f-4e3d-8c2b-1a0f9e8d7c6b"]}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} local-run
  "A local backend over a gated source, with the atom of plans it bound and
   the source's started and release promises."
  []
  (let [bound   (atom [])
        started (promise)
        release (promise)]
    {:bound   bound
     :started started
     :release release
     :backend (runner/local-backend {:bind       (partial bind-issues bound)
                                     :connectors {:issues (gated-source started release)}
                                     :context    {}})}))

(deftest ^{:stratum 1} test-a-caller-cancel-fn-still-cancels-and-a-nil-one-is-ignored
  (doseq [[label cancelled? expected]
          [["answers true" (constantly true) :cancelled]
           ["is nil" nil :completed]]]
    (testing (str "given a worker context whose :cancelled? " label " → the run ends " expected)
      (let [bound   (atom [])
            release (doto (promise) (deliver true))
            backend (runner/local-backend {:bind       (partial bind-issues bound)
                                           :connectors {:issues (gated-source (promise) release)}
                                           :context    {:cancelled? cancelled?}})
            run-id  (:plan/run-id issues-plan)]
        (backend/submit backend issues-plan)
        (is (= expected (get-in (backend/await-result backend run-id 10000)
                                [:pipeline-run :pipeline-run/status])))))))

(deftest ^{:stratum 1} test-a-plan-that-does-not-bind-fails-its-run
  (doseq [[label bind expected]
          [["returns a failure" (fn [_] (schema/failure :pipeline "no such connector")) "no such connector"]
           ["throws" (fn [_] (throw (IllegalStateException. "bind broke"))) "bind broke"]
           ["fails an assert" (fn [_] (assert false "plan checked")) "plan checked"]
           ["throws an Error that is not an Exception" (fn [_] (throw (Error. "worker broke"))) "ended without a result"]]]
    (testing (str "given a worker whose bind " label " → the run ends :failed with that message")
      (let [backend (runner/local-backend {:bind       bind
                                           :connectors {}
                                           :context    {}})
            run-id  (:plan/run-id issues-plan)]
        (backend/submit backend issues-plan)
        (let [result (backend/await-result backend run-id 10000)]
          (is (false? (:success? result)))
          (is (str/includes? (str (:error result)) expected))
          (is (= :failed (:execution/status (backend/status backend run-id)))))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-submitted-plan-runs-to-its-result
  (let [{:keys [bound release backend]} (local-run)
        run-id (:plan/run-id issues-plan)]
    (deliver release true)
    (testing "given an admitted plan → submit answers with its run id, and the run completes the plan's stages"
      (is (= {:execution/id run-id} (backend/submit backend issues-plan)))
      (let [result (backend/await-result backend run-id 10000)]
        (is (:success? result))
        (is (= (mapv :stage/id (:plan/stages issues-plan))
               (mapv :stage/id (get-in result [:pipeline-run :pipeline-run/stage-runs]))))
        (is (= {:execution/id     run-id
                :execution/status :completed}
               (backend/status backend run-id)))))
    (testing "given the same plan again → the same id, and the plan is not bound or run again"
      (let [rebound (promise)]
        (add-watch bound ::rebound (fn [_ _ _ plans]
                                     (when (< 1 (count plans))
                                       (deliver rebound true))))
        (is (= {:execution/id run-id} (backend/submit backend issues-plan)))
        (is (nil? (deref rebound 500 nil)))
        (is (= 1 (count @bound)))))))

(deftest ^{:stratum 2} test-a-running-plan-reports-its-status-and-stops-when-cancelled
  (let [{:keys [started release backend]} (local-run)
        run-id (:plan/run-id issues-plan)]
    (backend/submit backend issues-plan)
    (deref started 10000 nil)
    (testing "given a run whose first stage is running → it is :executing, and a short await times out"
      (is (= :executing (:execution/status (backend/status backend run-id))))
      (is (= :timeout (:anomaly/type (backend/await-result backend run-id 50)))))
    (testing "given a cancel while the first stage runs → that stage finishes, the next does not start, and the run ends :cancelled"
      (is (= :executing (:execution/status (backend/cancel backend run-id))))
      (deliver release true)
      (let [result (backend/await-result backend run-id 10000)]
        (is (= [:completed :cancelled]
               (mapv :status (get-in result [:pipeline-run :pipeline-run/stage-runs]))))
        (is (= :cancelled (get-in result [:pipeline-run :pipeline-run/status])))
        (is (= :cancelled (:execution/status (backend/status backend run-id))))))))

(deftest ^{:stratum 2} test-unknown-runs-and-unidentified-plans-are-anomalies
  (let [{:keys [backend]} (local-run)
        unknown #uuid "00000000-0000-4000-8000-000000000001"]
    (testing "given a run id the backend was not given → status, await and cancel are :not-found"
      (is (= [:not-found :not-found :not-found]
             (mapv :anomaly/type [(backend/status backend unknown)
                                  (backend/await-result backend unknown 10)
                                  (backend/cancel backend unknown)]))))
    (testing "given a value with no uuid run id → submit is :invalid-input"
      (doseq [value [nil {} {:plan/run-id "not-a-uuid"}]]
        (is (= :invalid-input (:anomaly/type (backend/submit backend value))))))))

(deftest ^{:stratum 2} test-selection-names-a-backend-or-fails
  (let [{:keys [backend]} (local-run)
        backends {:local backend}]
    (testing "given a registered kind → that backend"
      (is (identical? backend (runner/select-backend backends :local))))
    (testing "given a kind not registered, or none → :unsupported naming the kinds there are, never the local backend"
      (doseq [kind [:remote nil]]
        (let [refusal (runner/select-backend backends kind)]
          (is (= :unsupported (:anomaly/type refusal)))
          (is (= [:local] (get-in refusal [:anomaly/data :backend/known]))))))))

(deftest ^{:stratum 2} test-the-recording-backend-sends-plans-over-the-wire-and-logs-each-operation
  (let [{:keys [bound release backend]} (local-run)
        log       (atom [])
        recording (runner/recording-backend backend log)
        run-id    (:plan/run-id issues-plan)]
    (deliver release true)
    (testing "given an admitted plan → the inner backend binds the plan read back from its JSON, and the log holds each operation in order"
      (is (= {:execution/id run-id} (backend/submit recording issues-plan)))
      (is (:success? (backend/await-result recording run-id 10000)))
      (is (= :completed (:execution/status (backend/status recording run-id))))
      (is (= [:submit :await-result :status] (mapv :recorded/op @log)))
      (is (= issues-plan (plan/decode (:recorded/plan (first @log)))))
      (is (= [issues-plan] @bound))
      (is (not (identical? issues-plan (first @bound)))))
    (testing "given a plan altered after admission → refused as :invalid-input, logged with no JSON, and never submitted"
      (let [other-id #uuid "00000000-0000-4000-8000-000000000002"
            altered  (assoc issues-plan :plan/run-id other-id)]
        (is (= :invalid-input (:anomaly/type (backend/submit recording altered))))
        (is (nil? (:recorded/plan (last @log))))
        (is (= :not-found (:anomaly/type (backend/status backend other-id))))))))

(comment
  (backend/submit (:backend (local-run)) issues-plan))
