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
(ns ai.miniforge.etl.qualification.admitted-plan-probes-test
  "The admitted-plan gate's probes observe what the product code does:
   admission and decoding, single stages, spawning again, refusals, the ETL
   entry point's backends, and files that name the Temporal SDK."
  (:require
   [ai.miniforge.etl.qualification.admitted-plan-faults :as faults]
   [ai.miniforge.etl.qualification.admitted-plan-probes :as probes]
   [ai.miniforge.etl.qualification.admitted-plan-workspace :as workspace]
   [ai.miniforge.etl.qualification.files :as files]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-admission-is-observed
  (let [{:keys [admitted valid? again conflict altered evaluated?]} (probes/admission)]
    (testing "the same request again → the same valid plan; other inputs under its key → a conflict"
      (is (true? valid?))
      (is (= admitted again))
      (is (= :conflict conflict)))
    (testing "each altered JSON → refused, and the code in two of them does not run"
      (is (= (set (keys faults/altered-json)) (set (keys altered))))
      (is (= #{:invalid-input} (set (vals altered))) (pr-str altered))
      (is (false? evaluated?)))))

(deftest ^{:stratum 0} test-each-stage-case-ends-as-expected
  (let [outcomes (probes/stage-outcomes)]
    (doseq [{:case/keys [id expect]} faults/stage-cases]
      (testing (str "stage case " (name id))
        (is (= expect (get outcomes id)))))))

(deftest ^{:stratum 0} test-spawning-again-names-the-same-children
  (testing "two attempts, each on a newly bound plan → the two ids derived from the parent's id and the children's names"
    (let [{:keys [attempts derived]} (probes/spawned-again)]
      (is (= 2 (count derived)))
      (is (= [derived derived] attempts)))))

(deftest ^{:stratum 0} test-refusals-come-before-any-effect
  (doseq [[id run] (files/with-temp-dir probes/refusals)]
    (testing (str "a plan with an " (name id) " → admitted, then refused with no connector call, no run and no file")
      (is (= {:admitted? true :success? false :scheduled? false :calls [] :published? false}
             (select-keys run [:admitted? :success? :scheduled? :calls :published?])))
      (is (string? (:error run))))))

(deftest ^{:stratum 0} test-a-pack-runs-only-on-a-backend-there-is
  (files/with-temp-dir
    (fn [dir]
      (testing "the local backend → the pack runs and publishes"
        (is (= {:success? true :anomaly nil :scheduled? true :published? true}
               (workspace/run-pack-on dir :local))))
      (testing "a backend that does not exist → refused as unsupported, nothing run or published"
        (is (= {:success? false :anomaly :unsupported :scheduled? false :published? false}
               (workspace/run-pack-on dir :remote)))))))

(deftest ^{:stratum 0} test-temporal-scan-finds-a-mention
  (testing "given a path with one file that requires the SDK, one that does not, and a path that is gone → the first is named, and the missing path has no files"
    (files/with-temp-dir
      (fn [dir]
        (spit (io/file dir "backend.clj") "(ns b (:import (io.temporal.client WorkflowClient)))")
        (spit (io/file dir "plan.clj") "(ns p) ; temporal order")
        (is (= {"."    {:files 2 :naming-temporal ["backend.clj"]}
                "gone" {:files 0 :naming-temporal []}}
               (workspace/temporal-mentions dir ["." "gone"])))))))
