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
   [ai.miniforge.job-store.interface :as store]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} append-execution! [svc run-id revision target]
  (anomaly/let-ok [at (injected/now svc)]
    (injected/called :store store/append-event! (:store svc) run-id revision
                     {:event/dimension :execution :event/to target :event/at at})))

(defn- ^{:stratum 0} report-failure! [svc run-id stage answer]
  (when (anomaly/anomaly? answer)
    (injected/called :execution-log (:execution-log svc)
                     {:execution/run-id run-id :execution/stage stage
                      :execution/failure (or (anomaly/subtype answer) (:anomaly/type answer))}))
  answer)

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} launch
  [svc {:run/keys [id revision workflow]} {:keys [inputs]}]
  (let [claimed-revision (atom nil)]
    {:launch/run-id id
     :launch/workflow workflow
     :launch/inputs inputs
     :launch/claim! (fn []
                      (let [answer (append-execution! svc id revision :running)]
                        (if (anomaly/anomaly? answer)
                          (report-failure! svc id :claim answer)
                          (when-some [saved (get-in answer [:job-store/run :run/revision])]
                            (reset! claimed-revision saved)
                            true))))
     :launch/finish! (fn [outcome]
                       (when-some [expected @claimed-revision]
                         (report-failure! svc id :finish (append-execution! svc id expected outcome))))}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} start-created!
  "Attempt the initial launch only for the winning admission. A refusal leaves
   the stored job available to inspect and reconcile."
  [svc {:job-store/keys [created? run]} request]
  (when created?
    (report-failure! svc (:run/id run) :enqueue (runner/start! (:runner svc) (launch svc run request)))))

(comment
  (start-created! {} {:job-store/created? false} {}))
