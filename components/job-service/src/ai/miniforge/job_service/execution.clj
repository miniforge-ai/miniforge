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
(ns ai.miniforge.job-service.execution
  "Connect an admitted job to the runner while recording execution in the job store."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-runner.interface :as runner]
   [ai.miniforge.job-service.injected :as injected]
   [ai.miniforge.job-service.signed-job :as signed]
   [ai.miniforge.job-service.write :as write]
   [ai.miniforge.job-service.outcome :as outcome]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} report-failure! [svc run-id stage answer]
  (when (anomaly/anomaly? answer)
    (injected/called :execution-log (:execution-log svc)
                     {:execution/run-id run-id :execution/stage stage
                      :execution/failure (or (anomaly/subtype answer) (:anomaly/type answer))}))
  answer)

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} reserve!
  "Report a signed reservation that lost confirmation. Log only after leaving
   the write fence and only for the winning creation, never a replay."
  [svc acting pending]
  (let [reserved (atom nil)
        result (write/commit! svc #(signed/reserve! svc acting pending reserved))]
    (if-let [id @reserved]
      (report-failure! svc id :admit result)
      result)))

(defn- ^{:stratum 1} launch
  [svc {:run/keys [id workflow attempt] :as run} {:keys [inputs resources] :as request}]
  (let [claimed-attempt (atom nil)]
    (cond-> {:launch/run-id id
             :launch/workflow workflow
             :launch/attempt (inc attempt)
             :launch/inputs inputs
             :launch/claim! (fn []
                              (let [answer (outcome/claim! svc run request)]
                                (if (anomaly/anomaly? answer)
                                  (report-failure! svc id :claim answer)
                                  (when-some [saved (get-in answer [:job-store/run :run/attempt])]
                                    (reset! claimed-attempt saved)
                                    true))))
             :launch/finish! (fn [target]
                               (when-some [attempt @claimed-attempt]
                                 (report-failure! svc id :finish (outcome/record! svc id attempt target))))}
      (seq resources) (assoc :launch/resources resources))))

(defn ^{:stratum 1} recover!
  "Queue only the recorded running attempt. Reconfirm the exact scope and
   current recovery authority again when the runner acquires ownership."
  [svc {:run/keys [id workflow attempt] :as run} {:keys [inputs resources] :as request} claim!]
  (let [claimed? (atom false)
        launch (cond-> {:launch/run-id id :launch/workflow workflow
                        :launch/inputs inputs :launch/recovery-attempt attempt
                        :launch/claim! (fn []
                                         (let [answer (report-failure! svc id :reclaim (claim!))]
                                           (when (true? answer) (reset! claimed? true))
                                           answer))
                        :launch/finish! (fn [target]
                                          (when @claimed?
                                            (report-failure! svc id :finish (outcome/record! svc id attempt target))))}
                 (seq resources) (assoc :launch/resources resources))]
    (report-failure! svc id :recover
                     (or (signed/refusal-for svc :recover nil run request)
                         (runner/recover! (:runner svc) launch)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} enqueue!
  "Request execution at the given admission revision and report any failure."
  [svc run request]
  (report-failure! svc (:run/id run) :enqueue
                   (or (signed/refusal-for svc :enqueue nil run request)
                       (runner/start! (:runner svc) (launch svc run request)))))

(comment
  (launch {} {:run/id (random-uuid) :run/revision 0 :run/attempt 0
              :run/workflow {:id "fixture" :version "1.0.0"}} {:inputs {}}))
