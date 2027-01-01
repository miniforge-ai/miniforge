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
(ns ai.miniforge.sandbox-http.orders-access
  "API surface class 1. Confirm current delivery authority under the local service fence."
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.sandbox-admission.interface :as admission]
   [ai.miniforge.sandbox-lifecycle.interface.cancellation :as cancel])
  (:import (java.time Instant)
           (java.util.concurrent.atomic AtomicLong)
           (java.util.concurrent.locks ReentrantLock)))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} held? [fence]
  (and (instance? ReentrantLock fence) (.isHeldByCurrentThread ^ReentrantLock fence)
       (not (.isInterrupted (Thread/currentThread)))))

(defn ^{:stratum 0} unchanged? [{:keys [authority-revision revision]}]
  (and (instance? AtomicLong authority-revision) (pos-int? revision)
       (= revision (.get ^AtomicLong authority-revision))))

(defn ^{:stratum 0} running? [service ticket]
  (= :clear (cancel/state! service (:operation ticket))))

(defn ^{:stratum 0} time-left? [{:keys [source destination deadline]}]
  (let [timeout (get-in destination [:spec :timeout-ms])]
    (and (instance? Instant deadline) (pos-int? timeout)
         (every? #(.isBefore (.plusMillis ^Instant ((get-in % [:service :ports :clock])) timeout) deadline)
                 [source destination]))))

(defn- ^{:stratum 0} candidate! [{:keys [target tenant live!]} ticket]
  (let [{:keys [operation]} ticket]
    (when (and (uuid? operation) (= target (:target ticket)) (= tenant (:tenant ticket)))
      (live! operation))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} permitted? [{:keys [ports fence allowed?] :as service} {:keys [binding pod timeout-ms]} action]
  (let [paired? (contains? service :peer-fence)
        locked? #(and (held? fence) (or (not paired?) (held? (:peer-fence service)))
                      (or (and (not paired?) (not (contains? service :authority)))
                          (unchanged? (:authority service))))
        ticket (:ticket binding)
        live (when (and (locked?) (running? service ticket) (locked?)) (candidate! service ticket))
        deadline (if paired? (get-in service [:authority :deadline]) (:expires-at live))]
    (when (and live (locked?) (= (:operation ticket) (:operation-id live))
               (= binding (admission/delivery-binding! ports live)) (locked?)
               (instance? Instant deadline) (not (.isAfter ^Instant deadline (:expires-at live)))
               (true? (allowed? action binding pod)) (locked?) (running? service ticket) (locked?)
               (.isBefore (.plusMillis ^Instant ((:clock ports)) timeout-ms) deadline)
               (or (not paired?) (time-left? (:authority service))) (locked?))
      live)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} current! [{:keys [acting controller] :as service} {:keys [binding pod] :as spec} action]
  (when-let [live (permitted? service spec action)]
    (let [{:keys [lease grant-id]} binding
          observed (env/initial-acquisition controller acting grant-id (:environment live))]
      (when (and (= lease (:environment/lease observed)) (= pod (:environment/workload-uid observed))
                 (= live (permitted? service spec action)))
        live))))
