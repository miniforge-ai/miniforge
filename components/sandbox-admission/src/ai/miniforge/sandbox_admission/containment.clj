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
(ns ai.miniforge.sandbox-admission.containment
  "One irreversible local stop per standalone access window."
  (:import (java.time Instant)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} sample [f]
  (try (f)
       (catch InterruptedException _ (.interrupt (Thread/currentThread)) nil)
       (catch Exception _ nil)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} current? [{:keys [issued expires]} clock]
  (let [at (sample clock)]
    (and (instance? Instant at) (not (.isBefore at issued)) (.isBefore at expires))))

(defn- ^{:stratum 1} attempt! [stop! target]
  ;; Give each bounded stop a chance even if the other one was interrupted.
  (let [interrupted? (Thread/interrupted)]
    (try
      (case (sample #(stop! target))
        :applied :applied
        :refused :refused
        :unknown)
      (finally (when interrupted? (.interrupt (Thread/currentThread)))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} arm [target prior {:keys [clock execution! preview!]}]
  (when (and (= target (:target prior)) (current? prior clock))
    (let [closed? (atom false)]
      {:close! #(reset! closed? true)
       :within? (fn [observed]
                  (when-not (or @closed? (current? prior clock)) (reset! closed? true))
                  (and (= target observed) (not @closed?)))
       :withdraw! (fn [observed cause]
                    (let [matched? (= target observed)
                          stop! #(if matched? (attempt! % target) :unconfirmed)
                          execution (stop! execution!)
                          preview (stop! preview!)]
                      {:prior prior :trigger cause :audit :pending
                       :execution execution :preview preview}))})))
