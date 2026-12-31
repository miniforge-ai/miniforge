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
(ns ai.miniforge.sandbox.worker-checks
  "Capture provider and authority checks during standalone create tests."
  (:require
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.sandbox-http.worker :as worker]
   [ai.miniforge.sandbox.service-fixtures :as fx]
   [ai.miniforge.sandbox.worker-fixtures :as w]
   [clojure.test :refer [is]])
  (:import (java.util.concurrent Semaphore)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} evidence-for [target proposal]
  (let [record (:sandbox/intent proposal)
        lease {:lease/tenant-id fx/tenant :lease/run-id (:environment-run record)
               :lease/task-id (:environment-task record) :lease/environment-uid "demo" :lease/generation 1}]
    {:target target :correlation (:correlation record) :lease lease}))

(defn- ^{:stratum 0} launch! [launched events fence grant-id proposal]
  (is (uuid? grant-id))
  (is (.isHeldByCurrentThread fence))
  (is (= ["sandbox.requested" "sandbox.decided" "sandbox.transition"] (mapv #(get % "type") (events))))
  (swap! launched conj proposal)
  :handle)

(defn- ^{:stratum 0} observe! [scenario fence launched evidence handle]
  (is (= :handle handle))
  (is (not (.isLocked fence)))
  (when (= :success scenario) (evidence (first @launched))))

(defn- ^{:stratum 0} fail-store! [attach runtime cause]
  (with-redefs [ledger/file-ledger (fn [_] (throw (java.util.concurrent.ExecutionException. cause)))]
    (attach runtime)))

(defn- ^{:stratum 0} current! [scenario calls id fence op]
  (is (= id op))
  (is (.isHeldByCurrentThread fence))
  (case [(swap! calls inc) scenario]
    [1 :stopped] nil
    [2 :replaced] (assoc fx/context :session (random-uuid))
    [3 :new-revision] (update-in fx/context [:snapshot :revision] inc)
    [3 :withdrawn] (assoc fx/context :snapshot (fx/permissions [:sandbox/read]))
    fx/context))

(defn- ^{:stratum 0} resolve! [scenario calls resolve-plan basis]
  (let [live (resolve-plan basis)]
    (case [@calls scenario]
      [3 :policy-change] (assoc live :policy :deny)
      [3 :plan-change] (assoc-in live [:environment :environment/limits :limits/cpu-millicores] 200)
      [3 :expired] (assoc-in (assoc live :expires-at w/epoch) [:environment :environment/expires-at] w/epoch)
      live)))

(defn- ^{:stratum 0} probe-unlocked! [config probe! proposal]
  (is (not (.isHeldByCurrentThread (:fence config))))
  (probe! proposal))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} observe-launch [scenario launched events target fence]
  (let [evidence (partial evidence-for target)
        start (partial launch! launched events fence)
        inspect (partial observe! scenario fence launched evidence)]
    {:start! start :observe! inspect :evidence evidence}))

(defn ^{:stratum 1} reject-invalid! [attach runtime ports]
  (doseq [bad [(assoc runtime :target (random-uuid))
               (assoc-in runtime [:acting :acting/tenant-id] (random-uuid))
               (assoc runtime :expected (:expected ports))
               (assoc runtime :leases (str (:leases runtime) "-replacement"))]]
    (is (nil? (attach bad))))
  (let [fail! (partial fail-store! attach runtime)]
    (is (thrown-with-msg? AssertionError #"store" (fail! (AssertionError. "store"))))
    (let [result (fail! (InterruptedException.))
          interrupted? (Thread/interrupted)]
      (is interrupted?)
      (is (nil? result)))))

(defn ^{:stratum 1} authority [scenario calls id fence resolve-plan]
  (let [current (partial current! scenario calls id fence)
        resolve-live (partial resolve! scenario calls resolve-plan)]
    {:current! current :resolve! resolve-live}))

(defn ^{:stratum 1} recover! [attach runtime config attached facts id]
  (let [recover! (partial probe-unlocked! config (:probe! (attach runtime)))
        recovery (assoc attached :probe! recover!)
        offline (assoc-in recovery [:journal :gate] (Semaphore. 0))]
    (is (= :unconfirmed (worker/recover! offline facts)))
    (is (= :acquired (worker/recover! recovery facts)))
    (let [snapshot ((:snapshot! config) id)]
      (is (= [4 "seeding"] [(:position snapshot) (:state snapshot)])))))

(comment (authority :success (atom 0) (random-uuid) nil identity))
