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
(ns ai.miniforge.sandbox-lifecycle.binding-test
  (:require
   [ai.miniforge.sandbox-lifecycle.fixtures :as fx]
   [ai.miniforge.sandbox-lifecycle.interface :as lifecycle]
   [cheshire.core :as json]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} basis
  {:tenant (fx/base "tenantId") :operation (fx/base "operationId") :producer "controller"
   :source nil :target nil :generation nil})

(defn- ^{:stratum 0} read-bound [expected event]
  (let [data (.getBytes ^String (json/generate-string event) "UTF-8")]
    (lifecycle/decode-bound-event "1.0" 4096 expected data)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} require-the-exact-authorized-context
  (let [unallocated (fx/sample "sandbox.decided")
        source (-> (fx/sample "sandbox.requested") (assoc-in ["payload" "action"] "clone")
                   (assoc "sourceEnvironmentId" "original"))
        clone (assoc (fx/sample "sandbox.access") "sourceEnvironmentId" "original"
                     "environmentId" "copy" "leaseGeneration" 8)
        target (assoc (fx/sample "sandbox.cleanup") "environmentId" "original")
        contexts [[basis unallocated] [(assoc basis :source "original") source]
                  [(assoc basis :source "original" :target "copy" :generation 8) clone]
                  [(assoc basis :target "original") target]]]
    (doseq [[expected event] contexts]
      (is (= event (read-bound expected event)))
      (doseq [[other _] contexts :when (not= other expected)]
        (is (= [:invalid-input {}] ((juxt :anomaly/type :anomaly/data) (read-bound other event)))))
      (doseq [bad [(assoc event "producer" "other") (assoc event "tenantId" (str (random-uuid)))
                   (assoc event "operationId" (str (random-uuid))) (assoc event "leaseGeneration" 7)]]
        (is (= :invalid-input (:anomaly/type (read-bound expected bad))))))
    (doseq [bad [nil (dissoc basis :source) (assoc basis :target "foreign") (assoc basis :extra 1)]]
      (is (= :invalid-input (:anomaly/type (read-bound bad unallocated)))))))
