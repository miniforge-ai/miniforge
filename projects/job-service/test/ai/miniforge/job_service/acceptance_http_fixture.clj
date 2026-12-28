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
(ns ai.miniforge.job-service.acceptance-http-fixture
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.caller-identity.interface :as caller]
   [ai.miniforge.job-runner.interface :as runner]
   [ai.miniforge.job-service-http.listener :as listener]
   [ai.miniforge.job-service.http-fixture :as f]
   [ai.miniforge.job-service.interface :as service]
   [ai.miniforge.job-store.interface :as store]
   [ai.miniforge.ledger-store.interface :as ledger])
  (:import [java.io StringReader]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} candidate-hash (apply str (repeat 64 "a")))

(def ^{:stratum 0} control-id #uuid "00000000-0000-0000-0000-000000000336")

(defn ^{:stratum 0} require-success [result]
  (when (anomaly/anomaly? result)
    (throw (ex-info "Acceptance fixture operation failed" {:subtype (anomaly/subtype result)})))
  result)

(defn- ^{:stratum 0} receipt [{:acceptance/keys [run-id intent]}]
  (let [request (:intent/request intent)]
    {:proof/receipt-id #uuid "00000000-0000-0000-0000-000000000337"
     :proof/run-id run-id :proof/control-id (:control-id request)
     :proof/policy-revision (get-in request [:expected :policy-revision])
     :proof/candidate-hash (get-in request [:expected :candidate-hash])
     :proof/decision (get-in request [:payload :decision])
     :proof/sha256 (apply str (repeat 64 "b"))}))

(defn ^{:stratum 0} await-execution [read-job terminal-state]
  (let [deadline (+ (System/nanoTime) (.toNanos f/timeout))]
    (loop []
      (let [job (read-job)]
        (if (or (= terminal-state (get-in job [:execution :state]))
                (<= deadline (System/nanoTime)))
          job
          (do (Thread/sleep 10) (recur)))))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} decision [{:keys [revision policy-revision]}]
  {:api-version "1.0" :kind :acceptance-decision :control-id control-id
   :expected {:job-revision revision :policy-revision policy-revision :candidate-hash candidate-hash}
   :payload {:decision :approve}})

(defn ^{:stratum 1} append! [jobs run-id dimension to & [data]]
  (let [current (require-success (store/read-run jobs run-id))
        revision (get-in current [:job-store/run :run/revision])]
    (require-success
     (store/append-event! jobs run-id revision
                          (merge {:event/dimension dimension :event/to to :event/at f/fixture-time} data)))))

(defn ^{:stratum 1} with-service [root {:keys [audit-ready? effects proof runs workflow-result]
                                        :or {workflow-result (constantly :completed)}} visit]
  (let [directory (assoc caller/conformance-scenario :directory/signing-keys f/fixture-keys)
        adapter (require-success (caller/signed-reference-adapter directory {:now (constantly f/fixture-time)}))
        backing (require-success (ledger/file-ledger root))
        jobs (require-success (store/ledger-backed-store backing))
        worker (require-success (runner/in-process-runner
                                 {:load-workflow identity
                                  :run-workflow! (fn [_ id inputs]
                                                   (swap! runs conj id)
                                                   (workflow-result inputs))}
                                 (StringReader. "{:concurrency 1 :capacity 2 :shutdown-wait-ms 1000}")))]
    (try
      (let [svc (require-success
                 (service/service {:store jobs :authenticator adapter :authorizer adapter
                                   :workflows [f/workflow] :runner worker :now (constantly f/fixture-time)
                                   :store-write-ready? #(and @audit-ready? (store/probe-ledger-write! backing))
                                   :ownership-ready? (constantly true)
                                   :confirm-control-target! (constantly true)
                                   :read-acceptance-proof! (fn [_] @proof)
                                   :apply-acceptance! (fn [binding]
                                                        (swap! effects conj binding)
                                                        (let [answer (reset! proof (receipt binding))]
                                                          (reset! audit-ready? false)
                                                          answer))}))
            server (require-success (listener/start! svc (StringReader. (pr-str f/transport))))]
        (try
          (visit (:port server) svc jobs)
          (finally ((:stop! server)))))
      (finally (runner/shutdown! worker)))))
