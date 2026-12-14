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
(ns ai.miniforge.agent-environment.judge-settings-test
  (:require
   [ai.miniforge.agent-environment.controller :as controller]
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.agent-environment.judge-settings :as judge-settings]
   [ai.miniforge.anomaly.interface :as anomaly]
   [clojure.test :refer [deftest is testing]]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} long-wait-ms "A wait the test never sits through: the thread is interrupted first." 60000)

(defn- ^{:stratum 0} options
  "Controller options over a fake provider and memory ledger, with `judge` overrides."
  [judge]
  {:provider (env/fake-provider) :clock (constantly nil) :emit! identity :persist! identity
   :ledger (env/memory-ledger) :current-grant (constantly nil) :judge judge})

(defn- ^{:stratum 0} refused-keys
  "The keys an invalid-input anomaly's explanation names."
  [refused]
  (set (mapcat :in (get-in refused [:anomaly/data :explain :errors]))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-shipped-judge-bounds-are-valid-and-overridable-one-at-a-time
  (is (m/validate judge-settings/Settings @judge-settings/defaults))
  (let [built (env/create-controller (options {:judge/max-attempts 1}))]
    (is (m/validate env/Controller built))
    (is (= (assoc @judge-settings/defaults :judge/max-attempts 1) (:controller/judge built)))))

(deftest ^{:stratum 1} test-a-bad-judge-bound-is-refused-naming-its-key
  (doseq [[overrides k] [[{:judge/max-attempts 0} :judge/max-attempts]
                         [{:judge/retry-interval-seconds 1.5} :judge/retry-interval-seconds]
                         [{:judge/max-timeout-seconds nil} :judge/max-timeout-seconds]
                         [{:judge/max-atempts 3} :judge/max-atempts] ["fast" :judge]]]
    (testing (str "given " overrides " → refused, naming " k)
      (let [refused (env/create-controller (options overrides))]
        (is (= :anomalies.agent-environment/invalid-input (anomaly/subtype refused)))
        (is (contains? (refused-keys refused) k))))))

(deftest ^{:stratum 1} test-the-default-pause-ends-early-when-interrupted
  (.interrupt (Thread/currentThread))
  (let [slept (controller/pause long-wait-ms)
        flagged (Thread/interrupted)]
    (is (false? slept))
    (is (true? flagged))))
