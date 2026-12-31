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
(ns ai.miniforge.sandbox-lifecycle.receipt-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.sandbox-lifecycle.interface.evidence :as evidence]
   [ai.miniforge.sandbox-lifecycle.report-test :as fixture]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} inventory
  [{:scope "fixture" :check "negative" :expected "refused" :source "test"}
   {:scope "fixture" :check "positive" :expected "available" :source "test"}
   {:scope "fixture" :check "withdrawal" :expected "refused" :source "test"}])

(def ^{:stratum 0} run (dissoc fixture/sample :checks))

(defn ^{:stratum 0} verify [value receipt]
  (let [data (fixture/utf8 (pr-str value))]
    (evidence/verify fixture/report-limit data (assoc receipt :sha256 (fixture/sha data)))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} rows (mapv #(assoc % :status :pass :evidence-ref (:check %)) inventory))

(deftest ^{:stratum 1} distinguish-incomplete-from-invalid
  (let [base (first inventory)
        receipt {:run run :inventory [base] :resolved {}}]
    (doseq [status [:fail :unrun]]
      (let [missing (assoc base :status status :missing-reason "offline")
            evidence (assoc base :status status :evidence-ref "one")]
        (is (= :incomplete (verify (assoc run :checks [missing]) receipt)))
        (is (= :incomplete (verify (assoc run :checks [evidence])
                                   (assoc-in receipt [:resolved "one"] {:run run :row evidence}))))
        (is (anomaly/anomaly? (verify (assoc run :checks [evidence]) receipt)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} compare-the-entire-run-and-every-protected-record
  (let [sample (assoc run :checks rows)
        refs (into {} (for [row rows] [(:check row) {:run run :row row}]))
        receipt {:run run :inventory inventory :resolved refs}
        check #(verify % receipt)]
    (is (= :verified-rows (check sample)))
    (is (= :verified-rows (check (assoc sample :metadata {"note" "Synthetic only"}))))
    (doseq [invalid [(update sample :checks pop) (update sample :checks conj (first rows))
                     (assoc sample :observer "another") (assoc sample :target :hosted)
                     (assoc sample :started-at "2025-12-31T22:22:22Z")
                     (assoc-in sample [:checks 1] (first rows))
                     (assoc-in sample [:checks 1 :scope] "foreign")
                     (assoc-in sample [:checks 1 :evidence-ref] "negative")]]
      (is (anomaly/anomaly? (check invalid))))
    (doseq [bad [(update receipt :resolved dissoc "positive")
                 (assoc-in receipt [:resolved "positive" :run :revision] "foreign")
                 (assoc-in receipt [:resolved "negative" :run :target] :real-local)
                 (assoc-in receipt [:resolved "withdrawal" :row :status] :fail)
                 (assoc-in receipt [:resolved "other"] (get refs "negative"))
                 (update receipt :inventory conj (first inventory))
                 (assoc-in receipt [:inventory 1 :source] "other")
                 (assoc-in receipt [:inventory 1 :expected] "changed")]]
      (is (anomaly/anomaly? (verify sample bad))))
    (is (anomaly/anomaly? (evidence/verify fixture/report-limit (fixture/utf8 (pr-str sample)) (sorted-map "x" true))))))

(deftest ^{:stratum 2} refuse-ambiguous-receipt-bindings
  (let [sample (assoc run :checks rows)
        refs (into {} (for [row rows] [(:check row) {:run run :row row}]))
        receipt {:run run :inventory inventory :resolved refs}
        alias (sorted-map-by (fn [x y] (compare (.toLowerCase ^String x) (.toLowerCase ^String y)))
                             "NEGATIVE" (refs "negative") "positive" (refs "positive") "withdrawal" (refs "withdrawal"))]
    (doseq [bad [(assoc receipt :resolved alias)
                 (assoc-in receipt [:run :adapters] (sorted-map :orders "fixture"))
                 (assoc-in receipt [:resolved "withdrawal" :row] (sorted-map "wrong" "field"))
                 (assoc-in receipt [:inventory 0] (sorted-map "wrong" "type"))
                 (assoc-in receipt [:resolved "positive" :run :adapters] (sorted-map :orders "fixture"))]]
      (is (anomaly/anomaly? (verify sample bad))))
    (is (anomaly/anomaly? (verify (assoc-in sample [:checks 1 :evidence-ref] "negative")
                                  (update receipt :resolved dissoc "positive"))))
    (is (anomaly/anomaly? (verify (assoc-in sample [:checks 1] (first rows))
                                  (-> receipt
                                      (assoc-in [:inventory 1] (first inventory))
                                      (update :resolved dissoc "positive")))))))

(comment (clojure.test/run-tests 'ai.miniforge.sandbox-lifecycle.receipt-test))
