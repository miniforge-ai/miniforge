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
(ns ai.miniforge.job-service.execution-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-runner.interface.protocol :as runner]
   [ai.miniforge.job-service.fixtures :as fixtures]
   [ai.miniforge.job-service.interface :as service]
   [ai.miniforge.job-store.interface :as store]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} material (fixtures/as "alice"))

(def ^{:stratum 0} key-for-test "launch-key")

(defn- ^{:stratum 0} queued-answer [launch]
  {:job-runner/run-id (:launch/run-id launch)})

(defn- ^{:stratum 0} execution-states [store run-id]
  (into [] (comp (filter #(= :execution (:event/dimension %))) (map :event/to))
        (:job-store/events (store/run-history store run-id))))

(deftest ^{:stratum 0} test-legacy-admission-without-a-request-is-not-recovered
  (let [store (store/memory-store)
        run-id (random-uuid)
        scope [(str (fixtures/id "tenant-a")) (str (fixtures/id "alice"))]
        _ (store/create-run! store {:submission/scope scope
                                    :submission/idempotency-key "legacy"
                                    :submission/request-digest (apply str (repeat 64 "a"))
                                    :submission/admission {:run/id run-id :run/created-at fixtures/t0
                                                           :run/workflow {:id "implement" :version "1.0.0"}
                                                           :run/policy-revision "legacy-policy"}})
        calls (atom [])
        svc (service/service (fixtures/ports {:store store :runner (fixtures/recording-runner #(swap! calls conj %))}))]
    (is (= [{:recovery/run-id run-id :recovery/result :missing-request}]
           (service/recover-admitted! svc scope #(swap! calls conj %))))
    (is (empty? @calls))
    (is (= :admitted (get-in (store/read-run store run-id) [:job-store/run :run/dimensions :execution :state])))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} capture-launch [store failures queued]
  (service/service
   (fixtures/ports {:store store :execution-log #(swap! failures conj %)
                    :runner (fixtures/recording-runner
                             #(do (reset! queued %) (queued-answer %)))})))

(defn- ^{:stratum 1} submit [service input]
  (service/submit! service material key-for-test (fixtures/body input)))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-submit-launches-only-the-winning-admission
  (testing "given a submit, replay and conflict → only the winning request is queued after it is saved"
    (let [store (store/memory-store)
          queued (atom [])
          runner (fixtures/recording-runner
                  (fn [launch]
                    (swap! queued conj [launch (store/read-run store (:launch/run-id launch))])
                    (queued-answer launch)))
          service (service/service (fixtures/ports {:store store :runner runner}))
          first-answer (submit service "initial")
          replay (submit service "initial")
          conflict (submit service "changed")
          [[launch saved]] @queued
          run-id (:launch/run-id launch)]
      (is (= 1 (count @queued)))
      (is (= [run-id run-id] (mapv #(get-in % [:job-service/job :run-id]) [first-answer replay])))
      (is (= [true false] (mapv :job-service/created? [first-answer replay])))
      (is (= :anomalies.job-service/key-conflict (anomaly/subtype conflict)))
      (is (= {"task" "initial"} (:launch/inputs launch) (get-in saved [:job-store/request :inputs])))
      (is (= 0 (get-in saved [:job-store/run :run/revision])))
      (is (true? ((:launch/claim! launch))))
      ((:launch/finish! launch) :completed)
      (is (= [:running :completed] (execution-states store run-id))))))

(deftest ^{:stratum 2} test-claim-is-fenced-by-admission-revision
  (testing "given a run already claimed by another worker → the stale launch cannot finish it"
    (let [store (store/memory-store)
          captured (atom nil)
          runner (fixtures/recording-runner #(do (reset! captured %) (queued-answer %)))
          service (service/service (fixtures/ports {:store store :runner runner}))
          run-id (get-in (submit service "initial") [:job-service/job :run-id])
          launch @captured]
      (store/append-event! store run-id 0 {:event/dimension :execution :event/to :running :event/at fixtures/t0})
      (is (= :anomalies.job-store/stale-revision (anomaly/subtype ((:launch/claim! launch)))))
      (is (nil? ((:launch/finish! launch) :failed)))
      (is (= [:running] (execution-states store run-id))))))

(deftest ^{:stratum 2} test-enqueue-refusal-keeps-the-durable-admission
  (testing "given a full runner after admission → the run remains available for recovery"
    (let [store (store/memory-store)
          failures (atom [])
          refusing (fixtures/recording-runner
                    (fn [_] (anomaly/sub-anomaly :unavailable :anomalies.job-runner/queue-full "full" {})))
          service (service/service (fixtures/ports {:store store :runner refusing
                                                    :execution-log #(swap! failures conj %)}))
          run-id (get-in (submit service "initial") [:job-service/job :run-id])]
      (is (= run-id (get-in (submit service "initial") [:job-service/job :run-id])))
      (is (= run-id (:run-id (service/inspect service material run-id))))
      (is (= [] (execution-states store run-id)))
      (is (= [{:execution/run-id run-id :execution/stage :enqueue :execution/failure :anomalies.job-runner/queue-full}]
             @failures)))))

(deftest ^{:stratum 2} test-finish-retries-past-a-concurrent-domain-event
  (testing "given a domain write racing the outcome → the still-current attempt finishes"
    (let [raced? (atom false)
          failures (atom [])
          queued (atom nil)
          store (fixtures/append-adapter
                 (store/memory-store)
                 (fn [inner run-id revision event]
                   (when (and (= :completed (:event/to event)) (compare-and-set! raced? false true))
                     (store/append-event! inner run-id revision (second fixtures/walk)))
                   (store/append-event! inner run-id revision event)))
          svc (capture-launch store failures queued)
          run-id (get-in (submit svc "initial") [:job-service/job :run-id])]
      (is (true? ((:launch/claim! @queued))))
      ((:launch/finish! @queued) :completed)
      (is @raced?)
      (is (= [:running :completed] (execution-states store run-id)))
      (is (= :candidate (get-in (store/read-run store run-id) [:job-store/run :run/dimensions :domain :state])))
      (is (empty? @failures)))))

(deftest ^{:stratum 2} test-finish-write-failure-is-reported
  (testing "given a store that accepts the claim and refuses the finish → the durable state and failure remain visible"
    (let [failures (atom [])
          queued (atom nil)
          store (fixtures/append-adapter
                 (store/memory-store)
                 (fn [inner run-id revision event]
                   (if (= :running (:event/to event))
                     (store/append-event! inner run-id revision event)
                     fixtures/down)))
          svc (capture-launch store failures queued)
          run-id (get-in (submit svc "initial") [:job-service/job :run-id])]
      (is (true? ((:launch/claim! @queued))))
      ((:launch/finish! @queued) :failed)
      (is (= [:running] (execution-states store run-id)))
      (is (= [{:execution/run-id run-id :execution/stage :finish
               :execution/failure :anomalies.job-store/store-unavailable}]
             @failures)))))

(deftest ^{:stratum 2} test-recover-admitted-rechecks-scope-and-authority
  (testing "given a stored admission and a replacement service → only confirmed recovery queues it"
    (let [store (store/memory-store)
          refusing (fixtures/recording-runner (constantly fixtures/down))
          initial (service/service (fixtures/ports {:store store :runner refusing}))
          run-id (get-in (submit initial "original") [:job-service/job :run-id])
          {scope :job-store/scope run :job-store/run} (store/read-run store run-id)
          launches (atom [])
          recovered (service/service
                     (fixtures/ports {:store store :runner
                                      (fixtures/recording-runner
                                       #(do (swap! launches conj %) (queued-answer %)))}))
          authorized (atom [])
          approve! (fn [context] (swap! authorized conj context) true)]
      (is (= [] (service/recover-admitted! recovered [(str (fixtures/id "tenant-b"))] approve!)))
      (is (empty? @authorized))
      (is (= [{:recovery/run-id run-id :recovery/result :unconfirmed-authorization}]
             (service/recover-admitted! recovered scope (constantly {:allowed? true}))))
      (is (empty? @launches))
      (is (= [{:recovery/run-id run-id :recovery/result {:job-runner/run-id run-id}}]
             (service/recover-admitted! recovered scope approve!)))
      (is (= [{:recovery/run-id run-id :recovery/scope scope :recovery/workflow (:run/workflow run)
               :recovery/policy-revision (:run/policy-revision run)}]
             @authorized))
      (is (= {"task" "original"} (:launch/inputs (first @launches))))
      (is (true? ((:launch/claim! (first @launches)))))
      (is (= [] (service/recover-admitted! recovered scope approve!)))
      (is (= 1 (count @launches))))))

(deftest ^{:stratum 2} test-recovery-identifies-failed-admissions
  (let [store (store/memory-store)
        calls (atom [])
        runner (fixtures/recording-runner #(swap! calls conj %))
        svc (service/service (fixtures/ports {:store store :runner runner}))
        run-id (get-in (submit svc "original") [:job-service/job :run-id])
        {scope :job-store/scope :as stored} (store/read-run store run-id)
        approve! (fn [context] (swap! calls conj context) true)]
    (reset! calls [])
    (doseq [[answer subtype] [[(assoc stored :job-store/scope ["wrong-tenant"])
                               :anomalies.job-service/recovery-scope-mismatch]
                              [fixtures/down :anomalies.job-store/store-unavailable]]]
      (with-redefs [store/read-run (constantly answer)]
        (let [[failure] (service/recover-admitted! svc scope approve!)]
          (is (= run-id (:recovery/run-id failure)))
          (is (= subtype (anomaly/subtype (:recovery/result failure)))))))
    (let [[failure] (service/recover-admitted! svc scope (constantly fixtures/down))]
      (is (= run-id (:recovery/run-id failure)))
      (is (= fixtures/down (:recovery/result failure))))
    (is (empty? @calls))))

(deftest ^{:stratum 2} test-overlapping-recoveries-have-one-execution-claim
  (let [store (store/memory-store)
        launches (atom [])
        refusing (fixtures/recording-runner (constantly fixtures/down))
        initial (service/service (fixtures/ports {:store store :runner refusing}))
        replace-service (fn [] (service/service
                                (fixtures/ports {:store store :runner
                                                 (fixtures/recording-runner
                                                  #(do (swap! launches conj %) (queued-answer %)))})))
        run-id (get-in (submit initial "initial") [:job-service/job :run-id])
        scope (:job-store/scope (store/read-run store run-id))]
    (doseq [svc [(replace-service) (replace-service)]]
      (service/recover-admitted! svc scope (constantly true)))
    (let [[winner loser] @launches]
      (is (= 2 (count @launches)))
      (is (true? ((:launch/claim! winner))))
      (is (= :anomalies.job-store/stale-revision (anomaly/subtype ((:launch/claim! loser)))))
      (is (nil? ((:launch/finish! loser) :failed)))
      (is (= [:running] (execution-states store run-id)))
      ((:launch/finish! winner) :completed)
      (is (= [:running :completed] (execution-states store run-id)))
      (is (= 1 (get-in (store/read-run store run-id) [:job-store/run :run/attempt]))))))

(deftest ^{:stratum 2} test-unconfirmed-readiness-blocks-new-admissions-and-queued-claims
  (doseq [probe [:store-write-ready? :ownership-ready?]
          state [false :unknown]]
    (let [store (store/memory-store)
          queued (atom nil)
          ready (atom true)
          svc (service/service
               (fixtures/ports {:store store probe #(deref ready)
                                :runner (fixtures/recording-runner
                                         #(do (reset! queued %) (queued-answer %)))}))
          run-id (get-in (submit svc "initial") [:job-service/job :run-id])
          scope (:job-store/scope (store/read-run store run-id))]
      (reset! ready state)
      (is (= {:readiness/write? false} (service/readiness svc)))
      (is (= :anomalies.job-service/not-write-ready
             (anomaly/subtype (service/submit! svc material "other-key" (fixtures/body "initial")))))
      (is (= :anomalies.job-service/not-write-ready (anomaly/subtype ((:launch/claim! @queued)))))
      (is (= :admitted (get-in (service/inspect svc material run-id) [:execution :state])))
      (is (= [] (execution-states store run-id)))
      (is (= [run-id] (mapv :run/id (store/list-runs store scope))))
      (reset! ready true)
      (is (= {:readiness/write? true} (service/readiness svc)))
      (is (true? ((:launch/claim! @queued)))))))

(deftest ^{:stratum 2} test-runner-store-outage-blocks-admissions-and-claims
  (let [backing (store/memory-store)
        queued (atom nil)
        available? (atom true)
        adapter (reify runner/JobRunner
                  (start! [_ launch] (reset! queued launch) (queued-answer launch))
                  (shutdown! [_] {:job-runner/dropped #{} :job-runner/unfinished #{}})
                  runner/WriteReadiness
                  (write-ready? [_] @available?))
        svc (service/service (fixtures/ports {:store backing :runner adapter}))
        run-id (get-in (submit svc "initial") [:job-service/job :run-id])]
    (reset! available? false)
    (is (= {:readiness/write? false} (service/readiness svc)))
    (is (= :anomalies.job-service/not-write-ready
           (anomaly/subtype (service/submit! svc material "other-key" (fixtures/body "initial")))))
    (is (= :anomalies.job-service/not-write-ready (anomaly/subtype ((:launch/claim! @queued)))))
    (is (= :admitted (get-in (service/inspect svc material run-id) [:execution :state])))
    (reset! available? true)
    (is (= {:readiness/write? true} (service/readiness svc)))
    (is (true? ((:launch/claim! @queued))))))

(deftest ^{:stratum 2} test-recovery-can-recheck-a-single-exact-candidate
  (let [ledger (store/memory-store)
        refused (fixtures/recording-runner (constantly fixtures/down))
        ready (fixtures/recording-runner queued-answer)
        initial (service/service (fixtures/ports {:store ledger :runner refused}))
        restored (service/service (fixtures/ports {:store ledger :runner ready}))
        run-id (get-in (submit initial "pending") [:job-service/job :run-id])
        scope (:job-store/scope (store/read-run ledger run-id))
        checked (atom [])
        confirm! (fn [context] (swap! checked conj context) true)]
    (with-redefs [store/list-runs (fn [& _] (throw (ex-info "Unexpected scope scan" {})))]
      (is (= :anomalies.job-service/recovery-scope-mismatch
             (anomaly/subtype (:recovery/result (service/recover-admitted-run! restored (pop scope) run-id confirm!)))))
      (is (empty? @checked))
      (is (= {:recovery/run-id run-id :recovery/result {:job-runner/run-id run-id}}
             (service/recover-admitted-run! restored scope run-id confirm!)))
      (is (= [scope] (mapv :recovery/scope @checked))))))

(deftest ^{:stratum 2} test-deployment-write-fence-leaves-committed-admissions-readable
  (let [ledger (store/memory-store)
        allowed? (atom true)
        launch (atom nil)
        gate (fn [commit! refused] (if @allowed? (commit!) refused))
        runner (fixtures/recording-runner (fn [request] (reset! launch request) (queued-answer request)))
        svc (service/service (fixtures/ports {:store ledger :runner runner :write-fence! gate}))
        run-id (get-in (submit svc "initial") [:job-service/job :run-id])]
    (is (uuid? run-id))
    (reset! allowed? false)
    (is (= :anomalies.job-service/not-write-ready
           (anomaly/subtype (service/submit! svc material "other-key" (fixtures/body "next")))))
    (is (= :anomalies.job-service/not-write-ready (anomaly/subtype ((:launch/claim! @launch)))))
    (is (= :admitted (get-in (service/inspect svc material run-id) [:execution :state])))
    (is (empty? (execution-states ledger run-id)))))

(deftest ^{:stratum 2} test-running-recovery-keeps-the-original-attempt-and-reauthorizes
  (let [ledger (store/memory-store)
        initial-launch (atom nil)
        recovered-launch (atom nil)
        allowed? (atom true)
        adapter (reify runner/JobRunner
                  (start! [_ launch] (reset! initial-launch launch) (queued-answer launch))
                  (shutdown! [_] {:job-runner/dropped #{} :job-runner/unfinished #{}})
                  runner/RunningRecovery
                  (recover! [_ launch] (reset! recovered-launch launch) (queued-answer launch)))
        svc (service/service (fixtures/ports {:store ledger :runner adapter}))
        id (get-in (submit svc "recover") [:job-service/job :run-id])
        scope (:job-store/scope (store/read-run ledger id))
        authorize! (fn [_] @allowed?)]
    (is (= :not-running (:recovery/result (service/recover-running-run! svc scope id authorize!))))
    (is (= 1 (:launch/attempt @initial-launch)))
    (is (true? ((:launch/claim! @initial-launch))))
    (is (= :anomalies.job-service/recovery-scope-mismatch
           (anomaly/subtype (:recovery/result (service/recover-running-run! svc (pop scope) id authorize!)))))
    (is (= {:job-runner/run-id id} (:recovery/result (service/recover-running-run! svc scope id authorize!))))
    (is (= 1 (:launch/recovery-attempt @recovered-launch)))
    (reset! allowed? false)
    (is (not (true? ((:launch/claim! @recovered-launch)))))
    (is (nil? ((:launch/finish! @recovered-launch) :failed)))
    (is (= [:running] (execution-states ledger id)))
    (reset! allowed? true)
    (is (true? ((:launch/claim! @recovered-launch))))
    ((:launch/finish! @recovered-launch) :completed)
    (is (= [:running :completed] (execution-states ledger id)))
    (is (= 1 (get-in (store/read-run ledger id) [:job-store/run :run/attempt])))
    (is (= :not-running (:recovery/result (service/recover-running-run! svc scope id authorize!))))))

(comment
  (test-submit-launches-only-the-winning-admission))
