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
(ns ai.miniforge.etl.qualification.record-outcomes-test
  "`bb qualify` can find the record outcomes gate, and the gate is one the
   qualification harness accepts."
  (:require
   [ai.miniforge.etl.qualification.files :refer [workspace-root]]
   [ai.miniforge.etl.qualification.record-outcomes :as record-outcomes]
   [ai.miniforge.qualification.interface :as qualification]
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is testing]]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-gate-is-registered
  (testing "given the registry of gates → the gate is valid, and bb qualify launches this namespace for its id"
    (let [registry (edn/read-string (slurp (io/file (workspace-root) "resources/qualification/gates.edn")))
          entry    (get registry (:gate/id record-outcomes/gate))]
      (is (m/validate qualification/Gate record-outcomes/gate))
      (is (= 'ai.miniforge.etl.qualification.record-outcomes (:ns entry)))
      (is (some? (ns-resolve (:ns entry) '-main))))))
