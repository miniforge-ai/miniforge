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
   [ai.miniforge.tenancy.interface :as tenancy]
   [malli.core :as m])
  (:import [java.time Instant]))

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

(defn- ^{:stratum 0} start-with-credential!
  [{:keys [environment gateway-url]} {:keys [acting spend-grant config prompt]} lease binding
   {:credential/keys [token expires-at]}]
  (let [secret (volatile! token)
        clock (env/model-clock environment)
        supply! #(when (.isAfter ^Instant expires-at ^Instant (clock)) @secret)]
    (try
      (anomaly/let-ok [native (worker/governed-codex-worker gateway-url supply!)
                       wc (worker/create-controller {:workers {:worker/codex native}
                                                     :environment environment :clock clock})
                       session (worker/start! wc acting spend-grant lease
                                              {:submission/binding binding :submission/config config
                                               :submission/prompt prompt})]
        (when (m/validate worker/Session session)
          {:worker-controller wc :session session}))
      (finally (vreset! secret nil)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} start-placed!
  [{:keys [authority model-profile] :as runtime} {:keys [acting spend-grant config attempt] :as plan}
   lease credential-id handoff]
  (anomaly/let-ok [binding (worker/bind acting lease spend-grant config attempt)
                   recorded ((:record-launch! authority) binding model-profile)]
    (when (:ledger/revision recorded)
      (anomaly/let-ok [credential ((:issue-credential! authority) acting binding model-profile)]
        (let [{:credential/keys [id token expires-at]} credential]
          (when id (vreset! credential-id id))
          (when (and (string? id) (string? token) (instance? Instant expires-at))
            (anomaly/let-ok [retained ((:record-placement! authority) acting binding id)]
              (when (:ledger/revision retained)
                (vreset! handoff binding)
                (start-with-credential! runtime plan lease binding credential)))))))))

(defn ^{:stratum 1} matches? [plan profile run-id resources]
  (let [{:keys [request config]} plan]
    (and (m/validate Plan plan)
         (= run-id (:environment/run-id request))
         (= :isolation/dedicated-kernel (:environment/isolation request))
         (= :worker/codex (:config/worker config))
         (= (:model/id profile) (:config/model config))
         (nil? (:config/max-budget-usd config))
         (every? (fn [[k v]] (= v (get-in request [:environment/limits (keyword "limits" (name k))])))
                 resources))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run-workflow! [{:keys [environment authority model-profile placement! run-placed!] :as runtime}
                          workflow run-id inputs resources]
  (let [plan (placement! workflow run-id inputs resources)
        {:keys [acting provision-grant request]} plan]
    (if-not (matches? plan model-profile run-id resources)
      :failed
      (let [placed (env/acquire! environment acting provision-grant request)
            lease (:environment/lease placed)]
        (if-not (m/validate env/Lease lease)
          (do (cleanup/release-partial! environment acting placed) :failed)
          (let [credential-id (volatile! nil)
                handoff (volatile! nil)
                cleaned? (volatile! false)
                outcome (try
                          (let [started (start-placed! runtime plan lease credential-id handoff)]
                            (if (:session started)
                              (let [answer (run-placed! workflow run-id inputs
                                                        (assoc started :acting acting :lease lease))]
                                (if (and (= :completed answer)
                                         (not= :state/completed (:status/state (worker/inspect (:worker-controller started)
                                                                                               acting (:session started)))))
                                  :failed
                                  answer))
                              :failed))
                          (finally (vreset! cleaned? (cleanup/finish! environment authority acting lease @credential-id @handoff))))]
            (if @cleaned? outcome :failed)))))))

(comment (matches? nil nil nil {}))
