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
(ns ai.miniforge.cli.workflow-runner.sandbox-test
  "Tests for container sandbox setup."
  (:require
   [ai.miniforge.cli.workflow-runner.sandbox :as sut]
   [ai.miniforge.cli.workflow-runner.sandbox-clone-target :as clone-target]
   [ai.miniforge.dag-executor.interface :as dag]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} prepare-sandbox-bootstraps-the-repo-at-acquire-test
  (testing "the repo and branch go to acquire-environment!, so the executor's
            bootstrap clones with a credential and records the remote that
            persist/restore and release authenticate against; there is no
            separate clone afterwards"
    (let [acquired (atom nil)
          cloned?  (atom false)]
      (with-redefs [dag/prepare-runtime-executor! (fn [_] (dag/ok {:executor :executor}))
                    dag/acquire-environment!      (fn [_ _ env-config]
                                                    (reset! acquired env-config)
                                                    (dag/ok {:environment-id "env-1"}))
                    dag/clone-and-checkout!       (fn [& _] (reset! cloned? true) (dag/ok {}))
                    clone-target/infer-repo-url   (fn [_ _] "https://github.com/o/r.git")
                    clone-target/infer-branch     (fn [_ _] "feature/x")]
        (let [r (sut/prepare-sandbox {} {})]
          (is (dag/ok? r))
          (is (= "env-1" (:environment-id (dag/unwrap r))))
          (is (= {:repo-url "https://github.com/o/r.git" :branch "feature/x"} @acquired))
          (is (false? @cloned?)))))))

(deftest ^{:stratum 0} setup-sandbox-context-carries-the-capsule-metadata-test
  (testing "the acquired capsule's metadata reaches the run's context, so a
            governed run can warn about its egress (N11-delta-2 EG.41)"
    (with-redefs [dag/prepare-runtime-executor! (fn [_] (dag/ok {:executor :executor}))
                  dag/acquire-environment!      (fn [& _] (dag/ok {:environment-id "env-1"
                                                                   :metadata {:egress/open? true}}))
                  clone-target/infer-repo-url   (fn [_ _] "https://github.com/o/r.git")
                  clone-target/infer-branch     (fn [_ _] "main")]
      (let [[context _release] (sut/setup-sandbox-context {} true {} {} true)]
        (is (= {:egress/open? true} (:environment-metadata context)))))))
