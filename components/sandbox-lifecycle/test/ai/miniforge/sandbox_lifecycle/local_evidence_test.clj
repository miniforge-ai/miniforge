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
(ns ai.miniforge.sandbox-lifecycle.local-evidence-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.sandbox-lifecycle.interface.local-evidence :as local]
   [ai.miniforge.sandbox-lifecycle.report-test :as fixture]
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} manifest
  (slurp (io/resource "config/sandbox-lifecycle/local-orders.edn") :encoding "UTF-8"))

(defn- ^{:stratum 0} check [run inventory order]
  (let [rows (mapv #(merge {:status :pass :evidence-ref (str "ref-" (:check %))} %) inventory)
        inventory (mapv #(dissoc % :status) inventory)
        report (fixture/utf8 (pr-str (assoc run :checks rows)))
        resolved (into {} (for [row rows] [(:evidence-ref row) {:run run :row row}]))]
    (local/verify (alength report) report
                  {:run run :inventory inventory :sha256 (fixture/sha report) :resolved resolved}
                  (when order (mapv #(str "ref-" %) order)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} bind-local-reports-to-independent-control-order
  (let [revision (fixture/sha (fixture/utf8 manifest))
        run (assoc (dissoc fixture/sample :checks) :target :real-local :inventory-revision revision)
        profile (edn/read-string manifest)
        phases (:phases profile)
        inventory (vec (for [[_ cases] phases [scope id source expected] cases]
                         {:scope scope :check id :source source :expected expected}))
        order (mapv :check inventory)]
    (is (= "ced4e77fce5d0cad2e8feae51f70dd5beb37cf71c961bbf7201fdd6fb5e95623" revision))
    (is (= [:deny :exercise :withdraw :residue] (mapv first phases)))
    (is (= 61 (count inventory) (count (set order))))
    (doseq [op (:required profile)]
      (is (contains? (set order) (str "deny-" op)))
      (is (contains? (set order) (str "allow-" op))))
    (is (= (set (map #(str "A" %) (range 1 11))) (set (map :scope inventory))))
    (is (= :verified-rows (check run (vec (reverse inventory)) order)))
    (is (= :verified-rows (check run inventory (assoc order 0 (second order) 1 (first order)))))
    (doseq [status [:fail :unrun]]
      (is (= :incomplete (check run (assoc-in inventory [0 :status] status) nil))))
    (is (anomaly/anomaly? (check run (pop inventory) (pop order))))
    (is (anomaly/anomaly? (check run (assoc-in inventory [0 :source] "different") order)))
    (doseq [bad [nil (pop order) (conj order "unlisted") (vec (reverse order)) (assoc order 0 (second order))]]
      (is (anomaly/anomaly? (check run inventory bad))))
    (doseq [bad [(assoc run :target :hosted) (assoc run :target :synthetic)
                 (assoc run :inventory-revision "old")]]
      (is (anomaly/anomaly? (check bad inventory order))))))
