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
(ns ai.miniforge.agent-environment-readiness.evidence-test
  (:require
   [ai.miniforge.agent-environment-readiness.fixtures :as fx]
   [ai.miniforge.agent-environment-readiness.interface :as readiness]
   [clojure.test :refer [deftest is testing]]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} evidence-valid? [evidence] (m/validate readiness/Evidence evidence))

(deftest ^{:stratum 0} test-unknown-keys-are-refused-at-every-level
  (is (not (m/validate readiness/ObservedState (assoc fx/observed :observed/host-network true))))
  (doseq [path [[:observed/workloads 0] [:observed/workloads 0 :workload/pods 0]
                [:observed/workloads 0 :workload/pods 0 :pod/images 0] [:observed/services 0] [:observed/jobs 0]]]
    (is (not (m/validate readiness/ObservedState (update-in fx/observed path assoc :x/node-port 30000))) (str path))))

(deftest ^{:stratum 0} test-the-cluster-domain-and-workload-kinds-are-dns-names
  (is (not (m/validate readiness/ObservedState (dissoc fx/observed :observed/cluster-domain))))
  ;; A 121-character domain, the cap, is accepted.
  (is (m/validate readiness/ObservedState (assoc fx/observed :observed/cluster-domain
                                                 (str (apply str (repeat 60 "a")) "." (apply str (repeat 60 "b"))))))
  ;; The last domain is 122 characters, one past the cap that keeps endpoint names within 253.
  (doseq [domain ["" ".cluster.local" "Cluster.local" "cluster..local" "cluster.local."
                  (apply str (interpose "." (repeat 3 (apply str (repeat 40 "a")))))]]
    (is (not (m/validate readiness/ObservedState (assoc fx/observed :observed/cluster-domain domain))) domain))
  (testing "a workload kind is required and has no dot"
    (doseq [change [#(dissoc % :workload/kind) #(assoc % :workload/kind "apps.deployment")]]
      (is (not (m/validate readiness/ObservedState (update-in fx/observed [:observed/workloads 0] change)))))))

(deftest ^{:stratum 0} test-endpoints-are-cluster-dns-names
  (let [endpoint {:endpoint/service "frontend" :endpoint/dns (str "frontend." fx/namespace-name ".svc.cluster.local")
                  :endpoint/port 8080 :environment/uid fx/environment-uid}]
    (is (m/validate readiness/EndpointRef endpoint))
    (doseq [[k v] [[:endpoint/host-port 30080] [:endpoint/node-port 30080] [:endpoint/host "10.0.0.1"]]]
      (is (not (m/validate readiness/EndpointRef (assoc endpoint k v))) (str k)))
    (doseq [dns ["frontend" "frontend.example.com" "10.0.0.1"
                 (str "frontend." fx/namespace-name ".cluster.local")]]
      (is (not (m/validate readiness/EndpointRef (assoc endpoint :endpoint/dns dns))) dns))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-fixture-evidence-is-valid
  (is (m/validate readiness/ObservedState fx/observed))
  (is (evidence-valid? fx/evidence)))

(deftest ^{:stratum 1} test-evidence-holds-one-observation-per-check
  (testing "a second result for a check"
    (is (not (evidence-valid? (update fx/evidence :evidence/results conj
                                      {:result/check :frontend :result/status 500})))))
  (testing "a result with two observations, or none"
    (is (not (evidence-valid? (assoc-in fx/evidence [:evidence/results 0 :result/exit-code] 0))))
    (is (not (evidence-valid? (assoc-in fx/evidence [:evidence/results 0] {:result/check :frontend}))))))
