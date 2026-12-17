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
   [malli.core :as m])
  (:import [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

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

(defn ^{:stratum 1} start-placed!
  [{:keys [authority model-profile] :as runtime} {:keys [acting spend-grant config attempt] :as plan}
   lease id credential-id]
  (anomaly/let-ok [binding (worker/bind acting lease spend-grant config attempt)
                   attached ((:record-placement-lease! authority) id lease binding)
                   recorded (when (:ledger/revision attached) ((:record-launch! authority) binding model-profile))]
    (when (:ledger/revision recorded)
      (anomaly/let-ok [credential ((:issue-credential! authority) acting binding model-profile)]
        (let [{:credential/keys [token expires-at]} credential
              cid (:credential/id credential)]
          (when cid (vreset! credential-id cid))
          (when (and (string? cid) (string? token) (instance? Instant expires-at))
            (anomaly/let-ok [retained ((:record-placement-credential! authority) id acting binding cid)]
              (when (:ledger/revision retained)
                (start-with-credential! runtime plan lease binding credential)))))))))
