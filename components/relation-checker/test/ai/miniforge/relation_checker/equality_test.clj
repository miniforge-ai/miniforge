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
(ns ai.miniforge.relation-checker.equality-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.relation-checker.decision-test :as fx]
   [ai.miniforge.relation-checker.fixtures :as fixture]
   [ai.miniforge.relation-checker.interface :as checker]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} single [entries]
  (into (sorted-map-by (constantly 0)) entries))

(deftest ^{:stratum 0} ambiguous-index-cannot-silently-replace-a-binding
  (let [pair (fn [k a b]
               (let [position #(-> % meta :index)]
                 (sorted-map-by #(compare (position %1) (position %2))
                                (with-meta k {:index 1}) a (with-meta k {:index 2}) b)))
        duplicate (pair [:tenant fx/person] #{} #{[fixture/issuer "dev"]})
        [key bindings] (first (:bindings fixture/policy))]
    (is (= 2 (count duplicate)))
    (is (= :indeterminate
           (fx/check-access (assoc fx/snapshot :assignments duplicate) fx/alice :sandbox/read fx/own)))
    (is (anomaly/anomaly? (checker/activate (assoc fixture/policy :bindings (pair key bindings bindings)))))))

(deftest ^{:stratum 0} preserve-explicit-denial-after-inheritance
  (let [rules (assoc-in fixture/policy [:sets fixture/developer :deny] (sorted-set :sandbox/read))
        check (checker/activate rules)]
    (is (= :deny (check fx/snapshot fx/alice :sandbox/read fx/own)))
    (is (= :allow (check fx/snapshot fx/alice :sandbox/exec fx/own)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} decisions-use-exact-identity
  (let [people (single {fx/human-id fx/person})
        check #(fx/check-access %1 %2 :sandbox/read fx/own)]
    (doseq [snapshot [(assoc fx/snapshot :controllers people)
                      (update fx/snapshot :assignments single)
                      (update fx/snapshot :controllers #(into (sorted-map) %))]]
      (is (= :allow (check snapshot fx/alice)))
      (is (= :deny (check snapshot fx/bob)))
      (is (= :deny (check snapshot fx/worker)))
      (is (= [fx/own] (checker/visible fx/check-access snapshot fx/alice [fx/own])))
      (is (= [] (checker/visible fx/check-access snapshot fx/bob [fx/own]))))))

(deftest ^{:stratum 1} decisions-use-exact-groups-and-permissions
  (let [check (checker/activate (update fixture/policy :bindings single))]
    (is (= :allow (check fx/snapshot fx/alice :sandbox/read fx/own)))
    (doseq [group [[fixture/issuer "ops"] ["unmapped.invalid" "dev"]]]
      (let [snapshot (assoc-in fx/snapshot [:assignments [:tenant fx/person]] #{group})]
        (is (= :indeterminate (check snapshot fx/alice :sandbox/read fx/own))))))
  (let [reader (-> fixture/policy
                   (assoc :sets (single (select-keys (:sets fixture/policy) [fixture/reader])))
                   (assoc-in [:bindings [fixture/tenant fixture/issuer "dev"] 0 :set] fixture/reader))
        broad (sorted-set-by (constantly 0) :sandbox/read)
        check (checker/activate (assoc-in reader [:sets fixture/reader :allow] broad))]
    (is (= :allow (check fx/snapshot fx/alice :sandbox/read fx/own)))
    (is (= :deny (check fx/snapshot fx/alice :sandbox/exec fx/own)))
    (is (anomaly/anomaly? (checker/activate (assoc fixture/policy :sets (:sets reader)))))))
