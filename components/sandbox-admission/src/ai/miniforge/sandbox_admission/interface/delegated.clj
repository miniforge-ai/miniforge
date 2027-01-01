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
(ns ai.miniforge.sandbox-admission.interface.delegated
  "API surface class 1. Check one pending standalone execution under the service fence."
  (:require
   [ai.miniforge.sandbox-admission.delegation-schema :as schema]
   [ai.miniforge.resource-cleanup.interface :as cleanup]
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.sandbox-admission.intent :as intent]
   [ai.miniforge.sandbox-admission.interface :as admission]
   [ai.miniforge.sandbox-admission.interface.approval :as review]
   [slingshot.slingshot :refer [try+]])
  (:import (java.security MessageDigest)
           (java.time Instant)
           (java.util.concurrent.locks ReentrantLock)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} monotonic [clock]
  (let [previous (volatile! Instant/MIN)]
    (fn []
      (let [at (clock)]
        (vreset! previous (when (and @previous (instance? Instant at)
                                     (not (.isBefore ^Instant at @previous)))
                            at))))))

(defn- ^{:stratum 0} deadline [now {:keys [until child approval]} limits]
  (let [limit (first (sort (conj limits until (:expires child) (:expires approval))))]
    (when (and (instance? Instant now) (.isBefore ^Instant now limit)) {:admission/expires-at limit})))

(defn- ^{:stratum 0} held? [lock]
  (and (instance? ReentrantLock lock) (.isHeldByCurrentThread ^ReentrantLock lock)
       (not (.isInterrupted (Thread/currentThread)))))

(defn- ^{:stratum 0} independent? [{:keys [scope order owner recipient]} {:keys [snapshot approval]} claim now]
  (let [{:keys [worker reviewer]} approval
        basis (merge (select-keys order [:operation :task :attempt])
                     (select-keys scope [:revision :mapping-revision]) {:transaction (:intent claim)})]
    (and (= (:tenant scope) (:tenant snapshot))
         (= owner (select-keys reviewer [:principal :kind :session]))
         (= recipient (select-keys worker [:principal :kind :session]))
         (review/independent? snapshot basis worker reviewer approval now))))

(defn- ^{:stratum 0} held-claim? [{:keys [reservations clock]} context {:keys [root child]}]
  (= :held (admission/check-execution! reservations context root child clock)))

(defn- ^{:stratum 0} permitted? [checker {:keys [scope owner recipient]} {:keys [operator agent snapshot approval object]}]
  (let [{:keys [tenant project environment action]} scope
        creator (get-in approval [:reviewer :controller])
        expected {:kind :sandbox/environment :tenant tenant :project project :id environment :creator [:tenant creator]}]
    (and (intent/plain? object) (= expected object)
         (schema/identified? owner operator tenant) (schema/identified? recipient agent tenant)
         (= :allow (checker snapshot operator action object))
         (= :allow (checker snapshot agent action object)))))

(defn ^{:stratum 0} target-digest
  "Bind the child scope to the exact access window target, including installation,
   owner session, run, workload identity and generation. Supply trusted records only."
  [target]
  (when (schema/target? target)
    (let [data (signing/canonical-bytes [:sandbox/delegated-target-v1 target])]
      (format "%064x" (BigInteger. 1 (.digest (MessageDigest/getInstance "SHA-256") data))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} approved? [{:keys [checker expected-intent]} {:keys [scope owner] :as context}
                                {:keys [root child target policy authorized? until] :as facts} now]
  (let [{:keys [claim]} (admission/execution-allocation context root child now)
        lease (:lease target)]
    (and claim (= #{:root :child :approval :target :policy :authorized? :until :operator :agent :snapshot :object} (set (keys facts)))
         (= expected-intent (:intent claim))
         (not= (:principal owner) (:session owner)) (not= (:principal (:recipient context)) (:session (:recipient context)))
         (true? authorized?) (instance? Instant until) (.isBefore ^Instant now until)
         (= policy (:policy scope)) (= (:lease scope) (target-digest target))
         (= (:session owner) (:session target)) (= (:tenant scope) (:lease/tenant-id lease))
         (= (:environment scope) (:environment target) (:lease/task-id lease))
         (independent? context facts claim now)
         (permitted? checker context facts))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} confirm!
  "Trusted host only. Hold the authority and reservation fence through dispatch.
   Supply the authenticated context with recomputed order, live checker and
   :expected-intent from the original durable reservation claim.
   current! must verify the two grants and approval, ownership, session, policy,
   stop state and authority freshness for that exact context. Use the armed
   window's confirm-active! and the original pinned reservation store.
   Return only a deadline for the effect admission check. Never cache it.
   This neither claims an effect nor permits provisioning, retries or settlement."
  [{:keys [fence clock checker current! confirm-active!] :as ports} context]
  (try+
    (let [ready (and (held? fence) (intent/plain? context) (every? fn? [clock checker current! confirm-active!]))
          sample! (monotonic clock)
          guarded (assoc ports :clock sample!)
          before (when ready (sample!))
          facts (when (instance? Instant before) (current! context))
          target (:target facts)
          active (when (and (intent/plain? facts) (approved? ports context facts before)
                            (held-claim? guarded context facts) (deadline (sample!) facts []) (held? fence))
                   (confirm-active! target))
          expires (:environment/expires-at active)
          fresh (when (and (intent/plain? active) (instance? Instant expires) (= (:lease target) (:environment/lease active))
                           (held? fence) (held-claim? guarded context facts))
                  (current! context))
          now (when (and (intent/plain? fresh) (= (dissoc facts :until) (dissoc fresh :until))
                         (approved? ports context fresh before))
                (sample!))]
      (when (and (instance? Instant now) (held? fence) (not (.isBefore ^Instant now before)))
        (deadline now facts [expires (:until fresh)])))
    (catch Object _
      (let [cause (cleanup/fatal-cause (:throwable &throw-context))]
        (cond
          (instance? Error cause) (throw cause)
          (instance? InterruptedException cause) (.interrupt (Thread/currentThread))
          :else nil)))))

(comment (target-digest nil))
