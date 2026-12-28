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
(ns ai.miniforge.job-service-http.composition
  "Trusted in-process composition for the opt-in hosted job service."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-runner.interface :as runner]
   [ai.miniforge.job-service-http.admission-recovery :as recovery]
   [ai.miniforge.job-service-http.listener :as listener]
   [ai.miniforge.job-service.interface :as service]
   [ai.miniforge.job-store.interface :as job-store]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} fenced-ports [ports gate accepting?]
  (let [ownership-ready? (:ownership-ready? ports)
        deployment-fence! (:write-fence! ports)
        lifecycle! (fn [commit! refused]
                     (locking gate (if @accepting? (commit!) refused)))
        fence! (if (fn? deployment-fence!)
                 (fn [commit! refused] (deployment-fence! #(lifecycle! commit! refused) refused))
                 lifecycle!)]
    (if (and (contains? ports :write-fence!) (not (fn? deployment-fence!)))
      ports
      (cond-> (assoc ports :write-fence! fence!)
        (fn? ownership-ready?) (assoc :ownership-ready? #(and @accepting? (ownership-ready?)))))))

(defn- ^{:stratum 0} stop! [listener job-runner stop-recovery! accepting?]
  (reset! accepting? false)
  (let [recovery-stopped? (stop-recovery!)
        runner-answer (volatile! nil)
        listener-stopped? (try
                            ((:stop! listener))
                            (finally (vreset! runner-answer (runner/shutdown! job-runner))))]
    {:listener/stopped? listener-stopped?
     :recovery/stopped? recovery-stopped?
     :runner/shutdown @runner-answer}))

(defn- ^{:stratum 0} rollback-listener! [listener accepting? failure]
  (reset! accepting? false)
  (try
    ((:stop! listener))
    (catch Throwable cleanup
      (when-not (identical? failure cleanup)
        (.addSuppressed ^Throwable failure cleanup)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} open-listener! [store job-runner listener-settings service-ports recovery]
  (let [gate (Object.)
        accepting? (atom false)]
    (anomaly/let-ok [svc (service/service
                          (fenced-ports (assoc service-ports :store store :runner job-runner) gate accepting?))
                     running (listener/start! svc listener-settings)]
      (try
        (let [stop-recovery! (recovery/start! svc recovery)
              halted (delay (stop! running job-runner stop-recovery! accepting?))
              ready (assoc running :stop! #(deref halted))]
          (reset! accepting? true)
          ready)
        (catch Throwable failure
          (rollback-listener! running accepting? failure)
          (throw failure))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} start!
  "Start the hosted service with the given ledger and trusted runtime ports.
   `:runner-settings` and `:listener-settings` are optional EDN sources.
   The service ports supply identity, policy, readiness, and the published
   catalog. The runner ports supply the trusted workflow implementation.
   The optional :runner-factory builds an opt-in runner from runner-settings.
   The required :recovery settings supply a bounded candidate page source,
   reauthorization, polling interval and shutdown deadline. A trusted
   Candidates with :running? true are offered to the runner's running
   recovery queue. A :reconcile-control! callback may also receive the service, exact stored
   scope, run ID and control ID for candidates with a :control-id. Fence
   each durable mutation through :write-fence! on the supplied service.
   The fence treats the mutation thunk and its refusal as a single choice.
   Shutdown closes the fence to new writes and interrupts the dispatcher
   without waiting for an in-flight mutation to release its gate.
   A successful handle includes the bound address and a repeatable stop."
  [{:keys [ledger service-ports runner-ports runner-factory runner-settings listener-settings recovery]}]
  (anomaly/let-ok [_ (recovery/invalid recovery)
                   store (job-store/ledger-backed-store ledger)
                   job-runner (if runner-factory (runner-factory runner-settings)
                                  (runner/in-process-runner runner-ports runner-settings))]
    (let [started? (volatile! false)]
      (try
        (anomaly/let-ok [running (open-listener! store job-runner listener-settings service-ports recovery)]
          (vreset! started? true)
          running)
        (finally
          (when-not @started?
            (runner/shutdown! job-runner)))))))

(comment
  (start! {}))
