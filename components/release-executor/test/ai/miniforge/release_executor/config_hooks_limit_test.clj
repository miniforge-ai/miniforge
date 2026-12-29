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
(ns ai.miniforge.release-executor.config-hooks-limit-test
  "`git/config-hooks-failure`'s listing under a limit: the timeout it
   gives `shell/run-bounded`."
  (:require
   [ai.miniforge.release-executor.git :as git]
   [ai.miniforge.release-executor.shell :as shell]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-a-limit-shortens-the-config-listing
  (let [timeout (fn [& limit]
                  (let [seen (atom nil)]
                    (with-redefs [shell/run-bounded (fn [_ opts] (reset! seen (:timeout-ms opts)) {:exit 0 :out ""})]
                      (apply git/config-hooks-failure "/r" [] limit))
                    @seen))]
    (testing "given no limit → the listing runs config-list-timeout-ms"
      (is (= git/config-list-timeout-ms (timeout))))
    (testing "given a limit below it → the listing runs that long"
      (is (= 5 (timeout 5))))
    (testing "given a limit above it, or none left → config-list-timeout-ms, or 1 ms"
      (is (= git/config-list-timeout-ms (timeout (* 10 git/config-list-timeout-ms))))
      (is (= 1 (timeout -3))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.release-executor.config-hooks-limit-test)
  :leave-this-here)
