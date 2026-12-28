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
(ns ai.miniforge.phase-software-factory.implement-result-usage-test
  "When the curator's result stands in for the implementer's, the
   implementer turn's unknown-usage mark survives with its spend (#2378)."
  (:require
   [clojure.test :refer [deftest testing is]]
   [ai.miniforge.phase-software-factory.implement-result :as implement-result]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} with-implementer-spend-keeps-the-mark-test
  (testing "the curator's no-files failure keeps the turn's unknown usage"
    (let [curator {:status :error :metrics {:tokens 0 :duration-ms 3}}
          impl {:status :error :metrics {:tokens 0 :duration-ms 9 :usage-unavailable? true}}]
      (is (= {:tokens 0 :duration-ms 3 :usage-unavailable? true}
             (:metrics (implement-result/with-implementer-spend curator impl))))))
  (testing "the curator stand-in keeps an incomplete cost too"
    (is (true? (get-in (implement-result/with-implementer-spend
                         {:metrics {:tokens 0 :duration-ms 3}}
                         {:metrics {:tokens 900 :cost-usd 0.5 :usage-unavailable? true
                                    :cost-unavailable? true}})
                       [:metrics :cost-unavailable?]))))
  (testing "measured spend carries over without a mark"
    (is (= {:tokens 120 :duration-ms 3 :cost-usd 0.01}
           (:metrics (implement-result/with-implementer-spend
                       {:metrics {:tokens 0 :duration-ms 3}}
                       {:metrics {:tokens 120 :cost-usd 0.01}}))))))
