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
(ns ai.miniforge.worker-model.invocation-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.effect-transaction.interface :as effect]
   [ai.miniforge.execution-grant.interface :as grant]
   [ai.miniforge.worker-model.interface :as model]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.nio.file Files]
   [java.nio.file.attribute FileAttribute]
   [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} now (Instant/parse "2026-12-13T08:00:00Z"))

(def ^{:stratum 0} tenant (random-uuid))

(def ^{:stratum 0} principal (random-uuid))

(def ^{:stratum 0} run-id (random-uuid))

(def ^{:stratum 0} task-id (random-uuid))

(def ^{:stratum 0} profile
  {:model/profile :native-codex :model/destination :openai/responses
   :model/id "gpt-5.3-codex" :model/policy-revision "fixture-r1" :model/max-input-chars 120})

(defn- ^{:stratum 0} with-directory [f]
  (let [dir (.toFile (Files/createTempDirectory "model-effect" (make-array FileAttribute 0)))]
    (try
      (f (str dir))
      (finally
        (doseq [entry (reverse (file-seq dir))] (io/delete-file entry))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} fixture [dir & [grant-options]]
  (let [calls (atom [])
        effect-id (random-uuid)
        grant-record (grant/issue (merge {:principal (str principal) :effect-class :effect/spend
                                          :scope {:effect/id effect-id}
                                          :constraints {:constraint/max-count 1}
                                          :delegable? false :expires-at (.plusSeconds now 120)}
                                         grant-options)
                                  now)
        auth {:model/audience :worker/codex-model
              :model/acting {:acting/tenant-id tenant :acting/principal-id principal
                             :acting/established-at (str now)}
              :model/binding {:worker/contract-version "agent-worker/v1"
                              :worker/tenant-id tenant :worker/principal-id principal
                              :worker/run-id run-id :worker/task-id task-id :worker/environment-uid "fixture-uid"
                              :worker/lease-generation 2 :worker/grant-id (:grant/id grant-record)
                              :worker/config-digest (apply str (repeat 64 "a")) :worker/attempt 1}}
        lease {:model/lease {:lease/tenant-id tenant :lease/run-id run-id :lease/task-id task-id
                             :lease/generation 2 :lease/environment-uid "fixture-uid"}
               :model/expires-at (.plusSeconds now 60)}
        request {:model/effect-id effect-id :model/input "Fictional test context"}
        proposal (model/proposal profile auth (:model/input request))
        allowed (effect/sign-envelope {:envelope/id (random-uuid) :envelope/decision :allow})
        tx (effect/propose! dir {:effect-id effect-id :effect-class :effect/spend
                                 :grant-id (:grant/id grant-record) :envelope-id (:envelope/id allowed)
                                 :envelope allowed :proposal proposal} now)
        ports {:effect-directory dir :authenticate! #(when (= :fixture-credential %) auth)
               :clock (constantly now) :current-lease! (constantly lease)
               :current-grant! (constantly grant-record)
               :authorize! (fn [effect-scope input]
                             (= [(assoc proposal :effect/id effect-id) (:model/input request)] [effect-scope input]))
               :generate! (fn [call]
                            (swap! calls conj [(effect/read-record dir effect-id) call])
                            {:model/provider-id "fictional-receipt" :model/output "fictional response"})}]
    (is (= :proposed (:effect/state tx)))
    {:ports ports :lease lease :auth auth :grant grant-record :calls calls :request request}))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-only-the-authorized-exact-call-dispatches
  (with-directory
    (fn [dir]
      (let [{:keys [ports calls request]} (fixture dir)
            id (:model/effect-id request)
            result (model/invoke! ports profile :fixture-credential request)
            [[claimed dispatched]] @calls
            stable (effect/read-record dir id)]
        (is (= {:model/provider-id "fictional-receipt" :model/output "fictional response"
                :model/effect-id id} result))
        (is (= :committing (:effect/state claimed)))
        (is (= {:model/destination :openai/responses :model/id (:model/id profile)
                :model/input (:model/input request)} dispatched))
        (is (= :succeeded (:effect/state stable)))
        (is (= {:model/provider-id "fictional-receipt"} (:effect/observed stable)))
        (is (not (re-find #"Fictional test context|fictional response" (pr-str stable))))
        (is (anomaly/anomaly? (model/invoke! ports profile :fixture-credential request)))
        (is (= 1 (count @calls)))))))

(deftest ^{:stratum 2} test-typed-fields-and-exact-intent-cannot-be-widened
  (with-directory
    (fn [dir]
      (let [{:keys [ports auth request calls]} (fixture dir)
            invoke #(model/invoke! %1 %2 %3 %4)]
        (doseq [changed [(assoc request :role "owner")
                         (assoc request :model/input (apply str (repeat 121 "x")))
                         (assoc request :model/input (str (char 0xD800)))]]
          (is (= :invalid-input (:anomaly/type (invoke ports profile :fixture-credential changed)))))
        (doseq [changed [(assoc request :model/input "altered") (assoc request :model/effect-id (random-uuid))]]
          (is (= :unauthorized (:anomaly/type (invoke ports profile :fixture-credential changed)))))
        (is (= :invalid-input (:anomaly/type (invoke ports (assoc profile :model/destination :other)
                                                    :fixture-credential request))))
        (is (= :unauthorized (:anomaly/type (invoke ports (assoc profile :model/policy-revision "later")
                                                    :fixture-credential request))))
        (is (= :unauthorized (:anomaly/type (invoke ports profile :copied-credential request))))
        (doseq [wrong [(assoc auth :model/audience :job/submit)
                       (assoc-in auth [:model/binding :worker/principal-id] (random-uuid))
                       (assoc-in auth [:model/binding :worker/run-id] (random-uuid))]]
          (is (= :unauthorized (:anomaly/type (invoke (assoc ports :authenticate! (constantly wrong))
                                                      profile :fixture-credential request)))))
        (is (= :proposed (:effect/state (effect/read-record dir (:model/effect-id request)))))
        (is (empty? @calls))))))

(deftest ^{:stratum 2} test-recheck-current-lease-policy-and-grant-before-provider
  (doseq [scenario [:stale :expired :principal :policy :policy-outage :grant]]
    (testing (name scenario)
      (with-directory
        (fn [dir]
          (let [{:keys [ports auth lease grant calls request]} (fixture dir)
                changed (case scenario
                          :stale (assoc ports :current-lease! (constantly (assoc-in lease [:model/lease :lease/generation] 3)))
                          :expired (assoc ports :current-lease! (constantly (assoc lease :model/expires-at now)))
                          :principal (assoc ports :authenticate!
                                            (constantly (assoc-in auth [:model/acting :acting/principal-id] (random-uuid))))
                          :policy (assoc ports :authorize! (constantly false))
                          :policy-outage (assoc ports :authorize! (fn [& _] (throw (ex-info "unavailable" {}))))
                          :grant (assoc ports :current-grant! (constantly (grant/revoke grant :revocation/operator now))))
                answer (model/invoke! changed profile :fixture-credential request)]
            (is (or (anomaly/anomaly? answer) (= :failed (:effect/state answer))))
            (is (empty? @calls))))))))

(deftest ^{:stratum 2} test-unscoped-and-unenforceable-grants-refuse
  (doseq [options [{:scope {}}
                   {:constraints {:constraint/max-cost-usd 1}}
                   {:constraints {:constraint/max-tokens 100}}]]
    (with-directory
      (fn [dir]
        (let [{:keys [ports request calls]} (fixture dir options)]
          (is (= :unauthorized (:anomaly/type (model/invoke! ports profile :fixture-credential request))))
          (is (= :proposed (:effect/state (effect/read-record dir (:model/effect-id request)))))
          (is (empty? @calls)))))))

(deftest ^{:stratum 2} test-provider-loss-retains-the-effect-without-repeating-it
  (with-directory
    (fn [dir]
      (let [{:keys [ports request calls]} (fixture dir)
            id (:model/effect-id request)
            deliver! (:generate! ports)
            failing (assoc ports :generate! (fn [call] (deliver! call) (throw (ex-info "private response" {}))))
            result (model/invoke! failing profile :fixture-credential request)
            stable (effect/read-record dir id)]
        (is (= [id :unknown-outcome] ((juxt :effect/id :effect/state) result)))
        (is (= stable result))
        (is (not (re-find #"private response" (pr-str stable))))
        (is (anomaly/anomaly? (model/invoke! ports profile :fixture-credential request)))
        (is (= 1 (count @calls)))))))

(comment (test-only-the-authorized-exact-call-dispatches))
