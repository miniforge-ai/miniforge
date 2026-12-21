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
(ns ai.miniforge.etl.main-options-test
  "How the JVM command reads the options of `run`."
  (:require
   [ai.miniforge.etl.main :as main]
   [ai.miniforge.etl.report :as report]
   [ai.miniforge.etl.runner :as runner]
   [ai.miniforge.schema.interface :as schema]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} run-with
  "What `run` with `options` hands the runner as the run to recover, or :none
   when it does not get that far, and its exit code."
  [& options]
  (let [given (atom :none)
        code  (atom nil)]
    (with-redefs [runner/run-pack (fn [_pipeline _env context]
                                    (reset! given (:outcomes/recover context))
                                    (schema/failure :pipeline-run "not run"))
                  main/exit!      (fn [exit-code]
                                    (reset! code exit-code)
                                    (throw (ex-info "exit" {})))]
      (with-out-str
        (try
          (apply main/-main "run" "pipeline.edn" "--env" "env.edn" options)
          (catch clojure.lang.ExceptionInfo _))))
    [@given @code]))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-recover-is-read-as-typed
  (testing "text that reads as data → handed on as text, so the runner refuses it and no new run starts"
    (doseq [typed ["false" "nil" "12" "0b5a1c1e-0000-4000-8000-000000000001"]]
      (is (= [typed report/failed-exit-code] (run-with "--recover" typed)))))
  (testing "no id after --recover → refused before the runner is called"
    (is (= [:none report/failed-exit-code] (run-with "--recover"))))
  (testing "no --recover → a new run"
    (is (= [nil report/failed-exit-code] (run-with)))))

(comment
  (run-with "--recover" "false"))
