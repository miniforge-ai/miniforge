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
(ns ai.miniforge.agent-environment.readiness-conformance-test
  (:require
   [ai.miniforge.agent-environment.controller :as controller]
   [ai.miniforge.agent-environment.fake.world :as world]
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.agent-environment.ledger-faults :as faults]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} outcomes
  [make-provider]
  (into {} (map (juxt :check/id :check/outcome)) (env/run-readiness-conformance {:make-provider make-provider})))

(defn- ^{:stratum 0} serving-the-absent-service
  "A fake whose environments have the Service the suite's failing check names."
  []
  (env/fake-provider {:fake/observed-fn #(assoc % :observed/services [{:service/name "mf-conformance-absent"
                                                                       :service/ports #{80}
                                                                       :service/ready-endpoints #{"absent-0"}}])}))

(deftest ^{:stratum 0} test-fake-provider-passes-the-readiness-suite
  (doseq [{:check/keys [id outcome detail]} (env/run-readiness-conformance {:make-provider env/fake-provider})]
    (is (= :check/passed outcome) (str id " " detail))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-provider-without-the-port-or-reaching-an-absent-service-fails
  (is (= {:check/judge-reads-state-and-runs-checks :check/failed :check/readiness-port-refuses-another-uid :check/failed
          :check/readiness-observe-bounded :check/failed
          :check/receipts-valid-and-unqualified :check/passed :check/cleanup-confirmed :check/passed}
         (outcomes #(faults/counting (env/fake-provider) (atom {}) (atom {})))))
  (is (= :check/failed (:check/judge-reads-state-and-runs-checks (outcomes serving-the-absent-service)))))

(deftest ^{:stratum 1} test-a-port-that-runs-a-check-for-another-uid-fails
  (with-redefs [world/checking! (fn [_ _ _ _ check _] {:result/check (:check/name check) :result/exit-code 0})]
    (is (= :check/failed (:check/readiness-port-refuses-another-uid (outcomes env/fake-provider))))))

(deftest ^{:stratum 1} test-a-provider-whose-every-check-fails-fails-the-judge-check
  (with-redefs [controller/pause (constantly true)]
    (is (= :check/failed (:check/judge-reads-state-and-runs-checks
                          (outcomes #(env/fake-provider {:fake/exec-fn (constantly {:exec/exit 1 :exec/stdout ""
                                                                                    :exec/stderr ""})})))))))

(deftest ^{:stratum 1} test-a-provider-whose-read-overruns-a-short-budget-fails
  (let [overrunning #(env/fake-provider {:fake/observe-ms 1500
                                         :fake/wait! (fn [ms] (when (< ms 1000) (Thread/sleep 1500)))})]
    (is (= :check/failed (:check/readiness-observe-bounded (outcomes overrunning))))))
