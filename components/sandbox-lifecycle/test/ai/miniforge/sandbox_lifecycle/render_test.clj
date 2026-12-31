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
(ns ai.miniforge.sandbox-lifecycle.render-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.sandbox-lifecycle.interface.evidence :as evidence]
   [ai.miniforge.sandbox-lifecycle.interface.local-evidence :as local]
   [ai.miniforge.sandbox-lifecycle.receipt-test :as fx]
   [ai.miniforge.sandbox-lifecycle.report-test :as fixture]
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} inputs [run]
  (let [pass (first fx/rows)
        failure (assoc (second fx/rows) :status :fail)
        unrun (assoc (last fx/inventory) :status :unrun :missing-reason "No observer")]
    {:receipt {:run run :inventory fx/inventory
               :resolved {"positive" {:run run :row failure} "negative" {:run run :row pass}}}
     :rows [pass failure unrun]}))

(defn- ^{:stratum 0} inventory-entry [[scope id source expected]]
  {:scope scope :check id :source source :expected expected})

(defn- ^{:stratum 0} check-report [checks receipt gaps]
  (let [{:keys [data sha256]} (evidence/render fixture/report-limit receipt gaps)]
    (local/verify fixture/report-limit data (assoc receipt :sha256 sha256) checks)))

(defn- ^{:stratum 0} constrained-print [render]
  (binding [*print-length* 1 *print-level* 1 *print-meta* true *print-readably* false]
    (render fixture/report-limit)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} preserve-the-orders-inventory
  (let [manifest (slurp (io/resource "config/sandbox-lifecycle/local-orders.edn") :encoding "UTF-8")
        revision (fixture/sha (fixture/utf8 manifest))
        run (assoc fx/run :target :real-local :inventory-revision revision)
        phases (:phases (edn/read-string manifest))
        inventory (mapv inventory-entry (mapcat second phases))
        rows (mapv #(assoc % :status :pass :evidence-ref (:check %)) inventory)
        records (into {} (for [row rows] [(:check row) {:run run :row row}]))
        full {:inventory inventory :resolved records :run run}
        partial-run (update full :resolved dissoc (:check (first rows)))
        check (partial check-report (mapv :check rows))]
    (is (= 61 (count inventory)))
    (is (= :verified-rows (check full [])))
    (is (= :incomplete (check partial-run [(assoc (first inventory) :status :fail :missing-reason "Lost")])))
    (is (anomaly/anomaly? (evidence/render fixture/report-limit partial-run [(first rows)])))))

(deftest ^{:stratum 1} preserve-the-frozen-run
  (doseq [target [:synthetic :real-local]]
    (let [run (assoc fx/run :target target)
          {:keys [receipt rows]} (inputs run)
          gaps [(last rows)]
          render #(evidence/render % receipt gaps)
          {:keys [data sha256]} (constrained-print render)]
      (is (bytes? data))
      (when (bytes? data)
        (let [size (alength data)
              protected (assoc receipt :sha256 sha256)]
          (is (= (assoc run :checks rows) (edn/read-string (String. ^bytes data "UTF-8"))))
          (is (= sha256 (fixture/sha data)))
          (is (= sha256 (:sha256 (render size))))
          (is (anomaly/anomaly? (render (dec size))))
          (is (= :incomplete (evidence/verify size data protected)))
          (is (anomaly/anomaly? (evidence/verify size data (assoc-in protected [:run :target] :hosted))))
          (aset-byte data 0 (byte \space))
          (is (anomaly/anomaly? (evidence/verify size data protected))))))))

(deftest ^{:stratum 1} reject-conflicts-and-private-fields
  (let [{:keys [receipt rows]} (inputs fx/run)
        gap (last rows)
        ;; Exercise the first character past the report schema's reason limit.
        oversized-reason (apply str (repeat (inc 256) "a"))]
    (doseq [bad [nil [] [gap gap] [gap (second rows)] [(assoc gap :status :pass)]
                 [(assoc gap :detail "private")] [(assoc gap :source "other")]
                 [(assoc gap :missing-reason oversized-reason)]]]
      (is (anomaly/anomaly? (evidence/render fixture/report-limit receipt bad))))
    (doseq [bad [nil (assoc receipt :sha256 "provided") (assoc receipt :raw "private") (sorted-map)
                 (assoc-in receipt [:run :metadata] {"detail" "private"})
                 (assoc-in receipt [:run :checks] [])
                 (assoc-in receipt [:run :started-at] "bad")
                 (assoc-in receipt [:run :raw] "private")
                 (assoc-in receipt [:resolved "positive" :row :detail] "private")
                 (assoc-in receipt [:resolved "positive" :run :target] :real-local)
                 (update receipt :inventory conj (first fx/inventory))
                 (update receipt :resolved dissoc "positive")]]
      (is (anomaly/anomaly? (evidence/render fixture/report-limit bad [gap]))))))

(comment (preserve-the-frozen-run))
