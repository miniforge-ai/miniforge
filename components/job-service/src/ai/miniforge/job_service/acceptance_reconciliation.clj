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
(ns ai.miniforge.job-service.acceptance-reconciliation
  "Advance an application decision only from the trusted adapter's evidence."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-run.interface :as job-run]
   [ai.miniforge.job-service.application-acceptance :as application]
   [ai.miniforge.job-service.control :as control]
   [ai.miniforge.job-service.injected :as injected]
   [ai.miniforge.job-service.refusal :as refusal]
   [ai.miniforge.job-service.write :as write]
   [ai.miniforge.job-store.interface :as store]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} binding-for [{:job-store/keys [run scope]} control-id]
  (let [intent (get-in run [:run/controls control-id :intent])]
    {:acceptance/scope scope :acceptance/run-id (:run/id run) :acceptance/intent intent}))

(defn- ^{:stratum 0} owned? [{:job-store/keys [scope run]} expected-scope run-id entry]
  (and (= scope expected-scope)
       (= run-id (:run/id run))
       (= :acceptance-decision (:kind entry))
       (= :receipt-v1 (:acceptance-protocol entry))
       (= (first scope) (str (get-in entry [:intent :intent/tenant-id])))))

(defn- ^{:stratum 0} persist-proof! [svc {:run/keys [id revision] :as run} control-id at state proof]
  (let [event {:event/dimension :control :event/to state :event/at at
               :event/control-id control-id :event/acceptance-proof proof}]
    (anomaly/let-ok [_ (job-run/transition run event)
                     _ (write/require-ready svc)
                     saved (control/write-refusal
                            (write/commit! svc #(injected/called :store store/append-event! (:store svc)
                                                                 id revision event)))]
      (control/status (:job-store/run saved) control-id))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} replay-or-apply! [svc {:job-store/keys [run] :as stored} control-id {:keys [state acceptance-proof]}]
  (let [binding (binding-for stored control-id)]
    (anomaly/let-ok [_ (write/require-ready svc)
                     at (injected/now svc)
                     proof (injected/called :acceptance-proof (:read-acceptance-proof! svc) binding)]
      (case state
        :queued (anomaly/let-ok [answer (if (nil? proof) (application/start-effect! svc stored binding at) proof)]
                  (if (nil? answer)
                    (control/status run control-id)
                    (persist-proof! svc run control-id at :applied answer)))
        :applied (if (and proof (= acceptance-proof proof))
                   (persist-proof! svc run control-id at :verified proof)
                   (control/status run control-id))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} advance! [svc scope run-id control-id]
  (anomaly/let-ok [stored (injected/called :store store/read-run (:store svc) run-id)]
    (let [run (:job-store/run stored)
          entry (get-in run [:run/controls control-id])]
      (cond
        (not (owned? stored scope run-id entry))
        (refusal/error :not-found :anomalies.job-service/unknown-control :not-found {})
        (and (#{:queued :applied} (:state entry))
             (fn? (:read-acceptance-proof! svc))
             (fn? (:apply-acceptance! svc)))
        (replay-or-apply! svc stored control-id entry)
        :else (control/status run control-id)))))

(comment
  (advance! {} [] (random-uuid) (random-uuid)))
