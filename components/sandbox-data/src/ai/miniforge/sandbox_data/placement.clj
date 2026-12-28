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
(ns ai.miniforge.sandbox-data.placement
  "Bind the local two-service fixture to immutable Kubernetes inputs."
  (:require
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.sandbox-data.orders :as orders]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} pin [kind value]
  (let [bytes (signing/canonical-bytes value)]
    {:kind kind :version "1" :sha256 (orders/digest bytes) :content bytes}))

(defn- ^{:stratum 0} service [image role port]
  {:service/name role :service/image image
   :service/command ["/usr/bin/python3" "-IBS" "/fixture.py" role]
   :service/limits {:limits/cpu-millicores 100 :limits/memory-mib 96 :limits/ephemeral-storage-mib 64}
   :service/ready {:probe/exec ["/usr/bin/python3" "-IBS" "-c"
                                (str "import socket;socket.create_connection(('127.0.0.1'," port "),2).close()")]}})

(defn ^{:stratum 0} compatible? [input]
  (and (map? input) (not (sorted? input)) (not (record? input))
       (= #{:limits :text :image :target} (set (keys input)))
       (string? (:image input))
       (re-matches #"\Alocalhost:5000/sbx/orders@sha256:[0-9a-f]{64}\z" (:image input))
       (every? (fn [path]
                 (let [m (get-in input path)]
                   (and (map? m) (not (record? m)) (not (sorted? m)))))
               [[:limits] [:target] [:target :capabilities] [:target :capabilities :capabilities/max-limits]])
       (not (sorted? (get-in input [:target :verified-isolation])))
       (not (sorted? (get-in input [:target :capabilities :capabilities/isolation])))
       (false? (get-in input [:target :preview?]))
       (= :none (get-in input [:target :egress]))))

(defn ^{:stratum 0} workspace [plan services]
  (let [{:keys [readiness limits]} plan
        available (apply merge-with - limits (map :service/limits services))]
    (when (and (= :provider/kubernetes (:provider plan))
               (= :none (:egress plan)) (= :disabled (:preview plan))
               (= [:db :api] (:order plan))
               (= [{:name :db :artifact :example/orders-db-v1 :depends-on [] :ports []}
                   {:name :api :artifact :example/orders-api-v1 :depends-on [:db] :ports [8080]}]
                  (:services plan))
               (= 1 (count readiness))
               (= :api (:service (first readiness)))
               (= :example/read-overdue-order (:check (first readiness)))
               (every? pos-int? (vals available)))
      available)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} inputs [image]
  (let [db (service image "db" 9090)
        api (service image "api" 8080)]
    {:services [db api]
     :catalog (assoc (orders/catalog)
                     :example/orders-db-v1 (pin :artifact db)
                     :example/orders-api-v1 (pin :artifact api)
                     :example/read-overdue-order (pin :check [:orders/read :challenge-v1 :revision :tenant :environment]))}))
