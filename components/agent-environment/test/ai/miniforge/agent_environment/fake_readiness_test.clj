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
(ns ai.miniforge.agent-environment.fake-readiness-test
  (:require
   [ai.miniforge.agent-environment-readiness.interface :as readiness]
   [ai.miniforge.agent-environment.fake :as fake]
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.agent-environment.interface.protocol :as protocol]
   [ai.miniforge.anomaly.interface :as anomaly]
   [clojure.test :refer [deftest is testing]]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} namespace-name "mf-env-fake-readiness")

(def ^{:stratum 0} timeout-ms "The budget a check is run with; the fake hands it to the exec function." 5000)

(def ^{:stratum 0} scripted-exit "A nonzero exit, so a command check's result shows the exec function's answer." 3)

(def ^{:stratum 0} api
  {:service/name "api" :service/ports #{3000} :service/ready-endpoints #{"api-0"}})

(defn- ^{:stratum 0} check
  "A check of `kind` named after it, with `entries`."
  [kind & {:as entries}]
  (merge {:check/name (keyword (name kind)) :check/kind kind :check/timeout-seconds 5} entries))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} with-api [state] (assoc state :observed/services [api]))

(defn- ^{:stratum 1} recording-exec
  "An exec function that keeps each command in `seen` and exits `scripted-exit`."
  [seen]
  (fn [command]
    (swap! seen conj command)
    {:exec/exit scripted-exit :exec/stdout "" :exec/stderr ""}))

(defn- ^{:stratum 1} provisioned
  "A fake built with `opts` holding one environment, and that environment's target."
  [opts]
  (let [provider (env/fake-provider opts)
        uid (:provision/uid (protocol/provision! provider {:target/namespace namespace-name :target/generation 1} nil))]
    {:provider provider :target {:target/namespace namespace-name :target/uid uid}}))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-fake-reads-an-empty-environment-as-ready-unless-scripted
  (let [{:keys [provider target]} (provisioned {})
        state (protocol/observe-state provider target timeout-ms)]
    (is (m/validate readiness/ObservedState state))
    (is (= [(:target/uid target) namespace-name] ((juxt :observed/environment-uid :observed/namespace) state)))
    (is (empty? (:observed/workloads state))))
  (let [{:keys [provider target]} (provisioned {:fake/observed-fn with-api})]
    (is (= [api] (:observed/services (protocol/observe-state provider target timeout-ms))))))

(deftest ^{:stratum 2} test-fake-read-stops-at-its-timeout
  (let [waited (atom [])
        {:keys [provider target]} (provisioned {:fake/observe-ms 500 :fake/wait! (partial swap! waited conj)})]
    (is (m/validate readiness/ObservedState (protocol/observe-state provider target 500)))
    (is (= :anomalies.agent-environment/observe-timeout (anomaly/subtype (protocol/observe-state provider target 100))))
    (is (= [500 100] @waited))))

(deftest ^{:stratum 2} test-fake-checks-reach-only-services-the-state-lists
  (let [seen (atom [])
        {:keys [provider target]} (provisioned {:fake/observed-fn with-api :fake/exec-fn (recording-exec seen)})
        run #(protocol/run-check! provider target % timeout-ms)
        http (check :check/http :check/service "api" :check/port 3000 :check/path "/" :check/expect-status 204)
        command (check :check/command :check/argv ["bin/check"] :check/expect-exit-code 0)]
    (testing "given a listed Service on its port → reached"
      (is (= {:result/check :http :result/status 204} (run http)))
      (is (= {:result/check :tcp :result/connected? true} (run (check :check/tcp :check/service "api" :check/port 3000)))))
    (testing "given another port or Service → not reached"
      (is (= {:result/check :tcp :result/connected? false} (run (check :check/tcp :check/service "api" :check/port 3001))))
      (is (= {:result/check :http :result/connected? false} (run (assoc http :check/service "web")))))
    (testing "given the listed Service without a ready endpoint → not reached"
      (let [bare (provisioned {:fake/observed-fn #(assoc % :observed/services [(assoc api :service/ready-endpoints #{})])})]
        (is (= {:result/check :http :result/connected? false}
               (protocol/run-check! (:provider bare) (:target bare) http timeout-ms)))))
    (testing "given a command → the exec function's exit, run with the check's budget"
      (is (= {:result/check :command :result/exit-code scripted-exit} (run command)))
      (is (= [{:exec/argv ["bin/check"] :exec/timeout-ms timeout-ms}] @seen)))
    (is (= 5 (count (fake/checks provider namespace-name))))))

(deftest ^{:stratum 2} test-fake-sleep-check-waits-within-its-budget
  (let [waited (atom [])
        {:keys [provider target]} (provisioned {:fake/wait! (partial swap! waited conj)})
        run #(protocol/run-check! provider target (check :check/command :check/argv ["sleep" %1]) %2)]
    (testing "given a sleep inside the budget → it waits that long and exits 0"
      (is (= {:result/check :command :result/exit-code 0} (run "1" 1000))))
    (testing "given a sleep past the budget, however long → it waits the budget and times out"
      (is (= {:result/check :command :result/timed-out? true} (run "2" 1000)))
      (is (= {:result/check :command :result/timed-out? true} (run "9223372036854775807" 1000))))
    (testing "given a duration sleep cannot take → exit 1 at once"
      (is (= {:result/check :command :result/exit-code 1} (run "-1" 1000)))
      (is (= {:result/check :command :result/exit-code 1} (run "soon" 1000))))
    (is (= [1000 1000 1000] @waited))))

(deftest ^{:stratum 2} test-fake-exec-never-waits
  (let [waited (atom [])
        {:keys [provider target]} (provisioned {:fake/wait! (partial swap! waited conj)})
        answer (do (.interrupt (Thread/currentThread))
                   (protocol/exec! provider target {:exec/argv ["sleep" "20"] :exec/timeout-ms 1000}))
        flag (Thread/interrupted)]
    (testing "given sleep run as an exec, with an interrupt pending → it answers at once, the flag kept"
      (is (= [0 true []] [(:exec/exit answer) flag @waited])))))
