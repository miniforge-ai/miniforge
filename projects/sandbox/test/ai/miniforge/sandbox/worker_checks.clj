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
   [ai.miniforge.effect-transaction.interface :as effect]
   [ai.miniforge.sandbox-admission.interface :as admission]
   [ai.miniforge.sandbox.service-fixtures :as fx]
   [ai.miniforge.sandbox.worker-fixtures :as w]
   [clojure.test :refer [is]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} legacy! [{:keys [ports target fence]} id]
  (let [read! #(effect/read-record (str (:directory ports) "/effects") id)
        tx (read!)
        prepared {:operation-id id :grant-id (:effect/grant-id tx)}
        basis (admission/provision-input! ports fx/context id)
        live (assoc (w/plan target basis) :request (:request basis) :operation-id id :context fx/context)
        inspect! (fn [check!] (check! live))
        forbidden (fn [_] (is false "legacy dispatch bypassed the journal"))]
    (is (= :proposed (:effect/state tx)))
    (.lock fence)
    (try
      (is (= :unauthorized (:anomaly/type (admission/commit-provision! ports prepared inspect! forbidden forbidden))))
      (finally (.unlock fence)))
    (is (= tx (read!)))))

(defn ^{:stratum 0} crash! [launch? acquire!]
  (let [commit! effect/commit-guarded!
        crash (fn [dir tx clock admit! run!]
                (let [claimed? (atom false)
                      after (fn [claim!] (let [x (admit! claim!)] (reset! claimed? true) x))
                      ;; At the post-claim clock boundary, optionally run the real launch path.
                      ;; Simulate process loss before the commit can persist a result.
                      at #(if @claimed?
                            (do (when launch? (run! (effect/read-record dir (:effect/id tx))))
                                (throw (java.io.IOException.)))
                            (clock))]
                  (commit! dir tx at after run!)))]
    (with-redefs [effect/commit-guarded! crash] (acquire!))))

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

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} observe-launch [scenario launched events target fence]
  (let [evidence (partial evidence-for target)
        start (partial launch! launched events fence)
        inspect (partial observe! scenario fence launched evidence)]
    {:start! start :observe! inspect :evidence evidence}))

(defn ^{:stratum 1} authority [scenario calls id fence resolve-plan]
  (let [current (partial current! scenario calls id fence)
        resolve-live (partial resolve! scenario calls resolve-plan)]
    {:current! current :resolve! resolve-live}))

(comment (authority :success (atom 0) (random-uuid) nil identity))
