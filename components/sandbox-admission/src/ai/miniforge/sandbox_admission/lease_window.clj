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
(ns ai.miniforge.sandbox-admission.lease-window
  "Bind standalone withdrawal to the controller that owns a durable lease."
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.anomaly.interface :as anomaly])
  (:import (java.time Instant)
           (java.util.concurrent.atomic AtomicReference)))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} buffer []
  (AtomicReference. clojure.lang.PersistentQueue/EMPTY))

(defn ^{:stratum 0} buffer? [x]
  (and (instance? AtomicReference x)
       (instance? clojure.lang.PersistentQueue (.get ^AtomicReference x))))

(defn- ^{:stratum 0} capture! [^AtomicReference receipts receipt]
  (loop []
    (let [pending (.get receipts)]
      (when-not (.compareAndSet receipts pending (conj pending receipt))
        (recur)))))

(defn ^{:stratum 0} acknowledge! [^AtomicReference receipts receipt]
  (let [pending (.get receipts)]
    (and (some? receipt) (= receipt (peek pending))
         (.compareAndSet receipts pending (pop pending)))))

(defn- ^{:stratum 0} current? [controller acting lease deadline]
  (try
    (let [live (env/active-lease controller acting lease)
          expires (:environment/expires-at live)]
      (and (not (.isInterrupted (Thread/currentThread)))
           (= lease (:environment/lease live)) (instance? Instant expires)
           (not (.isAfter ^Instant deadline expires))))
    (catch InterruptedException _ (.interrupt (Thread/currentThread)) false)
    (catch Exception _ false)))

(defn- ^{:stratum 0} cancel! [controller acting target]
  (when (= :outcome/applied (:call/outcome (env/cancel! controller acting (:lease target))))
    :applied))

(defn- ^{:stratum 0} gates [{:keys [within-window? withdraw!]} target deadline live?]
  (let [closed? (atom false)
        allowed? (fn [observed]
                   (and (not @closed?) (within-window? observed)
                        (or (live?) (do (reset! closed? true) false))
                        (within-window? observed) (not @closed?)))]
    (when (allowed? target)
      {:within-window? allowed? :withdraw! withdraw!
       :confirm-active! (fn [observed]
                          (when (and (allowed? observed) (not (.isInterrupted (Thread/currentThread))))
                            {:environment/lease (:lease target) :environment/expires-at deadline}))})))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} pinned [{:keys [controller acting expected receipts receipt-limit]}]
  (let [local (assoc controller :controller/emit! (partial capture! receipts))
        bound (and (env/durable-lease-store? controller) (env/pin-lease-controller local expected))
        room? #(< (count (.get ^AtomicReference receipts)) receipt-limit)]
    (when (and bound (not (anomaly/anomaly? bound)))
      {:live? #(and (room?) (current? bound acting %1 %2) (room?))
       :execution! (partial cancel! bound acting)})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} attach [arm {:keys [acting clock preview!] :as ports} target prior]
  (let [{:keys [live? execution!]} (pinned ports)
        window (and execution! (arm target prior {:clock clock :preview! preview! :execution! execution!}))
        lease (:lease target)]
    (when (and window (= (:acting/tenant-id acting) (:lease/tenant-id lease))
               (= (:environment target) (:lease/task-id lease)))
      (gates window target (:expires prior) #(live? lease (:expires prior))))))
