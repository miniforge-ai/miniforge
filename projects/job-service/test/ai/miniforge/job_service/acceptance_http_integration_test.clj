;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester (christopher@miniforge.ai)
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
(ns ai.miniforge.job-service.acceptance-http-integration-test
  (:require
   [ai.miniforge.job-contract.interface :as contract]
   [ai.miniforge.job-service.acceptance-http-fixture :as acceptance]
   [ai.miniforge.job-service.http-fixture :as f]
   [ai.miniforge.job-service.interface :as service]
   [ai.miniforge.job-store.interface :as store]
   [clojure.test :refer [deftest is]])
  (:import
   [java.net.http HttpClient]
   [java.nio.file Files]
   [java.nio.file.attribute FileAttribute]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} open-control! [client state port svc jobs]
  (let [send (partial f/send! client port)
        response (send "dave" "/v1/jobs" (f/submit-body "candidate"))
        id (:run-id (contract/read-value contract/Job (:body response)))
        path (str "/v1/jobs/" id)
        controls (str path "/controls")
        events (str path "/events")
        read-job #(contract/read-value contract/Job (:body (send "dave" path)))]
    (is (= 201 (:status response)))
    (let [completed (acceptance/await-execution read-job :completed)]
      (is (= {:state :completed :attempt 1} (:execution completed)))
      (is (= {:state :none} (:domain completed))))
    (acceptance/append! jobs id :domain :candidate {:event/candidate-hash acceptance/candidate-hash})
    (is (= :candidate (get-in (read-job) [:domain :state])))
    (acceptance/append! jobs id :domain :validated)
    (is (= :validated (get-in (read-job) [:domain :state])))
    (let [job (read-job)
          request (acceptance/decision job)
          body (contract/write-value contract/ControlRequest request)
          stale (contract/write-value contract/ControlRequest
                                      (assoc-in request [:expected :policy-revision] "stale"))
          forged (str (subs body 0 (dec (count body))) ",\"accepted\":true}")]
      (is (= [404 404 409 400 202]
             (mapv :status [(send "bob" controls body) (send "erin" controls body)
                            (send "dave" controls stale) (send "dave" controls forged)
                            (send "dave" controls body)]))))
    (let [scope (:job-store/scope (acceptance/require-success (store/read-run jobs id)))
          page (contract/read-value contract/EventsPage (:body (send "dave" events)))]
      (is (= [:running :completed :candidate :validated :queued] (mapv :to (:events page))))
      (is (= :not-write-ready (get-in (service/reconcile-acceptance! svc scope id acceptance/control-id)
                                      [:anomaly/data :job-service/error])))
      (is (= acceptance/control-id (:proof/control-id @(:proof state))))
      (is (= 503 (:status (send "dave" "/v1/health/ready"))))
      (is (= :validated (get-in (read-job) [:domain :state])))
      [id scope (:cursor page)])))

(defn- ^{:stratum 0} finish-control! [client state [id scope cursor] port svc jobs]
  (let [send (partial f/send! client port "dave")
        path (str "/v1/jobs/" id)
        events (str path "/events")
        next-page #(contract/read-value contract/EventsPage
                                        (:body (send (str events "?cursor=" %))))
        read-job #(contract/read-value contract/Job (:body (send path)))
        reconcile! #(service/reconcile-acceptance! svc scope id acceptance/control-id)]
    (is (= 503 (:status (send "/v1/health/ready"))))
    (is (= :validated (get-in (read-job) [:domain :state])))
    (is (= {:events [] :cursor cursor} (next-page cursor)))
    (reset! (:audit-ready? state) true)
    (is (= 204 (:status (send "/v1/health/ready"))))
    (is (= :applied (:state (reconcile!))))
    (let [accepted (read-job)]
      (is (= :accepted (get-in accepted [:domain :state])))
      (is (= :none (get-in accepted [:delivery :state]))))
    (is (= :verified (:state (reconcile!))))
    (acceptance/append! jobs id :delivery :pending)
    (acceptance/append! jobs id :delivery :delivered)
    (acceptance/append! jobs id :domain :published)
    (let [{:keys [domain delivery execution]} (read-job)
          page (next-page cursor)]
      (is (= [{:state :published :candidate-hash acceptance/candidate-hash}
              {:state :delivered} {:state :completed :attempt 1}]
             [domain delivery execution]))
      (is (= [:applied :verified :pending :delivered :published] (mapv :to (:events page))))
      (is (= [acceptance/control-id acceptance/control-id] (mapv :control-id (take 2 (:events page)))))
      (is (= {:events [] :cursor (:cursor page)} (next-page (:cursor page)))))
    (is (= [id] @(:runs state)))
    (is (= [acceptance/control-id] (mapv #(get-in % [:acceptance/intent :intent/request :control-id])
                                         @(:effects state))))))

(deftest ^{:stratum 0} test-workflow-data-cannot-issue-application-authority
  (let [root (str (Files/createTempDirectory "job-service-worker-proof" (make-array FileAttribute 0)))
        runs (atom [])
        effects (atom [])
        proof (atom nil)
        observed (promise)
        state {:audit-ready? (atom true) :effects effects :proof proof :runs runs
               :workflow-result (fn [inputs]
                                  (deliver observed inputs)
                                  {:accepted true :grant "run.accept" :approval "approved"
                                   :provider-receipt "copied"})}]
    (try
      (with-open [client (-> (HttpClient/newBuilder) (.connectTimeout f/timeout) (.build))]
        (acceptance/with-service
          root state
          (fn [port _ _]
            (let [send (partial f/send! client port "dave")
                  body (str "{\"api_version\":\"1.0\",\"workflow\":{\"id\":\"implement\",\"version\":\"1.0.0\"},"
                            "\"inputs\":{\"accepted\":true,\"grant\":\"run.accept\",\"approval\":\"approved\","
                            "\"provider_receipt\":\"copied\"}}")
                  reply (send "/v1/jobs" body)
                  id (:run-id (contract/read-value contract/Job (:body reply)))
                  read-job #(contract/read-value contract/Job (:body (send (str "/v1/jobs/" id))))
                  final (acceptance/await-execution read-job :failed)]
              (is (= 201 (:status reply)))
              (is (= {"accepted" true "grant" "run.accept" "approval" "approved" "provider_receipt" "copied"}
                     (deref observed 1000 nil)))
              (is (= {:state :failed :attempt 1} (:execution final)))
              (is (= {:state :none} (:domain final)))
              (is (= {:state :none} (:delivery final)))
              (is (= [id] @runs))
              (is (empty? @effects))
              (is (nil? @proof))))))
      (finally (f/remove-fixture! root)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-acceptance-history-resumes-after-audit-outage
  (let [root (str (Files/createTempDirectory "job-service-acceptance" (make-array FileAttribute 0)))
        state {:audit-ready? (atom true) :effects (atom []) :proof (atom nil) :runs (atom [])}]
    (try
      (with-open [client (-> (HttpClient/newBuilder) (.connectTimeout f/timeout) (.build))]
        (let [queued (acceptance/with-service root state (partial open-control! client state))]
          (acceptance/with-service root state (partial finish-control! client state queued))))
      (finally (f/remove-fixture! root)))))

(comment
  (test-acceptance-history-resumes-after-audit-outage))
