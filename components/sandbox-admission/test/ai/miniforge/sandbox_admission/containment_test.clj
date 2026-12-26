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
(ns ai.miniforge.sandbox-admission.containment-test
  (:require
   [ai.miniforge.sandbox-admission.interface.containment :as fence]
   [clojure.test :refer [deftest is]])
  (:import (java.time Instant)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} now (Instant/parse "2026-01-01T00:00:00Z"))

(def ^{:stratum 0} target
  {:installation (random-uuid) :environment (random-uuid) :session (random-uuid)
   :lease {:lease/tenant-id (random-uuid) :lease/run-id (random-uuid)
           :lease/task-id (random-uuid) :lease/environment-uid "uid-one" :lease/generation 2}})

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} prior
  {:decision (random-uuid) :target target :action :withdraw-access
   :issued now :expires (.plusSeconds now 30)})

(defn- ^{:stratum 1} ports [calls]
  {:clock (constantly now)
   :execution! #(do (swap! calls conj [:execution %]) :applied)
   :preview! #(do (swap! calls conj [:preview %]) :applied)})

(def ^{:stratum 1} mismatches
  (concat (for [k [:installation :environment :session]] (assoc target k (random-uuid)))
          (for [k [:lease/tenant-id :lease/run-id :lease/task-id]]
            (assoc-in target [:lease k] (random-uuid)))
          [(assoc-in target [:lease :lease/environment-uid] "uid-two")
           (assoc-in target [:lease :lease/generation] 3)
           (assoc target :unexpected true) (sorted-map "invalid" 1) nil]))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} independent-prior-required
  (let [p (ports (atom []))]
    (is (fn? (:within-window? (fence/arm target prior p))))
    (doseq [bad [(dissoc p :execution!) (dissoc p :preview!) (assoc p :delete! identity)
                 (assoc p :clock (constantly nil)) (assoc p :clock (constantly (:expires prior)))]]
      (is (nil? (fence/arm target prior bad))))
    (doseq [bad [nil (dissoc prior :decision) (assoc prior :issued (.plusSeconds now 1))
                 (assoc prior :action :delete) (assoc prior :action :execute)]]
      (is (nil? (fence/arm target bad p))))))

(deftest ^{:stratum 2} no-audit-acknowledgement-needed
  (doseq [cause [:expiry :revocation :release :authority-lost]]
    (let [calls (atom [])
          {:keys [within-window? withdraw!]} (fence/arm target prior (ports calls))]
      (is (true? (within-window? target)))
      (let [debt (withdraw! target cause)]
        (is (false? (within-window? target)))
        (is (= [[:execution target] [:preview target]] @calls))
        (is (= {:prior prior :trigger cause :execution :applied :preview :applied
                :audit :pending} debt))))))

(deftest ^{:stratum 2} even-a-stale-binding-closes-locally
  (doseq [bad mismatches]
    (let [calls (atom [])
          p (ports calls)
          {:keys [within-window? withdraw!]} (fence/arm target prior p)]
      (is (nil? (fence/arm target (assoc prior :target bad) p)))
      (is (false? (within-window? bad)))
      (let [debt (withdraw! bad :revocation)]
        (is (= [:unconfirmed :unconfirmed :pending] (mapv debt [:execution :preview :audit])))
        (is (false? (within-window? target)))
        (is (empty? @calls))))))

(deftest ^{:stratum 2} expiry-fences-both-paths-even-after-rollback
  (doseq [bad [(:expires prior) (.minusSeconds now 1) :unavailable nil]]
    (let [at (atom now)
          calls (atom [])
          p (assoc (ports calls) :clock #(deref at))
          {:keys [within-window? withdraw!]} (fence/arm target prior p)]
      (is (true? (within-window? target)))
      (reset! at bad)
      (is (false? (within-window? target)))
      (is (nil? (fence/arm target prior p)))
      (reset! at now)
      (is (false? (within-window? target)))
      (is (= :applied (:execution (withdraw! target :expiry))))
      (is (= 2 (count @calls))))))

(deftest ^{:stratum 2} independently-observed-stops
  (let [seen (atom [])
        reader (atom nil)
        fail! (fn [_]
                (swap! seen conj ((deref reader) target))
                (throw (ex-info "private" {})))
        p (assoc (ports seen) :execution! fail!)
        {:keys [within-window? withdraw!]} (fence/arm target prior p)]
    (reset! reader within-window?)
    (let [debt (withdraw! target :release)]
      (is (= [false [:preview target]] @seen))
      (is (= {:prior prior :trigger :release :execution :unknown :preview :applied
              :audit :pending} debt)))
    (doseq [[reply result] [[:refused :refused] [nil :unknown] [true :unknown] [{} :unknown]]]
      (let [gate (fence/arm target prior (assoc p :preview! (constantly reply)))]
        (reset! reader (:within-window? gate))
        (is (= result (:preview ((:withdraw! gate) target :authority-lost))))))))

(deftest ^{:stratum 2} invalid-trigger-denies-without-mutation
  (let [calls (atom [])
        {:keys [withdraw! within-window?]} (fence/arm target prior (ports calls))]
    (is (= :invalid (:trigger (withdraw! target :delete))))
    (is (empty? @calls))
    (is (false? (within-window? target)))))

(deftest ^{:stratum 2} a-closed-window-does-not-query-the-clock
  (let [samples (atom 0)
        p (assoc (ports (atom [])) :clock #(do (swap! samples inc) now))
        {:keys [withdraw! within-window?]} (fence/arm target prior p)]
    (withdraw! nil :authority-lost)
    (is (false? (within-window? target)))
    (is (= 1 @samples))))

(deftest ^{:stratum 2} interrupted-execution-stop-still-attempts-preview
  (let [p {:clock (constantly now)
           :execution! (fn [_] (throw (InterruptedException.)))
           :preview! (fn [_] (if (.isInterrupted (Thread/currentThread)) :refused :applied))}
        {:keys [withdraw!]} (fence/arm target prior p)
        result (withdraw! target :revocation)
        interrupted? (Thread/interrupted)]
    (is interrupted?)
    (is (= :unknown (:execution result)))
    (is (= :applied (:preview result)))))

(deftest ^{:stratum 2} rollback-inside-window-closes-permanently
  (doseq [start [now (.plusSeconds now 20)]]
    (let [at (atom start)
          p (assoc (ports (atom [])) :clock #(deref at))
          {:keys [within-window?]} (fence/arm target prior p)]
      (when (= start now)
        (reset! at (.plusSeconds now 20))
        (is (true? (within-window? target)))
        (is (true? (within-window? target))))
      (reset! at (.plusSeconds now 10))
      (is (false? (within-window? target)))
      (reset! at (.plusSeconds now 25))
      (is (false? (within-window? target))))))
