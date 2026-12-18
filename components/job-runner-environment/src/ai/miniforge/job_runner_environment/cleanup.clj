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
(ns ai.miniforge.job-runner-environment.cleanup
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.anomaly.interface :as anomaly]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} retry-window-ms 1000)

(def ^{:stratum 0} retry-pause-ms 50)

(defn ^{:stratum 0} pinned-controller [environment authority]
  (anomaly/let-ok [pin ((:lease-store-pin! authority))]
    (env/pin-lease-controller environment pin)))

(defn ^{:stratum 0} settle-without-lease! [authority id absent?]
  (let [closed ((:close-placement! authority) id)]
    (when (and (map? closed) (not (anomaly/anomaly? closed)) (nil? (:placement/credential-id closed)) (empty? (:placement/renewal-ids closed))
               (or (true? absent?) (true? (:placement/no-acquisition? closed))))
      (let [settled ((:finish-placement! authority) id)]
        (and settled (not (anomaly/anomaly? settled)))))))

(defn- ^{:stratum 0} busy? [result]
  (= :anomalies.execution-grant/admission-busy (anomaly/subtype result)))

(defn ^{:stratum 0} release-partial! [environment acting result]
  (let [lease (get-in result [:anomaly/data :environment/lease])]
    (when (m/validate env/Lease lease)
      (env/finish-cleanup! #(env/release! environment acting lease)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} retry-withdrawal! [revoke! credential-id initial]
  (let [deadline (+ (System/nanoTime) (* 1000000 retry-window-ms))]
    (loop [result initial]
      (if (and (busy? result) (< (System/nanoTime) deadline))
        (do (Thread/sleep retry-pause-ms) (recur (revoke! credential-id)))
        result))))

(defn- ^{:stratum 1} retry-drain! [environment acting lease initial]
  (let [deadline (+ (System/nanoTime) (* 1000000 retry-window-ms))]
    (loop [result initial]
      (if (and (= :outcome/uncertain (:call/outcome result))
               (true? (env/placement-deleted? environment acting lease))
               (< (System/nanoTime) deadline))
        (do (Thread/sleep retry-pause-ms) (recur (env/release! environment acting lease)))
        result))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} finish! [environment authority acting lease credential-id id]
  (env/finish-cleanup!
   (fn []
     (let [pinned (pinned-controller environment authority)
           closed (volatile! nil)
           retained-id (volatile! credential-id)
           release (volatile! nil)
           revoke! (:revoke-credential! authority)
           revoked (try
                     (let [evidence (vreset! closed ((:close-placement! authority) id))]
                       (when-let [digest (:placement/credential-id evidence)] (vreset! retained-id digest))
                       (let [ids (cond-> (or (:placement/renewal-ids evidence) #{}) @retained-id (conj @retained-id))]
                         (mapv (fn [digest] [digest (revoke! digest)]) ids)))
                     (finally
                       (when-not (anomaly/anomaly? pinned)
                         (vreset! release (env/release! pinned acting lease)))))
           final (reduce (fn [all? [digest initial]]
                           (let [result (retry-withdrawal! revoke! digest initial)]
                             (and all? result (not (anomaly/anomaly? result))))) true revoked)
           released (when (and (not (anomaly/anomaly? pinned)) final (not (anomaly/anomaly? final)))
                      (retry-drain! pinned acting lease @release))]
       (when (and (map? @closed) (not (anomaly/anomaly? @closed))
                  (= :outcome/applied (:call/outcome released)))
         (let [settled ((:finish-placement! authority) id)]
           (and settled (not (anomaly/anomaly? settled)))))))))
