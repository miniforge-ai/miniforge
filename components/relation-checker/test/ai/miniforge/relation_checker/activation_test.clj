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
(ns ai.miniforge.relation-checker.activation-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.relation-checker.interface :as checker]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} reader [:roles/reader 1])

(def ^{:stratum 0} developer [:roles/developer 1])

(def ^{:stratum 0} issuer "example.invalid")

(def ^{:stratum 0} tenant (random-uuid))

(def ^{:stratum 0} project (random-uuid))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} policy
  {:revision 1
   :limits {:depth 2 :fan-out 2 :work 16}
   :sets {reader {:kind :sandbox/environment :includes #{} :allow #{:sandbox/read} :own #{} :deny #{}}
          developer {:kind :sandbox/environment :includes #{reader} :allow #{} :own #{:sandbox/exec} :deny #{}}}
   :bindings {[tenant issuer "dev"] {:project project :set developer}}})

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} reject-invalid-activation
  (doseq [[problem invalid]
          {:floating (assoc-in policy [:sets developer :includes] #{[:roles/reader :latest]})
           :missing (update policy :sets dissoc reader)
           :cycle (assoc-in policy [:sets reader :includes] #{developer})
           :wrong-kind (assoc-in policy [:sets reader :kind] :sandbox/project)
           :unknown-kind (assoc-in policy [:sets reader :kind] :job/run)
           :wrong-action (assoc-in policy [:sets reader :allow] #{:sandbox/create})
           :unknown-binding (assoc-in policy [:bindings [tenant issuer "dev"] :set] [:roles/reader 2])
           :no-scope (assoc-in policy [:bindings [tenant issuer "dev"] :project] nil)
           :restriction (assoc-in policy [:sets reader :except] :weekends)
           :malformed (assoc policy :bindings {[:bad " " "dev"] {}})
           :depth (assoc-in policy [:limits :depth] 1)
           :work (assoc-in policy [:limits :work] 1)}]
    (testing (name problem)
      (is (anomaly/anomaly? (checker/activate invalid)))))
  (is (fn? (checker/activate policy))))

(deftest ^{:stratum 2} includes-cannot-remove-creator-restriction
  (let [wider (assoc-in policy [:sets reader :allow] #{:sandbox/exec})]
    (is (anomaly/anomaly? (checker/activate wider)))))
