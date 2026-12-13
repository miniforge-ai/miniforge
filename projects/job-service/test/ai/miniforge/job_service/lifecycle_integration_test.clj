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
(ns ai.miniforge.job-service.lifecycle-integration-test
  (:require
   [ai.miniforge.caller-identity.interface :as caller]
   [ai.miniforge.job-service-http.composition :as composition]
   [ai.miniforge.job-service-http.listener :as listener]
   [ai.miniforge.job-service.http-fixture :as fixture]
   [ai.miniforge.job-service.interface :as service]
   [ai.miniforge.job-store.interface :as store]
   [ai.miniforge.ledger-store.interface :as ledger]
   [clojure.test :refer [deftest is]])
  (:import [java.io StringReader]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} wait-ms 5000)

(def ^{:stratum 0} owner
  (let [principal (some (fn [{:member/keys [principal]}]
                          (when (= "alice" (:principal/display-name principal)) (:principal/id principal)))
                        (vals (:directory/members caller/conformance-scenario)))]
    {:material/caller-id "app-a" :material/principal-id principal}))

(defn- ^{:stratum 0} ports [ownership-ready? execution-log run-workflow! overrides]
  (let [authority (caller/reference-adapter caller/conformance-scenario)
        storage (ledger/memory-ledger)]
    (merge {:ledger storage
            :recovery {:interval-ms 60000 :list-scopes! (constantly []) :authorize! (constantly false)}
            :runner-settings (StringReader. "{:concurrency 1 :capacity 2 :shutdown-wait-ms 5000}")
            :service-ports {:authenticator authority :authorizer authority :workflows [fixture/workflow]
                            :store-write-ready? (constantly true) :ownership-ready? ownership-ready?
                            :execution-log execution-log}
            :runner-ports {:load-workflow identity :run-workflow! run-workflow!}}
           overrides)))

(defn- ^{:stratum 0} capture-listener [service stopping]
  (fn [svc _]
    (deliver service svc)
    {:stop! (fn [] (deliver stopping true) true)}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} submit [svc key]
  (get-in (service/submit! svc owner key (fixture/submit-body key)) [:job-service/job :run-id]))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-shutdown-fences-a-claim-with-a-pending-readiness-probe
  (let [captured (promise)
        entering-claim (promise)
        stopped-listener (promise)
        release (promise)
        first-probe? (atom true)
        performed (atom [])
        ready? (fn []
                 (if (compare-and-set! first-probe? true false)
                   true
                   (do (deliver entering-claim true) (deref release wait-ms false))))
        run! (fn [_ id _] (swap! performed conj id) :completed)]
    (with-redefs [listener/start! (capture-listener captured stopped-listener)]
      (let [running (composition/start! (ports ready? (constantly nil) run! {}))
            svc (deref captured wait-ms nil)
            stop! (:stop! running)]
        (try
          (let [id (submit svc "shutdown")]
            (is (uuid? id))
            (is (true? (deref entering-claim wait-ms false)))
            (let [stop-result (future (stop!))]
              (is (true? (deref stopped-listener wait-ms false)))
              (deliver release true)
              (is (true? (:listener/stopped? (deref stop-result wait-ms nil)))))
            (is (empty? @performed))
            (is (= :admitted (get-in (service/inspect svc owner id) [:execution :state]))))
          (finally
            (deliver release true)
            (when stop! (stop!))))))))

(deftest ^{:stratum 2} test-recovery-retries-an-admission-left-behind-by-readiness
  (let [captured (promise)
        stopped-listener (promise)
        first-started (promise)
        release (promise)
        claim-refused (promise)
        recovered (promise)
        ready? (atom true)
        held-scope (atom [])
        permitted (atom nil)
        ran (atom [])
        run! (fn [_ id {:strs [task]}]
               (swap! ran conj id)
               (if (= task "first")
                 (do (deliver first-started true) (deref release wait-ms false))
                 (deliver recovered id))
               :completed)
        logged (fn [failure]
                 (when (= :claim (:execution/stage failure))
                   (deliver claim-refused failure)))
        recovery {:interval-ms 15 :list-scopes! #(deref held-scope)
                  :authorize! #(= @permitted (:recovery/run-id %))}
        options (ports #(deref ready?) logged run! {:recovery recovery})]
    (with-redefs [listener/start! (capture-listener captured stopped-listener)]
      (let [running (composition/start! options)
            svc (deref captured wait-ms nil)
            stop! (:stop! running)]
        (try
          (let [first-id (submit svc "first")]
            (is (true? (deref first-started wait-ms false)))
            (let [id (submit svc "second")
                  scope (:job-store/scope (store/read-run (:store svc) id))]
              (is (uuid? id))
              (reset! permitted id)
              (reset! held-scope [scope])
              (reset! ready? false)
              (deliver release true)
              (is (= id (:execution/run-id (deref claim-refused wait-ms nil))))
              (is (= :admitted (get-in (service/inspect svc owner id) [:execution :state])))
              (reset! ready? true)
              (is (= id (deref recovered wait-ms nil)))
              (is (= [first-id id] @ran))))
          (finally
            (deliver release true)
            (when stop! (stop!))))))))

(comment
  (test-shutdown-fences-a-claim-with-a-pending-readiness-probe))
