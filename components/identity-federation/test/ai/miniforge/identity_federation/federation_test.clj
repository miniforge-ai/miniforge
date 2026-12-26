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
(ns ai.miniforge.identity-federation.federation-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.identity-federation.interface :as federation]
   [ai.miniforge.relation-checker.interface :as checker]
   [ai.miniforge.runtime-signing.interface :as signing]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} tenant (random-uuid))

(def ^{:stratum 0} person (random-uuid))

(def ^{:stratum 0} principal (random-uuid))

(def ^{:stratum 0} project (random-uuid))

(def ^{:stratum 0} issuer "https://identity.example.invalid")

(def ^{:stratum 0} secondary "https://other.example.invalid")

(def ^{:stratum 0} subject "enrolled")

(def ^{:stratum 0} custody (signing/memory-custody))

(defn ^{:stratum 0} assertion [source claims]
  {:claims claims :signature (signing/sign source [:sandbox/assignment-v1 claims])})

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} enrollment
  {:profile :isolated-qualification :mapping-revision 1 :person person
   :identity {:identity/caller "caller"
              :identity/tenant {:tenant/id tenant :tenant/kind :customer-org
                                :tenant/created-at #inst "2026" :tenant/display-name "Example"}
              :identity/principal {:principal/id principal :principal/kind :human
                                   :principal/tenant-id tenant :principal/display-name "Operator"}}
   :sources {[issuer subject] {:custody custody :audience "orders" :allowed #{"developers"}
                               :max-age 20 :require-current? true :require-elevation? false}}})

(def ^{:stratum 1} facts
  {:issuer issuer :subject subject :audience "orders" :tenant tenant
   :revision 7 :issued 100 :expires 150 :groups #{"developers"} :complete? true})

(def ^{:stratum 1} observation
  {:now 110 :revision 3 :sources {[issuer subject] {:watermark 7 :confirmed-at 110}}})

(def ^{:stratum 1} check-access
  (checker/activate
   {:revision 1 :limits {:depth 1 :fan-out 3 :work 12}
    :sets {[:example/read 1] {:kind :sandbox/environment :allow #{:sandbox/read}
                              :includes #{} :own #{} :deny #{}}}
    :bindings {[tenant issuer "developers"] [{:project project :set [:example/read 1]}]
               [tenant secondary "developers"] [{:project (random-uuid) :set [:example/read 1]}]}}))

(def ^{:stratum 1} environment
  {:id (random-uuid) :tenant tenant :kind :sandbox/environment :project project})

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} reject-claims-before-deriving-membership
  (doseq [invalid [(dissoc facts :groups) (assoc facts :complete? false)
                   (assoc facts :issuer "different") (assoc facts :subject "another")
                   (assoc facts :audience "another") (assoc facts :tenant (random-uuid))
                   (assoc facts :revision 6) (assoc facts :expires 110)
                   (assoc facts :issued 111) (assoc facts :issued 90)
                   (assoc facts :resource project) (assoc facts :groups #{"unmapped"})
                   (assoc facts :elevated-until 109)]]
    (is (anomaly/anomaly? (federation/qualify enrollment observation [(assertion custody invalid)]))))
  (doseq [config [(assoc enrollment :profile :server)
                  (assoc enrollment :profile :local)]]
    (is (anomaly/anomaly? (federation/qualify config observation [(assertion custody facts)])))))

(deftest ^{:stratum 2} current-source-only
  (let [asserted (assertion custody facts)
        stale (assoc-in observation [:sources [issuer subject] :confirmed-at] 109)
        verified (federation/qualify enrollment observation [asserted])
        principal-record (get-in verified [:identity :identity/principal])]
    (doseq [invalid [[] [asserted asserted] [(assoc-in asserted [:claims :groups] #{})]]]
      (is (anomaly/anomaly? (federation/qualify enrollment observation invalid))))
    (is (anomaly/anomaly? (federation/qualify enrollment stale [asserted])))
    (is (= :allow (check-access (:snapshot verified) principal-record :sandbox/read environment)))
    (is (= 7 (get-in verified [:basis [issuer subject] :watermark])))
    (is (= 120 (get-in verified [:basis [issuer subject] :expires])))
    (is (not (contains? verified :signature)))))
