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
(ns ai.miniforge.gate.opsv-test
  (:require
   [ai.miniforge.gate.interface :as gate]
   [ai.miniforge.policy-pack.interface :as policy-pack]
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is testing use-fixtures]]
   [ai.miniforge.schema.interface :as schema]))

(use-fixtures :once (schema/instrument-fixture 'ai.miniforge.gate.interface))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} pack
  {:experiment-pack/targets {:services ["catalog"]
                             :environments ["staging"]}
   :experiment-pack/required-instrumentation [:latency]
   :experiment-pack/guardrails
   {:blast-radius {:replica-delta 2 :node-delta 1
                   :namespaces ["catalog"]}
    :abort-thresholds {:error-budget-burn 2.0 :saturation 0.9
                       :tail-latency 500.0}}
   :experiment-pack/actuation-intent :apply-allowed})

(def ^{:stratum 0} context
  {:opsv/instrumentation-status
   {:latency {:available? true :reliable? true}}
   :opsv/allowed-environments #{"staging"}
   :opsv/time-window-open-environments #{"staging"}
   :opsv/production-environments #{"production"}
   :opsv/production-allowlist #{}
   :opsv/blast-radius-limits
   {:max-replica-delta 2 :max-node-delta 1
    :allowed-namespaces #{"catalog"}}
   :opsv/apply-enabled? true
   :opsv/apply-service-allowlist #{"catalog"}})

(def ^{:stratum 0} evidence
  {:opsv/experiment-pack-hash "sha256:pack"
   :opsv/environment-fingerprint {:cluster "staging"}
   :opsv/metric-snapshot-artifact-refs
   [#uuid "00000000-0000-0000-0000-000000000201"]})

(def ^{:stratum 0} opsv-policy-pack
  (let [path "policy_pack/packs/opsv-governance-1.0.0.pack.edn"
        resource (io/resource path)]
    (when-not resource
      (throw (ex-info "OPSV policy pack test resource is missing"
                      {:resource/path path})))
    (-> resource slurp edn/read-string)))

(def ^{:stratum 0} policy-rule-phases
  {:opsv/instrumentation-gate :opsv/discover
   :opsv/environment-gate :opsv/plan
   :opsv/blast-radius-gate :opsv/plan
   :opsv/abort-gate :opsv/plan
   :opsv/actuation-gate :opsv/actuate
   :opsv/evidence-completeness-gate :opsv/verify})

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} passing-cases
  [[:opsv/instrumentation-gate :instrumentation pack context]
   [:opsv/environment-gate :environment pack context]
   [:opsv/blast-radius-gate :blast-radius pack context]
   [:opsv/abort-gate :abort pack context]
   [:opsv/actuation-gate :actuation pack context]
   [:opsv/evidence-completeness-gate :evidence-completeness evidence context]])

(def ^{:stratum 1} failing-cases
  [[:opsv/instrumentation-gate :instrumentation pack
    (assoc-in context [:opsv/instrumentation-status :latency :reliable?] false)]
   [:opsv/environment-gate :environment pack
    (assoc context :opsv/time-window-open-environments #{})]
   [:opsv/blast-radius-gate :blast-radius pack
    (assoc-in context [:opsv/blast-radius-limits :max-replica-delta] 1)]
   [:opsv/abort-gate :abort
    (update-in pack [:experiment-pack/guardrails :abort-thresholds]
               dissoc :tail-latency)
    context]
   [:opsv/actuation-gate :actuation pack
    (assoc context :opsv/apply-enabled? false)]
   [:opsv/evidence-completeness-gate :evidence-completeness
    (assoc evidence :opsv/metric-snapshot-artifact-refs []) context]])

(deftest ^{:stratum 1} production-always-requires-explicit-allowlisting
  (let [production-pack (assoc-in pack
                                  [:experiment-pack/targets :environments]
                                  ["production"])
        production-context (assoc context
                                  :opsv/allowed-environments #{"production"}
                                  :opsv/time-window-open-environments
                                  #{"production"}
                                  :opsv/production-environments #{})
        result (gate/check-gate :opsv/environment-gate production-pack
                                production-context)]
    (is (false? (:passed? result)))
    (is (= ["production"]
           (get-in result [:errors 0 :remediation :details
                           :production-not-allowlisted])))))

(deftest ^{:stratum 1} blast-radius-enforces-each-policy-axis
  (doseq [ctx [(assoc-in context
                         [:opsv/blast-radius-limits :max-replica-delta] 1)
               (assoc-in context
                         [:opsv/blast-radius-limits :max-node-delta] 0)
               (assoc-in context
                         [:opsv/blast-radius-limits :max-node-delta] -1)
               (assoc-in context
                         [:opsv/blast-radius-limits :allowed-namespaces] #{})]]
    (is (false? (:passed? (gate/check-gate :opsv/blast-radius-gate
                                           pack ctx))))))

(deftest ^{:stratum 1} malformed-safety-inputs-fail-closed
  (is (false? (:passed? (gate/check-gate
                         :opsv/instrumentation-gate
                         (dissoc pack :experiment-pack/required-instrumentation)
                         context))))
  (is (false? (:passed? (gate/check-gate
                         :opsv/abort-gate
                         (assoc-in pack
                                   [:experiment-pack/guardrails
                                    :abort-thresholds :tail-latency]
                                   ##NaN)
                         context))))
  (is (false? (:passed? (gate/check-gate
                         :opsv/abort-gate
                         (assoc-in pack
                                   [:experiment-pack/guardrails
                                    :abort-thresholds :saturation]
                                   -0.1)
                         context))))
  (is (false? (:passed? (gate/check-gate
                         :opsv/blast-radius-gate
                         (assoc-in pack
                                   [:experiment-pack/guardrails
                                    :blast-radius :replica-delta]
                                   -1)
                         context))))
  (doseq [invalid-namespaces [nil {:catalog true}]]
    (is (false? (:passed? (gate/check-gate
                           :opsv/blast-radius-gate
                           (assoc-in pack
                                     [:experiment-pack/guardrails
                                      :blast-radius :namespaces]
                                     invalid-namespaces)
                           context)))))
  (is (false? (:passed? (gate/check-gate
                         :opsv/evidence-completeness-gate
                         (assoc evidence :opsv/metric-snapshot-artifact-refs
                                ["not-an-artifact-id"])
                         context)))))

(deftest ^{:stratum 1} mixed-type-scope-inputs-return-typed-failures
  (doseq [[gate-key artifact ctx]
          [[:opsv/instrumentation-gate
            (assoc pack :experiment-pack/required-instrumentation
                   [:latency "invalid"])
            context]
           [:opsv/environment-gate
            (assoc-in pack [:experiment-pack/targets :environments]
                      ["staging" :invalid])
            context]
           [:opsv/blast-radius-gate
            (assoc-in pack [:experiment-pack/guardrails :blast-radius :namespaces]
                      ["catalog" :invalid])
            (assoc-in context [:opsv/blast-radius-limits :allowed-namespaces] #{})]
           [:opsv/actuation-gate
            (assoc-in pack [:experiment-pack/targets :services]
                      ["catalog" :invalid])
            (assoc context :opsv/apply-service-allowlist #{})]]]
    (is (= :opsv/gate-failed
           (-> (gate/check-gate gate-key artifact ctx) :errors first :type)))))

(deftest ^{:stratum 1} safer-actuation-does-not-require-apply-authority
  (let [recommendation (assoc pack :experiment-pack/actuation-intent
                              :recommend-only)]
    (is (true? (:passed? (gate/check-gate :opsv/actuation-gate
                                          recommendation {}))))))

(deftest ^{:stratum 1} evidence-gate-requires-each-n4-field
  (doseq [incomplete [(dissoc evidence :opsv/experiment-pack-hash)
                      (assoc evidence :opsv/environment-fingerprint {})
                      (assoc evidence :opsv/metric-snapshot-artifact-refs [])]]
    (is (false? (:passed? (gate/check-gate
                           :opsv/evidence-completeness-gate
                           incomplete {}))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} policy-pack-rules-run-the-mechanical-gates
  (doseq [[gate-key _gate-id artifact ctx] failing-cases]
    (let [rule (->> (:pack/rules opsv-policy-pack)
                    (filter #(= gate-key (:rule/id %))) first)
          single-rule-pack (assoc opsv-policy-pack :pack/rules [rule])
          result (policy-pack/check-artifact
                  single-rule-pack artifact
                  (assoc ctx :phase (get policy-rule-phases gate-key)))
          direct-error (-> (gate/check-gate gate-key artifact ctx)
                           :errors first)
          policy-error (-> result :blocking first)]
      (is (false? (:passed? result)))
      (is (= gate-key (:code policy-error)))
      (is (= (:message direct-error) (:message policy-error)))
      (is (= (get-in direct-error [:remediation :summary])
             (:remediation policy-error))))))

(deftest ^{:stratum 2} all-opsv-gates-pass-compliant-input
  (doseq [[gate-key _gate-id artifact ctx] passing-cases]
    (testing (str gate-key)
      (let [result (gate/check-gate gate-key artifact ctx)]
        (is (true? (:passed? result)))
        (is (empty? (:errors result)))))))

(deftest ^{:stratum 2} all-opsv-gates-fail-with-typed-remediation
  (doseq [[gate-key gate-id artifact ctx] failing-cases]
    (testing (str gate-key)
      (let [result (gate/check-gate gate-key artifact ctx)
            error (first (:errors result))]
        (is (false? (:passed? result)))
        (is (= :opsv/gate-failed (:type error)))
        (is (= gate-id (:gate/id error)))
        (is (keyword? (:reason-code error)))
        (is (string? (:message error)))
        (is (keyword? (get-in error [:remediation :action])))
        (is (string? (get-in error [:remediation :summary])))
        (is (map? (get-in error [:remediation :details])))))))

(deftest ^{:stratum 2} opsv-gates-are-registered
  (doseq [[gate-key] passing-cases]
    (is (contains? (gate/list-gates) gate-key))
    (is (= gate-key (:name (gate/get-gate gate-key))))))
