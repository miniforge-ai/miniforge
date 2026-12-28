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
(ns ai.miniforge.sandbox-data.placement-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.sandbox-data.interface :as data]
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} installation []
  {:limits {:bytes 4096 :depth 12 :lifetime-seconds 3600}
   :text (slurp (io/resource "config/sandbox-definition/orders.edn"))
   :image (str "localhost:5000/sbx/orders@sha256:" (apply str (repeat 64 "a")))
   :target {:capabilities {:capabilities/provider :provider/kubernetes
                           :capabilities/isolation #{:isolation/shared-kernel}
                           :capabilities/max-limits {:limits/cpu-millicores 2000 :limits/memory-mib 2048
                                                     :limits/ephemeral-storage-mib 4096}}
            :policy-revision 1 :verified-isolation #{:isolation/shared-kernel}
            :egress :none :service-graph? true :preview? false :access :private}})

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} place-the-approved-orders-services
  (let [{:keys [image] :as input} (installation)
        {:keys [plan digest services workspace] :as result} (data/local-orders input)]
    (is (string? digest))
    (is (= result (data/local-orders input digest)))
    (is (= ["db" "api"] (mapv :service/name services)))
    (is (= [image image] (mapv :service/image services)))
    (is (= (:limits plan) (apply merge-with + workspace (map :service/limits services))))
    (is (not-any? :service/env services))
    (doseq [bad [nil false :review "" (random-uuid)]]
      (is (anomaly/anomaly? (data/local-orders input bad))))
    (is (anomaly/anomaly? (data/local-orders (update-in input [:target :policy-revision] inc) digest)))
    (is (anomaly/anomaly? (data/local-orders (update input :image #(str/replace % #"a$" "b")) digest)))))

(deftest ^{:stratum 1} refuse-a-different-stack-or-inadequate-budget
  (let [{:keys [text] :as input} (installation)
        change #(assoc input :text (pr-str (assoc-in (edn/read-string text) %1 %2)))]
    (doseq [bad [nil {} (sorted-map "foreign" 1) (assoc input :limits (sorted-map "foreign" 1))
                 (assoc-in input [:target :capabilities] (sorted-map "foreign" 1))
                 (assoc input :image "orders:latest") (assoc input :env {})
                 (assoc-in input [:target :verified-isolation] #{})
                 (assoc-in input [:target :preview?] true)
                 (assoc-in input [:target :egress] :restricted)
                 (change [:services 0 :artifact] :example/orders-api-v1)
                 (change [:services 1 :ports] [8081])
                 (change [:services 1 :depends-on] [])
                 (change [:readiness 0 :service] :db)
                 (change [:limits :cpu-millicores] 200)
                 (change [:limits :memory-mib] 192)
                 (change [:limits :storage-mib] 128)]]
      (is (anomaly/anomaly? (data/local-orders bad))))))

(deftest ^{:stratum 1} place-each-data-profile-without-sharing-approval
  (let [{:keys [text] :as input} (installation)
        original (edn/read-string text)
        fixture {:kind :static :fixture :example/orders-v1 :schema-version "1"
                 :sha256 (get-in (data/orders-catalog) [:example/orders-v1 :sha256])}
        digest (:digest (data/local-orders input))]
    (doseq [data [{:kind :empty} fixture]]
      (let [current (assoc input :text (pr-str (assoc original :data data)))
            result (data/local-orders current)]
        (is (= data (get-in result [:plan :data])))
        (is (string? (:digest result)))
        (is (= result (data/local-orders current (:digest result))))
        (is (anomaly/anomaly? (data/local-orders current digest)))))))
