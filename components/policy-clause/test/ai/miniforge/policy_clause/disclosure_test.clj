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
(ns ai.miniforge.policy-clause.disclosure-test
  (:require
   [clojure.test :refer [deftest is]]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.content-hash.interface :as hash]
   [ai.miniforge.policy-clause.interface :as clause]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private cutoff #inst "2099-01-01")

(defn- ^{:stratum 0} restriction [authority]
  {:authority authority
   :allowed-operations #{:read :derive}
   :allowed-purposes #{:service-delivery}
   :destination-constraints {:trust-zones #{:local :tenant} :regions #{:us}
                             :max-retention :zero :training-use :forbidden}
   :validity {:valid-until nil}
   :relaxation {:mode :approval-workflow :workflow-ref "acme-release-v3"}})

(defn- ^{:stratum 0} transformation []
  {:transform-id "market-data-derived-analytics-v2"
   :authority [:license "market-data"]
   :input-clause-match {:license-ref "market-data"}
   :consume-clauses #{:raw-retention :raw-redistribution}
   :emit-clauses #{:citation-required}
   :capability-versions #{"analytics-engine@4.2"}
   :proof-ref "contract-clause:12.4"})

(defn- ^{:stratum 0} processor []
  {:recipient "provider" :tenant-boundary "acme" :region :us
   :trust-zone :external :retention {:days 1} :training-use :forbidden})

(defn- ^{:stratum 0} source [& clauses]
  {:policy-clauses (vec clauses)})

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} expiring [polarity]
  (assoc (restriction [:license "market-data"])
         :validity {:valid-until cutoff :on-expiry polarity}
         :relaxation {:mode :policy-transform}))

(deftest ^{:stratum 1} test-repeated-derivation
  (let [a (restriction [:tenant "acme"])
        b (restriction [:tenant "other"])
        combined (clause/normalize-policy [(source b a)])]
    (is (= #{a b} (set (:policy-clauses combined))))
    (is (= (hash/content-hash (dissoc combined :policy-digest)) (:policy-digest combined)))
    (is (= combined (clause/normalize-policy [(source a) (source b a)])))
    (is (= combined (clause/normalize-policy [combined (source b)])))
    (is (anomaly/anomaly? (clause/normalize-policy [(assoc combined :policy-clauses [a])])))))

(deftest ^{:stratum 1} test-subsumption-preserves-independent-obligations
  (let [strict (assoc (restriction [:tenant "acme"]) :relaxation {:mode :none})
        wide (update strict :allowed-operations conj :export)
        workflow (restriction [:tenant "acme"])
        other (assoc wide :authority [:tenant "other"])
        result (clause/normalize-policy [(source wide workflow strict other)])]
    (is (= #{strict workflow other} (set (:policy-clauses result))))))

(deftest ^{:stratum 1} test-no-implicit-public-or-claimed-transformation
  (let [policy (source (restriction [:tenant "acme"]))
        claim (assoc policy :transform (transformation))]
    (doseq [sources [nil [] [{}] [(source)] [policy nil] [policy claim]]]
      (is (= :anomalies.policy-clause/invalid-policy (anomaly/subtype (clause/normalize-policy sources)))))))

(deftest ^{:stratum 1} test-closed-terms
  (let [term (restriction [:tenant "acme"])]
    (is (m/validate clause/PolicyClause term))
    (doseq [[path value] [[[:validity] {:valid-until cutoff}]
                          [[:validity] {:valid-until nil :on-expiry :release}]
                          [[:relaxation] {:mode :automatic-release}]
                          [[:relaxation] {:mode :approval-workflow}]
                          [[:destination-constraints :regions] #{:unknown}]
                          [[:allowed-operations] #{:upload}]
                          [[:allowed-purposes] #{:anything}]
                          [[:authority] [:tenant " "]]
                          [[:waiver] true]]]
      (is (not (m/validate clause/PolicyClause (assoc-in term path value))) (str path)))))

(deftest ^{:stratum 1} test-transformation-contract
  (let [rule (transformation)]
    (is (m/validate clause/PolicyTransform rule))
    (doseq [key (keys rule)]
      (is (not (m/validate clause/PolicyTransform (dissoc rule key)))))
    (is (not (m/validate clause/PolicyTransform (assoc rule :capability-versions #{}))))))

(deftest ^{:stratum 1} test-processor-terms
  (is (m/validate clause/Processor (processor)))
  (is (not (m/validate clause/Processor (dissoc (processor) :retention)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-expiry-is-inclusive-and-local-to-the-clause
  (let [tenant (restriction [:tenant "acme"])
        license (expiring :deny)
        embargo (expiring :release)
        mixed (source tenant license embargo)
        boundary (.toInstant ^java.util.Date cutoff)
        before (.minusNanos boundary 1)]
    (is (= 3 (count (clause/active-clauses mixed before))))
    (is (= :anomalies.policy-clause/expired (anomaly/subtype (clause/active-clauses mixed cutoff))))
    (is (= [tenant] (clause/active-clauses (source tenant embargo) boundary)))
    (is (= [] (clause/active-clauses (source embargo) boundary)))
    (is (= :anomalies.policy-clause/invalid-time (anomaly/subtype (clause/active-clauses mixed nil))))
    (is (= (clause/normalize-policy [(source license)])
           (clause/normalize-policy [(source (assoc-in license [:validity :valid-until] boundary))])))))

(comment
  (transformation))
