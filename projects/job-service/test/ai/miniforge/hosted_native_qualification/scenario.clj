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
(ns ai.miniforge.hosted-native-qualification.scenario
  "Operator-side happy-path probe of the authenticated hosted service."
  (:refer-clojure :exclude [run!])
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.hosted-native-qualification.probe :as probe]
   [ai.miniforge.job-contract.interface :as contract]
   [ai.miniforge.job-service.interface :as service]
   [ai.miniforge.qualification.interface :as qualification]
   [malli.core :as m]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} criteria
  [{:criterion/id :submission :criterion/description "Authenticated submission and same-key replay name one run"}
   {:criterion/id :execution :criterion/description "The service records one completed execution attempt"}
   {:criterion/id :fixture :criterion/description "The independently observed fixture and service artifact match the expected bytes"}
   {:criterion/id :native :criterion/description "Correlated native session, guest, governed tool and usage receipts"}
   {:criterion/id :cleanup :criterion/description "Target verifies release and placement credential withdrawal"}])

(def ^{:stratum 0} config-schema
  [:map {:closed true}
   [:mode [:enum :live :synthetic]]
   [:configuration-sha256 contract/Sha256Hex]
   [:profile-sha256 contract/Sha256Hex]
   [:factory-sha256 contract/Sha256Hex]
   [:timeout-ms [:int {:min 1}]]])

(defn- ^{:stratum 0} service-rows [{:keys [ports material!] :as target} f timeout-ms run-id]
  (let [svc (service/service ports)
        key (:idempotency-key f)
        body (contract/write-value contract/SubmitRequest
                                   {:api-version "1.0" :workflow {:id "native-qualification" :version "1.0.0"}
                                    :inputs {"task" (:task f)}})
        first-answer (when-not (anomaly/anomaly? svc) (probe/attempt #(probe/submit svc material! key body)))
        first-id (get-in first-answer [:job-service/job :run-id])
        _ (reset! run-id first-id)
        replay (when-not (anomaly/anomaly? svc) (probe/attempt #(probe/submit svc material! key body)))
        replay-id (get-in replay [:job-service/job :run-id])
        id (or first-id replay-id)
        same? (and (uuid? first-id) (= first-id replay-id) (true? (:job-service/created? first-answer))
                   (false? (:job-service/created? replay)))]
    (reset! run-id id)
    (cond-> [(probe/row :submission same? {:run-id id :same-run? (boolean same?)})]
      (uuid? id) (into (probe/execution-rows svc target id (:expected-sha256 f) timeout-ms)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} scenario [factory config]
  (let [f (probe/fixture)
        target (probe/attempt #(factory f))
        run-id (atom nil)
        results (atom [])]
    (try+
      (reset! results (or (probe/attempt #(service-rows target f (:timeout-ms config) run-id)) []))
      (finally (swap! results conj (probe/release-row target @run-id (:idempotency-key f)))))
    {:scenario/fixtures f :scenario/config config :scenario/results @results}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run!
  "Run with an explicitly trusted factory and hash-only public config. See
   docs/architecture/hosted-native-qualification.md for the target contract.
   Synthetic runs have their own gate ID. Supply :root, :out-dir and a public
   repeat :command in opts. Build identity is read by the qualification harness."
  [factory config opts]
  (let [synthetic? (= :synthetic (:mode config))
        gate {:gate/id (if synthetic? :hosted-native/synthetic :hosted-native/happy-path)
              :gate/title (if synthetic? "Synthetic hosted worker happy path" "Hosted native worker happy path") :gate/issue 2510 :gate/criteria criteria}]
    (qualification/run-gate! gate #(if (m/validate config-schema config)
                                    (scenario factory config)
                                    {:scenario/fixtures nil :scenario/config nil :scenario/results []}) (select-keys opts [:root :command :out-dir]))))
