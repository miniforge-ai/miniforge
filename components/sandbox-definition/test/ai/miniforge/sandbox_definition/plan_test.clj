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
(ns ai.miniforge.sandbox-definition.plan-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.sandbox-definition.interface :as definition]
   [ai.miniforge.sandbox-definition.fixtures :as fixture]
   [clojure.edn :as edn]
   [clojure.string :as str]
   [clojure.test :refer [deftest is]])
  (:import
   (java.security MessageDigest)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} entry [kind version content]
  (let [payload (.getBytes content "UTF-8")]
    {:kind kind :version version :content payload
     :sha256 (format "%064x" (BigInteger. 1 (.digest (MessageDigest/getInstance "SHA-256") payload)))}))

(def ^{:stratum 0} target
  {:capabilities {:capabilities/provider :provider/kubernetes
                  :capabilities/isolation #{:isolation/shared-kernel}
                  :capabilities/max-limits {:limits/cpu-millicores 2000 :limits/memory-mib 2048
                                            :limits/ephemeral-storage-mib 4096}}
   :policy-revision 1 :verified-isolation #{:isolation/shared-kernel}
   :egress :none :service-graph? true :preview? false :access :private})

(defn- ^{:stratum 0} resolve-sample [text catalog profile]
  (definition/resolve-plan fixture/limits text catalog profile))

(defn- ^{:stratum 0} with-data [data]
  (pr-str (assoc (edn/read-string fixture/sample) :data data)))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} catalog
  {:example/orders-api-v1 (entry :artifact "1" "api")
   :example/orders-db-v1 (entry :artifact "1" "database")
   :example/read-overdue-order (entry :check "1" "read")
   :example/orders-v1 (assoc (entry :fixture "1" "fixture") :schema :example/schema)
   :example/overdue-order (assoc (entry :profile "1" "overdue")
                                 :generator :example/generator :schema :example/schema)
   :example/generator (entry :generator "1.0.0" "generator")
   :example/schema (entry :schema "1" "schema")})

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} refuse-unavailable-or-altered-input
  (doseq [ref (disj (set (keys catalog)) :example/orders-v1)]
    (is (anomaly/anomaly? (resolve-sample fixture/sample (dissoc catalog ref) target))))
  (doseq [bad [(assoc-in catalog [:example/generator :version] "2")
               (assoc-in catalog [:example/orders-db-v1 :content] (byte-array 0))
               (assoc-in catalog [:example/schema :kind] :artifact)
               (assoc-in catalog [:example/read-overdue-order :version] " ")]]
    (is (anomaly/anomaly? (resolve-sample fixture/sample bad target))))
  (doseq [profile [(dissoc target :verified-isolation)
                   (assoc target :verified-isolation #{})
                   (assoc target :service-graph? false)
                   (assoc-in target [:capabilities :capabilities/isolation] #{})
                   (assoc-in target [:capabilities :capabilities/max-limits :limits/memory-mib] 2047)]]
    (is (anomaly/anomaly? (resolve-sample fixture/sample catalog profile))))
  (is (anomaly/anomaly? (resolve-sample (str/replace fixture/sample "shared-kernel" "dedicated-kernel")
                                        catalog target))))

(deftest ^{:stratum 2} static-and-empty
  (let [data {:kind :static :fixture :example/orders-v1 :schema-version "1"
              :sha256 (get-in catalog [:example/orders-v1 :sha256])}
        text (with-data data)
        empty-stack (with-data {:kind :empty})]
    (is (anomaly/anomaly? (resolve-sample text (assoc-in catalog [:example/orders-v1 :content] (byte-array 1)) target)))
    (is (anomaly/anomaly? (resolve-sample (with-data (assoc data :sha256 (:sha256 (:example/schema catalog)))) catalog target)))
    (is (anomaly/anomaly? (resolve-sample (with-data (assoc data :seed 1)) catalog target)))
    (is (anomaly/anomaly? (resolve-sample (with-data (assoc data :schema-version "2")) catalog target)))
    (is (anomaly/anomaly? (definition/read-definition fixture/limits (with-data (update data :sha256 str "\n")))))
    (is (= data (get-in (resolve-sample text catalog target) [:plan :data])))
    (is (= {:kind :empty} (get-in (resolve-sample empty-stack catalog target) [:plan :data])))))

(deftest ^{:stratum 2} stable-plan
  (let [result (resolve-sample fixture/sample catalog target)
        {:keys [plan digest]} result]
    (is (= fixture/golden (:definition-digest plan)))
    (is (= [:db :api] (:order plan)))
    (is (= 60 (get-in plan [:readiness 0 :timeout-seconds])))
    (is (= 4096 (get-in plan [:limits :limits/ephemeral-storage-mib])))
    (is (= 6 (count (:pins plan))))
    (is (not-any? :content (vals (:pins plan))))
    (is (= "f08cc8f3e581ff3a46fce29f570e8a3a15e9975a12a52f98b5f830a46f758667" digest))
    (is (= result (resolve-sample fixture/sample (into (sorted-map) catalog) target)))
    (doseq [changed [(resolve-sample fixture/sample catalog (update target :policy-revision inc))
                     (resolve-sample fixture/sample (assoc catalog :example/generator (entry :generator "1.0.0" "updated")) target)
                     (resolve-sample (str/replace fixture/sample "4281" "4282") catalog target)]]
      (is (and (string? (:digest changed)) (not= digest (:digest changed)))))))

(deftest ^{:stratum 2} drift-before-admission
  (let [result (resolve-sample fixture/sample catalog target)
        check-current (fn [expected profile]
                        (definition/resolve-plan fixture/limits fixture/sample catalog profile expected))]
    (is (anomaly/anomaly? (check-current nil target)))
    (is (anomaly/anomaly? (check-current (:digest result) (assoc target :verified-isolation #{}))))
    (is (anomaly/anomaly? (check-current (:digest result) (update target :policy-revision inc))))
    (is (= result (check-current (:digest result) target)))))

(deftest ^{:stratum 2} preview-support-is-required-on-every-resolution
  (let [endpoint {:service :api :port 8080}
        text (pr-str (assoc (edn/read-string fixture/sample) :preview endpoint))
        supported (assoc target :preview? true)
        approved (resolve-sample text catalog supported)]
    (is (anomaly/anomaly? (resolve-sample text catalog target)))
    (is (= endpoint (get-in approved [:plan :preview])))
    (is (string? (:digest approved)))
    (is (= approved (definition/resolve-plan fixture/limits text catalog supported (:digest approved))))
    (is (anomaly/anomaly? (definition/resolve-plan fixture/limits text catalog target (:digest approved))))))

(deftest ^{:stratum 2} stricter-egress-wins
  (let [sample (edn/read-string fixture/sample)]
    (doseq [[requested available effective] [[:none :none :none]
                                             [:none :restricted :none]
                                             [:restricted :none :none]
                                             [:restricted :restricted :restricted]]]
      (let [text (pr-str (assoc sample :egress requested))
            profile (assoc target :egress available)
            approved (resolve-sample text catalog profile)
            changed (update profile :egress {:none :restricted :restricted :none})
            replay (definition/resolve-plan fixture/limits text catalog changed (:digest approved))]
        (is (string? (:digest approved)))
        (is (= effective (get-in approved [:plan :egress])))
        (if (= :restricted requested)
          (is (anomaly/anomaly? replay))
          (is (= approved replay)))))))

(deftest ^{:stratum 2} repeated-references-preserve-each-requirement
  (let [artifact :example/orders-db-v1
        shared (-> (edn/read-string fixture/sample)
                   (assoc-in [:services 1 :artifact] artifact)
                   (update :readiness #(vec (repeat 8 (first %)))))
        text (pr-str shared)
        {:keys [plan digest] :as result} (resolve-sample text catalog target)
        changed (assoc-in catalog [artifact :content] (.getBytes "different" "UTF-8"))
        conflicting (assoc-in shared [:readiness 0 :check] artifact)]
    (is (string? digest))
    (is (= 5 (count (:pins plan))))
    (is (= 8 (count (:readiness plan))))
    (is (= result (definition/resolve-plan fixture/limits text catalog target digest)))
    (is (anomaly/anomaly? (definition/resolve-plan fixture/limits text changed target digest)))
    (is (anomaly/anomaly? (resolve-sample (pr-str conflicting) catalog target)))))
