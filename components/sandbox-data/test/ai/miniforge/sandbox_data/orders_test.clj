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
(ns ai.miniforge.sandbox-data.orders-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.sandbox-data.interface :as data]
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} recipe
  {:kind :synthetic :profile :example/overdue-order :generator-version "1.0.0"
   :schema-version "1" :clock "2026-01-01T00:00:00Z" :seed 4281})

(defn ^{:stratum 0} pins []
  (into {} (map (fn [[ref entry]] [ref (select-keys entry [:kind :version :sha256])])) (data/orders-catalog)))

(deftest ^{:stratum 0} resolve-only-reproducible-orders
  (let [limits {:bytes 2048 :depth 8 :lifetime-seconds 3600}
        sample (edn/read-string (slurp (io/resource "config/sandbox-definition/orders.edn")))
        form #(pr-str (assoc-in sample [:data :clock] %))
        target {:capabilities {:capabilities/provider :provider/kubernetes
                               :capabilities/isolation #{:isolation/shared-kernel}
                               :capabilities/max-limits {:limits/cpu-millicores 2000 :limits/memory-mib 2048
                                                         :limits/ephemeral-storage-mib 4096}}
                :policy-revision 1 :verified-isolation #{:isolation/shared-kernel}
                :egress :none :service-graph? true :preview? false :access :private}
        catalog (data/orders-catalog)
        artifact (assoc (:example/orders-schema catalog) :kind :artifact)
        services {:example/orders-api-v1 artifact :example/orders-db-v1 artifact
                  :example/read-overdue-order (assoc artifact :kind :check)}
        combined (merge services catalog)
        resolve! #(data/resolve-orders-plan limits (form %) combined target)
        first-clock "-1000000000-01-02T00:00:00Z"
        earliest (resolve! first-clock)]
    (is (string? (:digest earliest)))
    (is (= earliest (data/resolve-orders-plan limits (form first-clock) combined target (:digest earliest))))
    (is (anomaly/anomaly? (data/resolve-orders-plan limits (form first-clock) combined target "stale")))
    (is (= "-1000000000-01-01T00:00:00Z"
           (get-in (data/orders-baseline (:plan earliest)) [:rows :orders 0 :due])))
    (doseq [clock ["-1000000000-01-01T00:00:00Z" "-1000000000-01-01T23:59:59.999999999Z"]]
      (is (anomaly/anomaly? (resolve! clock))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} refuse-unrecognized-inputs
  (doseq [bad [(assoc recipe :profile :other/profile)
               (assoc recipe :generator-version "1.0.1")
               (assoc recipe :schema-version "2")
               (assoc recipe :clock "yesterday")
               (assoc recipe :seed nil) (assoc recipe :seed 0.5)
               (assoc recipe :fixture :example/orders-v1)
               {:kind :empty :url "unknown"} {:kind :import} nil]]
    (is (anomaly/anomaly? (data/orders-baseline {:data bad :pins (pins)}))))
  (doseq [ref [:example/overdue-order :example/orders-generator :example/orders-schema]
          changed [(dissoc (pins) ref) (assoc-in (pins) [ref :sha256] "wrong")]]
    (is (anomaly/anomaly? (data/orders-baseline {:data recipe :pins changed})))))

(deftest ^{:stratum 1} reproduce-a-logical-dataset
  (let [generate #(data/orders-baseline {:data % :pins (pins)})
        {:keys [rows fingerprint] :as result} (generate recipe)]
    (is (= "bbf2d5fefc1f0732fc99cbcbe83675b6fe1b1530bbbb9a4f82fb90afdd4bec44" fingerprint))
    (is (= result (generate recipe)))
    (is (= [{:id 4281 :customer 1 :due "2025-12-31T00:00:00Z" :paid false}] (:orders rows)))
    (is (= [{:id 1 :name "Example"}] (:customers rows)))
    (is (= {:orders [] :customers []} (:rows (generate {:kind :empty}))))
    (doseq [changed [(update recipe :seed inc) (assoc recipe :clock "2026-01-01T00:01:00Z")]]
      (is (not= fingerprint (:fingerprint (generate changed)))))))

(deftest ^{:stratum 1} pinned-static-rows
  (let [ref :example/orders-v1
        fixture {:kind :static :fixture ref :sha256 (get-in (pins) [ref :sha256]) :schema-version "1"}
        plan {:data fixture :pins (pins)}]
    (doseq [bad [(assoc-in plan [:data :sha256] "wrong")
                 (update plan :pins dissoc ref)
                 (update plan :pins dissoc :example/orders-schema)]]
      (is (anomaly/anomaly? (data/orders-baseline bad))))
    (is (= 100 (get-in (data/orders-baseline plan) [:rows :orders 0 :id])))))

(deftest ^{:stratum 1} generator-pin-includes-the-shipped-implementation
  (let [ref :example/orders-generator
        content #(get-in (data/orders-catalog) [ref :content])
        old (pins)]
    (with-open [source (io/input-stream (io/resource "ai/miniforge/sandbox_data/orders.clj"))]
      (is (java.util.Arrays/equals ^bytes (.readAllBytes source) ^bytes (content))))
    (aset-byte (content) 0 (byte 0))
    (is (= old (pins)))
    (is (not (zero? (aget ^bytes (content) 0))))))
