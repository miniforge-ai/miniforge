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
(ns ai.miniforge.sandbox-admission.cleanup
  "Require independent removal evidence for one previously fenced standalone target."
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.anomaly.interface :as anomaly])
  (:import (java.time Instant)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} clock-guard [{:keys [issued expires]} clock]
  ;; A backward sample closes the window for the rest of this attempt.
  (let [latest (atom issued)
        advance (fn [prior at]
                  (when (and prior (instance? Instant at) (not (.isBefore at prior)) (.isBefore at expires))
                    at))]
    (fn [] (some? (swap! latest advance (clock))))))

(defn- ^{:stratum 0} observe! [read! target]
  (let [query {:target target :challenge (random-uuid)}
        response (read! query)]
    (when (and (map? response) (not (record? response)) (not (sorted? response))
               (uuid? (:observation response))
               (= (dissoc response :status :observation) query))
      response)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} remove! [controller {:keys [record! acting] :as ports} target permit seen current?]
  (let [intent {:decision (:decision permit) :target target :observation (:observation seen)
                :challenge (random-uuid)}
        receipt (record! intent)]
    (when (and (map? receipt) (not (sorted? receipt)) (not (record? receipt))
               (= receipt intent) (current?)
               (= :outcome/applied (:call/outcome (env/release-if! controller acting (:lease target) current?))))
      (observe! (:observe! ports) target))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} reconcile! [{:keys [controller expected acting clock] :as ports} target permit]
  (try
    (let [current? (clock-guard permit clock)]
      (or
       (when (and (= target (:target permit)) (= (:owner target) (:acting/principal-id acting))
                  (= (get-in target [:lease :lease/tenant-id]) (:acting/tenant-id acting))
                  (env/durable-lease-store? controller) (current?))
         (let [bound (env/pin-lease-controller controller expected)]
           (when-not (anomaly/anomaly? bound)
             (let [seen (observe! (:observe! ports) target)
                   after (case (:status seen)
                           :absent seen
                           :withdrawn (when (current?)
                                        (remove! bound ports target permit seen current?))
                           nil)]
               (when (and (= :absent (:status after))
                          (or (= :absent (:status seen))
                              (not= (:observation seen) (:observation after))))
                 {:cleanup :confirmed :observation (:observation after)})))))
       {:cleanup :unknown}))
    (catch InterruptedException _ (.interrupt (Thread/currentThread)) {:cleanup :unknown})
    (catch Exception _ {:cleanup :unknown})))
