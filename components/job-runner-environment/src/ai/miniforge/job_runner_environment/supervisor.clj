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
(ns ai.miniforge.job-runner-environment.supervisor
  "Recover running placements under the same host-owned run lock as normal execution."
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.job-runner-environment.cleanup :as cleanup]
   [ai.miniforge.job-runner-environment.continuation-recovery :as continuation]
   [ai.miniforge.job-runner-environment.placement :as placement]
   [ai.miniforge.job-runner-environment.session :as session])
  (:import [java.nio.charset StandardCharsets]
           [java.util UUID]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} with-run! [environment run-id recovery-attempt run!]
  (let [id (UUID/nameUUIDFromBytes (.getBytes (str "hosted-job-run:" run-id) StandardCharsets/UTF_8))]
    (grant/with-model-owner! (env/model-authority-store environment) id (nil? recovery-attempt) (fn [_] (run!)))))

(defn- ^{:stratum 0} matches? [runtime plan handoff run-id resources attempt]
  (and (placement/matches? plan (:model-profile runtime) run-id resources)
       (= attempt (:attempt plan))
       (= (:acting plan) (:placement/acting handoff))
       (= (:request plan) (dissoc (:placement/request handoff) :environment/placement-id))))

(defn- ^{:stratum 0} expired? [environment handoff]
  (let [expiry (get-in handoff [:placement/request :environment/expires-at])]
    (and (inst? expiry) (<= (inst-ms expiry) (inst-ms ((env/model-clock environment)))))))

(defn- ^{:stratum 0} cleanup-retained! [{:keys [environment authority]} cleanup! handoff]
  (let [{:placement/keys [lease request acting]} handoff]
    (anomaly/let-ok [_ (when (and (nil? lease) request)
                         (anomaly/let-ok [pinned (cleanup/pinned-controller environment authority)
                                          abandoned (env/abandon-expired-placement! pinned acting request)]
                           (when-not (true? abandoned)
                             (env/reconcile-expired-placement! pinned acting request))))]
      (cleanup! handoff))))

(defn- ^{:stratum 0} confirm-plan! [{:keys [authority model-profile gateway-url]}
                                    {:keys [acting request attempt config spend-grant prompt]}]
  ((:begin-supervised-placement! authority) acting request attempt config (:grant/id spend-grant)
                                            {:prompt prompt :profile model-profile :gateway-url gateway-url}))

(defn- ^{:stratum 0} original-plan [{:keys [recover-plan!] :as runtime} workflow run-id inputs resources attempt]
  (let [plan (recover-plan! workflow run-id inputs resources attempt nil)]
    (when (and (= attempt (:attempt plan))
               (placement/matches? plan (:model-profile runtime) run-id resources))
      plan)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} reconcile! [{:keys [environment authority recover-plan!] :as runtime}
                                 resume! cleanup! load! run-id inputs resources attempt handoff]
  (let [{:placement/keys [id state lease closing? unresolved]} handoff
        outcome (if (contains? unresolved :outcome)
                  ((:reconcile-placement-outcome! authority) id)
                  (:placement/outcome handoff))]
    (cond
      (and (contains? unresolved :outcome) (not (#{:completed :failed :cancelled} outcome))) :pending
      (= :settled state) (or outcome :pending)
      outcome (if (true? (cleanup-retained! runtime cleanup! handoff)) outcome :pending)
      (or closing? (expired? environment handoff))
      (placement/finish-outcome! authority id :failed #(cleanup-retained! runtime cleanup! handoff))
      :else
      (let [workflow (load!)
            plan (when (and workflow (not (anomaly/anomaly? workflow)))
                   (recover-plan! workflow run-id inputs resources attempt handoff))]
        (if (and (matches? runtime plan handoff run-id resources attempt)
                 (= id (:placement/id (confirm-plan! runtime plan))))
          (if (nil? lease)
            (placement/run-workflow! (assoc runtime :placement! (constantly plan)) workflow run-id inputs resources handoff)
            (let [started (resume! plan handoff)]
              (cond
                (:session started)
                (placement/finish-outcome! authority id
                                           (session/execute! runtime plan started
                                                             workflow run-id inputs)
                                           #(cleanup! handoff))
                (false? ((:launch-recorded? authority) (:placement/binding handoff)))
                (placement/finish-outcome! authority id :failed #(cleanup! handoff))
                :else :pending)))
          :pending)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} recover! [{:keys [authority continuation-plan!] :as runtime} resume! cleanup!
                              load! run-id inputs resources attempt]
  (let [follow! (fn [load! handoff]
                  (let [outcome (reconcile! runtime resume! cleanup! load! run-id inputs resources attempt handoff)]
                    (if (and continuation-plan! (= :failed outcome))
                      (let [source ((:supervised-placement! authority) run-id attempt)]
                        (if (:placement/id source)
                          (continuation/follow! runtime (partial cleanup-retained! runtime cleanup!) load! run-id inputs resources source)
                          :pending))
                      outcome)))
        handoff ((:supervised-placement! authority) run-id attempt)]
    (cond
      (anomaly/anomaly? handoff) :pending
      (:placement/id handoff)
      (follow! load! handoff)
      (or (:placement/absent? handoff) (:placement/lookup-required? handoff))
      (let [workflow (load!)]
        (if-let [plan (when (and workflow (not (anomaly/anomaly? workflow)))
                        (original-plan runtime workflow run-id inputs resources attempt))]
          (let [intent (confirm-plan! runtime plan)
                resolved (when (:placement/id intent) ((:supervised-placement! authority) run-id attempt))]
            (if (and (:placement/id resolved) (= (:placement/id intent) (:placement/id resolved)))
              (follow! (constantly workflow) resolved)
              :pending))
          :pending))
      :else :pending)))

(comment (expired? {} {}))
