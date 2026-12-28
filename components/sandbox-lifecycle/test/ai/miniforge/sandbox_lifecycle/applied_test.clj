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
(ns ai.miniforge.sandbox-lifecycle.applied-test
  (:require
   [ai.miniforge.sandbox-lifecycle.interface.applied :as applied]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} limits [cpu memory disk]
  {:limits/cpu-millicores cpu :limits/memory-mib memory :limits/ephemeral-storage-mib disk})

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} sample []
  (let [scope {:target (random-uuid) :tenant (random-uuid) :operation (random-uuid)
               :run (random-uuid) :environment (random-uuid) :generation 1
               :uid (str (random-uuid) "/" (random-uuid)) :pod (random-uuid)
               :challenge (random-uuid)}
        workspace (limits 300 320 384)
        service (limits 100 96 64)
        approved {:scope scope :total (limits 500 512 512)
                  :limits {:workload workspace :db service :api service}}
        row (fn [name id budget quota memory]
              {:name name :id (apply str (repeat 64 id))
               :requests budget :limits budget :quota-us quota :period-us 100000 :memory-bytes memory})]
    [approved {:scope scope :containers [(row :workload "a" workspace 30000 335544320)
                                         (row :api "b" service 10000 100663296)
                                         (row :db "c" service 10000 100663296)]}]))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} reject-incomplete-or-unrelated-inventory
  (let [[expected actual] (sample)
        check? #(applied/matches? expected %)
        rows (:containers actual)]
    (doseq [bad [nil (sorted-map "other" true) {} (assoc actual :extra true)
                 (assoc actual :containers (pop rows)) (update actual :containers conj (first rows))
                 (assoc-in actual [:containers 0] (sorted-map "other" 1))
                 (assoc-in actual [:containers 2 :name] :api)
                 (assoc-in actual [:containers 1 :id] (get-in rows [0 :id]))]]
      (is (false? (check? bad))))
    (doseq [field (keys (:scope expected))]
      (is (false? (check? (assoc-in actual [:scope field] (random-uuid)))))
      (is (false? (applied/matches? (update expected :scope dissoc field)
                                    (update actual :scope dissoc field)))))
    (doseq [bad [(sorted-map "other" true) (assoc expected :grant true)
                 (assoc expected :limits (sorted-map "other" 1))
                 (assoc-in expected [:limits :db] (sorted-map "other" 1))
                 (assoc-in expected [:total :limits/memory-mib] Long/MAX_VALUE)]]
      (is (false? (applied/matches? bad actual))))
    (doseq [[field value] [[:generation 2] [:uid "cluster//namespace"] [:unknown true]]]
      (is (false? (applied/matches? (assoc-in expected [:scope field] value)
                                    (assoc-in actual [:scope field] value)))))
    (is (false? (check? (assoc-in actual [:scope :uid] (str (random-uuid) "/" (random-uuid))))))
    (is (true? (check? actual)))))

(deftest ^{:stratum 2} compare-runtime-controls-and-budget
  (let [[expected actual] (sample)
        check? #(applied/matches? expected %)]
    (doseq [i (range 3)
            path [[:quota-us] [:period-us] [:memory-bytes]
                  [:limits :limits/ephemeral-storage-mib]
                  [:requests :limits/cpu-millicores] [:limits :limits/memory-mib]]]
      (is (false? (check? (update-in actual (into [:containers i] path) inc)))))
    (doseq [value [0 -1 nil "max" 30000.0 Long/MAX_VALUE]]
      (is (false? (check? (assoc-in actual [:containers 0 :quota-us] value)))))
    (is (false? (applied/matches? (update-in expected [:total :limits/cpu-millicores] dec) actual)))
    (is (true? (check? (-> actual
                           (assoc-in [:containers 0 :quota-us] 15000)
                           (assoc-in [:containers 0 :period-us] 50000)))))))
