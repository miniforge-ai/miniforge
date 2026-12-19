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
(ns ai.miniforge.job-runner-environment.launch
  "Attach the acquired lease and bearer before starting native Codex."
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.agent-worker.interface :as worker]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-runner-environment.session :as session]
   [malli.core :as m])
  (:import [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} start-worker!
  [{:keys [environment gateway-url authority model-profile]} {:keys [acting spend-grant config prompt]} lease id binding credential-id]
  (let [clock (env/model-clock environment)
        renew! (partial (:renew-placement-credential! authority) id acting binding model-profile)
        renew-active! (partial (:renew-active-placement-credential! authority) id acting binding model-profile)
        with-record! (fn [candidate run!]
                       (let [result ((:with-worker-record! authority) id candidate run!)]
                         ;; The first turn renews at workflow entry. Later turns
                         ;; renew when their acknowledged session is returned.
                         (when (and (m/validate worker/Session result) (> (:session/turn result) 1))
                           (session/renew! renew-active!))
                         result))
        supply! (fn []
                  (let [credential ((:issue-turn-credential! authority) id acting binding model-profile)
                        {:credential/keys [token expires-at]} credential
                        cid (or (:credential/id credential) (get-in credential [:anomaly/data :credential/id]))]
                    (when cid (vreset! credential-id cid))
                    (when (and (string? token) (instance? Instant expires-at) (.isAfter ^Instant expires-at ^Instant (clock))) token)))]
    (anomaly/let-ok [native (worker/governed-codex-worker gateway-url supply!)
                     wc (worker/create-controller {:workers {:worker/codex native}
                                                   :with-record! with-record!
                                                   :environment environment :clock clock})
                     session (worker/start! wc acting spend-grant lease
                                            {:submission/binding binding :submission/config config
                                             :submission/prompt prompt})]
      (when (m/validate worker/Session session)
        {:worker-controller wc :session session :acting acting :lease lease
         :renew-credential! (fn
                              ([] (renew-active!))
                              ([digest] (renew! digest)))}))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} start-placed!
  [{:keys [authority model-profile gateway-url] :as runtime} {:keys [acting spend-grant config attempt] :as plan}
   lease id credential-id]
  (anomaly/let-ok [binding (worker/bind acting lease spend-grant config attempt)
                   attached ((:record-placement-lease! authority) id lease binding)
                   recorded (when (:ledger/revision attached) ((:record-launch! authority) binding model-profile gateway-url))]
    (when (:ledger/revision recorded)
      (start-worker! runtime plan lease id binding credential-id))))
