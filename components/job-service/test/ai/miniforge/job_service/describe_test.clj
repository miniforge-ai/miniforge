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
(ns ai.miniforge.job-service.describe-test
  "The service descriptor and schema documents: served to any principal
   that authenticates, never before."
  (:require
   [ai.miniforge.job-contract.interface :as contract]
   [ai.miniforge.job-service.fixtures :as f]
   [ai.miniforge.job-service.interface :as job-service]
   [ai.miniforge.job-store.interface :as job-store]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} svc (f/service-on (job-store/memory-store)))

(defn ^{:stratum 0} code [answer] (get-in answer [:anomaly/data :job-service/error]))

(def ^{:stratum 0} principals
  "Principals that authenticate: two owners of their runs, a tenant-wide
   reader, and a member of another tenant."
  ["alice" "bob" "carol" "erin"])

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} describe-test
  (testing "any principal that authenticates gets the contract's descriptor"
    (doseq [who principals]
      (is (= contract/service-descriptor (job-service/describe svc (f/as who))) who)))
  (testing "material that does not authenticate is not-authenticated"
    (is (= :not-authenticated (code (job-service/describe svc (f/as "frank")))))))

(deftest ^{:stratum 1} schema-test
  (let [names (keys (:schema-digests contract/service-descriptor))]
    (testing "every document the descriptor lists is served, as the contract's text"
      (doseq [who principals
              schema-name names]
        (is (= (contract/schema-document schema-name) (job-service/schema svc (f/as who) schema-name)) schema-name)))
    (testing "an unknown name is not-found carrying only the name asked for"
      (is (= {:schema "nope" :job-service/error :not-found}
             (:anomaly/data (job-service/schema svc (f/as "alice") "nope")))))
    (testing "material that does not authenticate is not-authenticated, for a listed name or an unknown one"
      (is (= [:not-authenticated :not-authenticated]
             (map #(code (job-service/schema svc (f/as "frank") %)) [(first names) "nope"]))))))
