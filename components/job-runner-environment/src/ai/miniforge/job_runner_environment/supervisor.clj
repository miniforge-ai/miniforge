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

(defn- ^{:stratum 0} recover-before-placement! [{:keys [recover-plan!] :as runtime} workflow run-id inputs resources attempt]
  (let [plan (recover-plan! workflow run-id inputs resources attempt nil)]
    (if (and (= attempt (:attempt plan))
             (placement/matches? plan (:model-profile runtime) run-id resources))
      (placement/run-workflow! (assoc runtime :placement! (constantly plan)) workflow run-id inputs resources)
      :pending)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} reconcile! [{:keys [environment authority recover-plan!] :as runtime}
                                  resume! cleanup! workflow run-id inputs resources attempt handoff]
  (let [{:placement/keys [id state outcome lease closing?]} handoff]
    (cond
      (= :settled state) (or outcome :pending)
      outcome (if (true? (cleanup! handoff)) outcome :pending)
      (or closing? (nil? lease) (expired? environment handoff))
      (placement/finish-outcome! authority id :failed #(cleanup! handoff))
      :else
      (let [plan (recover-plan! workflow run-id inputs resources attempt handoff)]
        (if (matches? runtime plan handoff run-id resources attempt)
          (let [started (resume! plan handoff)]
            (cond
              (:session started)
              (placement/finish-outcome! authority id
                                         (session/execute! runtime plan (assoc started :recovered? true)
                                                           workflow run-id inputs)
                                         #(cleanup! handoff))
              (false? ((:launch-recorded? authority) (:placement/binding handoff)))
              (placement/finish-outcome! authority id :failed #(cleanup! handoff))
              :else :pending))
          :pending)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} recover! [{:keys [authority] :as runtime} resume! cleanup!
                              workflow run-id inputs resources attempt]
  (let [rows ((:placements-for-run authority) run-id attempt)]
    (cond
      (anomaly/anomaly? rows) :pending
      (= 1 (count rows)) (reconcile! runtime resume! cleanup! workflow run-id inputs resources attempt (first rows))
      (and (vector? rows) (empty? rows)) (recover-before-placement! runtime workflow run-id inputs resources attempt)
      :else :pending)))

(comment (expired? {} {}))
