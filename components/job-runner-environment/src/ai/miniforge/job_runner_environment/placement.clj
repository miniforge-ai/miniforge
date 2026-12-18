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
(ns ai.miniforge.job-runner-environment.placement
  "Place one claimed workflow in its authorized environment and launch Codex."
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.agent-worker.interface :as worker]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.job-runner-environment.cleanup :as cleanup]
   [ai.miniforge.job-runner-environment.launch :as launch]
   [ai.miniforge.tenancy.interface :as tenancy]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} Plan
  [:map {:closed true}
   [:acting tenancy/ActingContext]
   [:request env/Request]
   [:provision-grant grant/ExecutionGrant]
   [:spend-grant grant/ExecutionGrant]
   [:config worker/Config]
   [:attempt pos-int?]
   [:prompt [:and :string [:fn seq]]]])

(defn- ^{:stratum 0} run-in-lease! [{:keys [environment authority run-placed!] :as runtime}
                                       {:keys [acting spend-grant config prompt] :as plan} id lease workflow run-id inputs]
  (let [credential-id (volatile! nil)
        cleaned? (volatile! false)
        outcome (try
                  (let [started (launch/start-placed! runtime plan lease id credential-id)]
                    (if (:session started)
                      (let [answer (run-placed! workflow run-id inputs
                                                (assoc started :acting acting :lease lease))]
                        (if (and (= :completed answer)
                                 (let [wc (:worker-controller started)
                                       initial (:session started)
                                       observed (worker/inspect wc acting initial)
                                       current (if (= :anomalies.agent-worker/unknown-session (anomaly/subtype observed))
                                                 (anomaly/let-ok [latest (worker/start! wc acting spend-grant lease
                                                                                       {:submission/binding (:session/binding initial)
                                                                                        :submission/config config :submission/prompt prompt})]
                                                   (worker/inspect wc acting latest))
                                                 observed)]
                                   (not= :state/completed (:status/state current))))
                          :failed
                          answer))
                      :failed))
                  (finally (vreset! cleaned? (cleanup/finish! environment authority acting lease @credential-id id))))]
    (if @cleaned? outcome :failed)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} matches? [plan profile run-id resources]
  (let [{:keys [request config]} plan]
    (and (m/validate Plan plan)
         (= run-id (:environment/run-id request))
         (nil? (:environment/placement-id request))
         (= :isolation/dedicated-kernel (:environment/isolation request))
         (= :worker/codex (:config/worker config))
         (= (:model/id profile) (:config/model config))
         (nil? (:config/max-budget-usd config))
         (every? (fn [[k v]] (= v (get-in request [:environment/limits (keyword "limits" (name k))])))
                 resources))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run-workflow! [{:keys [environment authority model-profile placement!] :as runtime}
                                  workflow run-id inputs resources]
  (let [plan (placement! workflow run-id inputs resources)
        {:keys [acting provision-grant spend-grant request attempt config]} plan]
    (if-not (matches? plan model-profile run-id resources)
      :failed
      (let [{:placement/keys [id request]} ((:begin-placement! authority) acting request attempt config (:grant/id spend-grant))]
        (if-not (and (string? id) (m/validate env/Request request))
          :failed
          (let [placed (env/acquire! environment acting provision-grant request)
                lease (:environment/lease placed)]
            (if (m/validate env/Lease lease)
              (run-in-lease! runtime plan id lease workflow run-id inputs)
              (do
                (when (or (true? (get-in placed [:anomaly/data :environment/pre-reservation?]))
                          (= :outcome/applied (:call/outcome (cleanup/release-partial! environment acting placed)))
                          (true? (env/placement-absent? environment acting request)))
                  (cleanup/settle-without-lease! authority id true))
                :failed))))))))

(comment (matches? nil nil nil {}))
