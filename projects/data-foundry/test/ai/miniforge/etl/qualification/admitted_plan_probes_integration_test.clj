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
(ns ai.miniforge.etl.qualification.admitted-plan-probes-integration-test
  "The admitted-plan gate's probe of the ETL entry point's backends, which
   runs a whole pack on local files."
  (:require
   [ai.miniforge.etl.qualification.admitted-plan-workspace :as workspace]
   [ai.miniforge.etl.qualification.files :as files]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-a-pack-runs-only-on-a-backend-there-is
  (files/with-temp-dir
    (fn [dir]
      (testing "the local backend → the pack runs and publishes"
        (is (= {:success? true :anomaly nil :scheduled? true :published? true}
               (workspace/run-pack-on dir :local))))
      (testing "a backend that does not exist → refused as unsupported, nothing run or published"
        (is (= {:success? false :anomaly :unsupported :scheduled? false :published? false}
               (workspace/run-pack-on dir :remote)))))))
