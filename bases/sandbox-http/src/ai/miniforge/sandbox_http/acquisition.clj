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
(ns ai.miniforge.sandbox-http.acquisition
  "API surface class 1. Bind a create worker to its local environment controller."
  (:require
   [ai.miniforge.agent-environment.interface :as environment]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.resource-cleanup.interface :as cleanup]
   [ai.miniforge.sandbox-http.response :as response]
   [slingshot.slingshot :refer [try+]])
  (:import (java.util.concurrent.locks ReentrantLock)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} held? [^ReentrantLock fence]
  (and (.isHeldByCurrentThread fence) (not (.isInterrupted (Thread/currentThread)))))

(defn- ^{:stratum 0} connect [ports {:keys [provider leases expected persist! emit!]}]
  (let [options {:provider provider :clock (:clock ports) :ledger (ledger/file-ledger leases)
                 :emit! emit! :persist! persist!}]
    (anomaly/let-ok [controller (environment/create-stored-controller (:directory ports) options)]
      (environment/pin-lease-controller controller expected))))

(defn- ^{:stratum 0} matches? [{:keys [target acting]} {:sandbox/keys [environment intent] :as proposal}]
  (and (= target (:sandbox/target proposal))
       (= (:acting/tenant-id acting) (:environment/tenant-id environment) (get-in intent [:actor :tenant]))
       (= (:acting/principal-id acting) (:environment/principal-id environment) (get-in intent [:actor :principal]))
       (= :isolation/shared-kernel (:environment/isolation environment))
       (not (contains? environment :environment/placement-id))
       (not (contains? environment :environment/namespace-key?))))

(defn- ^{:stratum 0} observe! [probe! {:keys [pending grant-id proposal]}]
  (when (delay? pending)
    (when-let [lease (:environment/lease @pending)]
      (let [observed (probe! grant-id proposal)]
        (when (= lease (:lease observed)) observed)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} start! [fence ports {:keys [acting] :as runtime} grant-id proposal]
  (when (and (held? fence) (uuid? grant-id) (matches? runtime proposal))
    (let [controller (connect ports runtime)
          issued (grant/confirmed-issuance! (:directory ports) grant-id)]
      (when (and (not (anomaly/anomaly? controller)) (= grant-id (:grant/id issued)) (held? fence))
        ;; Preflight refusal or a confirmed release without submission rules out a launch.
        (let [pending (environment/start-initial-acquisition! controller acting issued (:sandbox/environment proposal))]
          (when-not (and (anomaly/anomaly? pending)
                         (or (true? (get-in pending [:anomaly/data :environment/pre-reservation?]))
                             (true? (get-in pending [:anomaly/data :environment/not-submitted?]))))
            {:grant-id grant-id :proposal proposal :pending pending}))))))

(defn- ^{:stratum 1} inspect! [ports {:keys [acting target] :as runtime} grant-id proposal]
  (when (matches? runtime proposal)
    (let [controller (connect ports runtime)
          lease (when-not (anomaly/anomaly? controller)
                  (:environment/lease (environment/observe-initial-acquisition
                                       controller acting grant-id (:sandbox/environment proposal))))]
      (when (= 1 (:lease/generation lease))
        {:lease lease :target target :correlation (get-in proposal [:sandbox/intent :correlation])}))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} attach
  "Supply trusted provider settings and acting context for the current target.
   Protect the grant directory and acknowledged lease store throughout.
   Probe only through the matching recovery worker. An active lease does
   not establish application readiness or permission to execute."
  [worker runtime]
  (try+
    (let [ports (when (response/plain? worker) (:ports worker))]
      (when (and (response/plain? ports) (response/plain? runtime)
                 (instance? ReentrantLock (:fence worker))
                 (uuid? (:target worker)) (= (:target worker) (:target runtime))
                 (uuid? (:tenant worker)) (= (:tenant worker) (get-in runtime [:acting :acting/tenant-id]))
                 (uuid? (get-in runtime [:acting :acting/principal-id]))
                 (= :file (get-in runtime [:expected :ledger/kind]))
                 (string? (:leases runtime)) (.isAbsolute (java.io.File. ^String (:leases runtime)))
                 (not (anomaly/anomaly? (connect ports runtime))))
        (let [probe! (partial inspect! ports runtime)
              observe (partial observe! probe!)]
          (assoc worker :start! (partial start! (:fence worker) ports runtime) :observe! observe :probe! probe!))))
    (catch Object _
      (let [fatal (cleanup/fatal-cause (:throwable &throw-context))]
        (cond
          (instance? Error fatal) (throw fatal)
          (instance? InterruptedException fatal) (.interrupt (Thread/currentThread)))))))

(comment (attach {} {}))
