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
(ns ai.miniforge.job-runner-environment.interface
  "Opt-in JobRunner for a trusted workflow in a leased native environment."
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.agent-worker.interface :as worker]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-runner.interface :as runner]
   [ai.miniforge.job-runner-environment.placement :as placement]
   [ai.miniforge.job-runner-environment.cleanup :as cleanup]
   [ai.miniforge.job-runner-environment.launch :as launch]
   [ai.miniforge.job-runner-environment.supervisor :as supervisor]
   [ai.miniforge.messages.interface :as messages]
   [ai.miniforge.worker-model.interface :as model]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} Options
  [:map {:closed true}
   [:environment env/Controller]
   [:model-profile model/Profile]
   [:gateway-url :string]
   [:credential-ttl-seconds [:int {:min 1 :max 900}]]
   [:readiness-wait-ms {:optional true} model/ReadinessWaitMs]
   [:generate! fn?]
   [:load-workflow fn?]
   [:placement! fn?]
   [:run-placed! fn?]
   [:recover-plan! {:optional true} fn?]
   [:continuation-plan! {:optional true} fn?]
   [:continuation-ports! {:optional true} fn?]])

(def ^{:stratum 0} ^:private t
  (messages/create-translator "config/job-runner-environment/messages/system.edn" :job-runner-environment/messages))

(defn- ^{:stratum 0} authority-on
  "The hosted authority that `options` describe, on `environment`. An absent
   :readiness-wait-ms stays absent: a nil would replace worker-model's default."
  [environment options]
  (model/hosted-authority (assoc (select-keys options [:generate! :credential-ttl-seconds :readiness-wait-ms])
                                 :environment environment)))

(defn ^{:stratum 0} recover-placement!
  "Recover a pending placement against its original pinned lease store."
  [environment authority {:placement/keys [id acting request lease credential-id no-acquisition?]}]
  (if (true? no-acquisition?)
    (cleanup/settle-without-lease! authority id false)
    (if (m/validate env/Lease lease)
      (cleanup/finish! environment authority acting lease credential-id id)
      (when request
        (let [pinned (cleanup/pinned-controller environment authority)]
          (when-not (anomaly/anomaly? pinned)
            (let [recovered (env/placement-lease pinned acting request)]
              (cond
                (m/validate env/Lease recovered) (cleanup/finish! pinned authority acting recovered credential-id id)
                (true? (env/placement-absent? pinned acting request)) (cleanup/settle-without-lease! authority id true)))))))))

(defn- ^{:stratum 0} driver [{:keys [environment authority recover-plan!] :as runtime} resume! cleanup!]
  (cond-> {:write-ready? (:placement-ready? authority)
           :load-workflow (:load-workflow runtime)
           :run-workflow! (fn [workflow id inputs] (placement/run-workflow! runtime workflow id inputs {}))
           :run-limited-workflow! (partial placement/run-workflow! runtime)}
    recover-plan! (assoc :with-run! (partial supervisor/with-run! environment)
                         :run-claimed-workflow! (fn [workflow id inputs resources attempt]
                                                  (placement/run-workflow! (assoc runtime :expected-attempt attempt)
                                                                           workflow id inputs resources))
                         :recover-workflow!
                         (partial supervisor/recover! runtime resume! cleanup!))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} resume-placement!
  "Trusted supervisor recovery of an attached placement. The supervisor
   supplies the original admitted plan and pending handoff, then owns its
   business acceptance and calls recover-placement! for verified cleanup.
   Optional :readiness-wait-ms is how long each readiness probe may wait, as
   in environment-runner."
  [{:keys [environment] :as options}
   {:keys [acting spend-grant config attempt] :as plan}
   {:placement/keys [id lease binding]}]
  (when (and (m/validate Options options) (m/validate placement/Plan plan)
             (m/validate env/Lease lease) (string? id)
             (= binding (worker/bind acting lease spend-grant config attempt)))
    (anomaly/let-ok [authority (authority-on environment options)]
      (when authority
        (anomaly/let-ok [pinned (cleanup/pinned-controller environment authority)
                         live (env/active-lease pinned acting lease)
                         launched ((:reconcile-launch! authority) binding (:model-profile options) (:gateway-url options))]
          (when (and (:environment/lease live) launched)
            (when-let [hosted (authority-on pinned options)]
              (launch/start-worker! (assoc options :environment pinned :authority hosted)
                                    plan lease id binding (volatile! nil)))))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} environment-runner
  "Queue a claimed workflow before acquiring resources. The trusted placement
   port takes workflow, run ID, inputs and requested resources, and returns
   the admitted acting context, request, grants, config, attempt and prompt.
   run-placed! receives the workflow, run ID, inputs and admitted worker
   controller/session/lease and an optional manual renewal callback. The
   runner renews the active credential while the workflow runs. A trusted
   :recover-plan! receives workflow, run ID, inputs, resources, attempt and
   retained handoff (nil if no placement was ever acknowledged); it
   reconstructs the original admitted plan and enables running-job recovery. Optional
   :continuation-plan! and :continuation-ports! together enable accepted checkpoint
   continuation. The plan port receives workflow, run ID, inputs, resources, settled
   source, retained acceptance and existing successor (nil for confirmed absence,
   or :placement/lookup-required? when its publication is uncertain). It must recover
   the same admitted plan after interruption, including grant identities. Returning
   nil declines a new successor only when absence is confirmed; an anomaly keeps
   recovery pending. The ports callback receives
   the retained acceptance and admitted successor plan; it returns :ports for the
   checkpoint continuation gate and :restore! for verified destination restoration.
   Reentered run-placed! must reconcile its business effects and acceptance
   using the original job run and the current worker session binding. It is responsible for independent business
   acceptance. Native completion is observed status. The runner owns
   credential withdrawal and environment release. The controller requires
   a durable lease ledger. Optional :readiness-wait-ms is how long each
   readiness probe may wait for the authority's ledgers to take a write. The
   default is in config/worker-model/readiness.edn. Pass the JobRunner
   settings EDN as the second arg."
  ([options] (environment-runner options nil))
  ([{:keys [environment model-profile gateway-url continuation-plan! continuation-ports! recover-plan!] :as options} settings]
   (if (and (m/validate Options options)
            (or (and (nil? continuation-plan!) (nil? continuation-ports!))
                (and recover-plan! continuation-plan! continuation-ports!))
            (env/durable-lease-store? environment) (= :native-codex-responses (:model/profile model-profile)))
     (anomaly/let-ok [_ (worker/governed-codex-worker gateway-url)
                      authority (authority-on environment options)]
       (if (and authority (true? ((:placement-ready? authority))))
         (anomaly/let-ok [pin ((:lease-store-pin! authority))
                          pinned (env/pin-lease-controller environment pin)
                          hosted (or (authority-on pinned options)
                                     (anomaly/sub-anomaly :unavailable :anomalies.job-runner-environment/authority-unavailable
                                                          (t :anomalies.job-runner-environment/authority-unavailable) {}))]
           (runner/in-process-runner
            (driver (assoc options :authority hosted :environment pinned)
                    (partial resume-placement! (assoc options :environment pinned))
                    (partial recover-placement! pinned hosted)) settings))
         (anomaly/sub-anomaly :unavailable :anomalies.job-runner-environment/authority-unavailable
                              (t :anomalies.job-runner-environment/authority-unavailable) {})))
     (anomaly/sub-anomaly :invalid-input :anomalies.job-runner-environment/invalid-options
                          (t :anomalies.job-runner-environment/invalid-options) {}))))

(comment (environment-runner {}))
