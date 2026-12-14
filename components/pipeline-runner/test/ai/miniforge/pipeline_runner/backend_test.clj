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

(def ^{:stratum 0} one-stage-plan
  "An admitted plan of one ingest stage."
  (plan/admit {:request/key      "backend-test/one"
               :request/pipeline {:pipeline/name   "Issue"
                                  :pipeline/stages [{:stage/name   "Issues"
                                                     :stage/family :ingest}]}}
              nil))

(def ^{:stratum 0} ^:private hung-ms
  "The longest any wait in these tests may take. A gate or run still
   waiting after this has hung; a passing test returns well within it."
  10000)

(def ^{:stratum 0} ^:private short-await-ms
  "An await short enough to time out while a gated stage still runs, and
   to keep the test under the component-test budget."
  50)

(defn- ^{:stratum 0} run-threads
  "The live threads the local backend started for run `run-id`, which it
   names pipeline-run-<id>."
  [run-id]
  (let [thread-name (str "pipeline-run-" run-id)]
    (filterv #(= thread-name (.getName ^Thread %))
             (keys (Thread/getAllStackTraces)))))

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

(defn- ^{:stratum 1} gated-cancel-check
  "A caller :cancelled? fn that delivers `entered`, waits up to `hung-ms`
   for `proceed`, then answers false: a check still running when a cancel
   arrives."
  [entered proceed]
  (deliver entered true)
  (deref proceed hung-ms nil)
  false)

(defn- ^{:stratum 1} local-run
  "A local backend over a source whose extract delivers `started`, then
   waits up to `hung-ms` for `release` before it answers one issue. Returns
   the backend, the atom of plans it bound, and the two promises.
   `context` is the worker's context, {} when not given."
  ([]
   (local-run {}))
  ([context]
   (let [bound   (atom [])
         started (promise)
         release (promise)
         source  (reify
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
                     (deref release hung-ms nil)
                     {:records [{:iid 1}]})
                   (checkpoint [_ _handle _connector-id _cursor-state]
                     {}))]
     {:bound   bound
      :started started
      :release release
      :backend (runner/local-backend {:bind       (partial bind-issues bound)
                                      :connectors {:issues source}
                                      :context    context})})))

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
        (runner/submit backend issues-plan)
        (let [result (runner/await-result backend run-id hung-ms)]
          (is (false? (:success? result)))
          (is (= run-id (:execution/id result)))
          (is (str/includes? (str (:error result)) expected))
          (is (= :failed (:execution/status (runner/execution-status backend run-id)))))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-submitted-plan-runs-to-its-result
  (let [{:keys [bound started release backend]} (local-run)
        run-id (:plan/run-id issues-plan)]
    (testing "given an admitted plan → submit answers with its run id"
      (is (= {:execution/id run-id} (runner/submit backend issues-plan))))
    (deref started hung-ms nil)
    (testing "given the same plan again while it runs → the same id, and no second run starts or binds"
      (is (= {:execution/id run-id} (runner/submit backend issues-plan)))
      (is (= 1 (count (run-threads run-id))))
      (is (= 1 (count @bound))))
    (deliver release true)
    (testing "given the run released → it completes the plan's stages, and its result names the run"
      (let [result (runner/await-result backend run-id hung-ms)]
        (is (:success? result))
        (is (= run-id (:execution/id result)))
        (is (= (mapv :stage/id (:plan/stages issues-plan))
               (mapv :stage/id (get-in result [:pipeline-run :pipeline-run/stage-runs]))))
        (is (= {:execution/id     run-id
                :execution/status :completed}
               (runner/execution-status backend (:execution/id result))))))))

(deftest ^{:stratum 2} test-a-caller-cancel-fn-still-cancels-and-a-nil-one-is-ignored
  (doseq [[label cancelled? expected]
          [["answers true" (constantly true) :cancelled]
           ["is nil" nil :completed]]]
    (testing (str "given a worker context whose :cancelled? " label " → the run ends " expected)
      (let [{:keys [release backend]} (local-run {:cancelled? cancelled?})
            run-id (:plan/run-id issues-plan)]
        (deliver release true)
        (runner/submit backend issues-plan)
        (is (= expected (get-in (runner/await-result backend run-id hung-ms)
                                [:pipeline-run :pipeline-run/status])))))))

(deftest ^{:stratum 2} test-a-cancel-acknowledged-during-the-callers-check-stops-the-next-stage
  (let [entered (promise)
        proceed (promise)
        {:keys [started release backend]} (local-run {:cancelled? (partial gated-cancel-check entered proceed)})
        run-id  (:plan/run-id issues-plan)]
    (deliver release true)
    (runner/submit backend issues-plan)
    (deref entered hung-ms nil)
    (testing "given a cancel acknowledged while the caller's :cancelled? fn runs, which then answers false → the first stage never starts, and the run ends :cancelled"
      (is (= :executing (:execution/status (runner/cancel-execution backend run-id))))
      (deliver proceed true)
      (let [result (runner/await-result backend run-id hung-ms)]
        (is (= :cancelled (get-in result [:pipeline-run :pipeline-run/status])))
        (is (= :cancelled (:status (first (get-in result [:pipeline-run :pipeline-run/stage-runs])))))
        (is (not (realized? started)))))))

(deftest ^{:stratum 2} test-a-running-plan-reports-its-status-and-stops-when-cancelled
  (let [{:keys [started release backend]} (local-run)
        run-id (:plan/run-id issues-plan)]
    (runner/submit backend issues-plan)
    (deref started hung-ms nil)
    (testing "given a run whose first stage is running → it is :executing, and a short await times out"
      (is (= :executing (:execution/status (runner/execution-status backend run-id))))
      (is (= :timeout (:anomaly/type (runner/await-result backend run-id short-await-ms)))))
    (testing "given a cancel while the first stage runs → that stage finishes, the next does not start, and the run ends :cancelled"
      (is (= :executing (:execution/status (runner/cancel-execution backend run-id))))
      (deliver release true)
      (let [result (runner/await-result backend run-id hung-ms)]
        (is (= [:completed :cancelled]
               (mapv :status (get-in result [:pipeline-run :pipeline-run/stage-runs]))))
        (is (= :cancelled (get-in result [:pipeline-run :pipeline-run/status])))
        (is (= :cancelled (:execution/status (runner/execution-status backend run-id))))))))

(deftest ^{:stratum 2} test-a-cancel-during-the-last-stage-lets-the-run-complete
  (let [{:keys [started release backend]} (local-run)
        run-id (:plan/run-id one-stage-plan)]
    (runner/submit backend one-stage-plan)
    (deref started hung-ms nil)
    (testing "given a cancel while the only stage runs → the stage finishes and the run ends :completed, as its effects did"
      (is (= :executing (:execution/status (runner/cancel-execution backend run-id))))
      (deliver release true)
      (let [result (runner/await-result backend run-id hung-ms)]
        (is (= [:completed] (mapv :status (get-in result [:pipeline-run :pipeline-run/stage-runs]))))
        (is (= :completed (get-in result [:pipeline-run :pipeline-run/status])))
        (is (= :completed (:execution/status (runner/execution-status backend run-id))))))))

(deftest ^{:stratum 2} test-an-interrupted-await-returns-data-and-the-run-goes-on
  (let [{:keys [started release backend]} (local-run)
        log       (atom [])
        recording (runner/recording-backend backend log)
        run-id    (:plan/run-id issues-plan)
        outcome   (promise)
        waiter    (Thread. ^Runnable (fn []
                                       (let [result (runner/await-result recording run-id hung-ms)]
                                         (deliver outcome {:result       result
                                                           :interrupted? (Thread/interrupted)}))))]
    (runner/submit recording issues-plan)
    (deref started hung-ms nil)
    (.start waiter)
    (.interrupt waiter)
    (let [{:keys [result interrupted?]} (deref outcome hung-ms nil)]
      (testing "given a thread awaiting a running run that is interrupted → :unavailable, its interrupt flag set again, and the call logged"
        (is (= :unavailable (:anomaly/type result)))
        (is (true? interrupted?))
        (is (= [:await-result :unavailable]
               ((juxt :recorded/op (comp :anomaly/type :recorded/return)) (last @log)))))
      (testing "given that interrupt → the run goes on and completes"
        (is (= :executing (:execution/status (runner/execution-status backend run-id))))
        (deliver release true)
        (is (:success? (runner/await-result backend run-id hung-ms)))))))

(deftest ^{:stratum 2} test-unknown-runs-and-unidentified-plans-are-anomalies
  (let [{:keys [bound release backend]} (local-run)
        unknown #uuid "00000000-0000-4000-8000-000000000001"]
    (testing "given a run id the backend was not given → status, await and cancel are :not-found"
      (is (= [:not-found :not-found :not-found]
             (mapv :anomaly/type [(runner/execution-status backend unknown)
                                  (runner/await-result backend unknown short-await-ms)
                                  (runner/cancel-execution backend unknown)]))))
    (testing "given a value with no uuid run id, or a plan altered after admission with its ids and hashes kept → submit is :invalid-input, and nothing is bound or run"
      (let [altered (assoc-in issues-plan [:plan/stages 0 :stage/config] {:issues/state "closed"})]
        (doseq [value [nil {} {:plan/run-id "not-a-uuid"} altered]]
          (is (= :invalid-input (:anomaly/type (runner/submit backend value)))))
        (is (= :not-found (:anomaly/type (runner/execution-status backend (:plan/run-id altered)))))
        (is (empty? @bound))))
    (testing "given a known run and a timeout that is not a whole number of milliseconds, 0 or more, that fits a long → await is :invalid-input; a whole one of any integer type waits"
      (deliver release true)
      (runner/submit backend issues-plan)
      (doseq [timeout [nil (str hung-ms) -1 1.5 (inc' Long/MAX_VALUE)]]
        (is (= :invalid-input (:anomaly/type (runner/await-result backend (:plan/run-id issues-plan) timeout)))
            (pr-str timeout)))
      (doseq [timeout [(int hung-ms) (bigint hung-ms)]]
        (is (:success? (runner/await-result backend (:plan/run-id issues-plan) timeout)))))))

(deftest ^{:stratum 2} test-selection-names-a-backend-or-fails
  (let [{:keys [backend]} (local-run)
        backends {:local backend}]
    (testing "given a registered kind → that backend"
      (is (identical? backend (runner/select-backend backends :local))))
    (testing "given a kind not registered, or none → :unsupported naming the kinds there are, never the local backend"
      (doseq [kind [:remote nil]]
        (let [refusal (runner/select-backend backends kind)]
          (is (= :unsupported (:anomaly/type refusal)))
          (is (= [:local] (get-in refusal [:anomaly/data :backend/known]))))))
    (testing "given no kind, and a backend registered under a nil key → still :unsupported"
      (is (= :unsupported (:anomaly/type (runner/select-backend {nil backend} nil)))))))

(deftest ^{:stratum 2} test-the-recording-backend-sends-plans-over-the-wire-and-logs-each-operation
  (let [{:keys [bound release backend]} (local-run)
        log       (atom [])
        recording (runner/recording-backend backend log)
        run-id    (:plan/run-id issues-plan)]
    (deliver release true)
    (testing "given an admitted plan → the inner backend binds the plan read back from its JSON, and the log holds each operation in order"
      (is (= {:execution/id run-id} (runner/submit recording issues-plan)))
      (is (:success? (runner/await-result recording run-id hung-ms)))
      (is (= :completed (:execution/status (runner/execution-status recording run-id))))
      (is (= [:submit :await-result :status] (mapv :recorded/op @log)))
      (is (= issues-plan (plan/decode (:recorded/plan (first @log)))))
      (is (= [issues-plan] @bound))
      (is (not (identical? issues-plan (first @bound)))))
    (testing "given a plan altered after admission → refused as :invalid-input, logged with no JSON, and never submitted"
      (let [other-id #uuid "00000000-0000-4000-8000-000000000002"
            altered  (assoc issues-plan :plan/run-id other-id)]
        (is (= :invalid-input (:anomaly/type (runner/submit recording altered))))
        (is (nil? (:recorded/plan (last @log))))
        (is (= :not-found (:anomaly/type (runner/execution-status backend other-id))))))))

(comment
  (runner/submit (:backend (local-run)) issues-plan))
