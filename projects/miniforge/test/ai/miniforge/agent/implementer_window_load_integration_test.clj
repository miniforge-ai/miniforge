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
(ns ai.miniforge.agent.implementer-window-load-integration-test
  "implementer.edn's window settings are checked when
   `ai.miniforge.agent.implementer.prompt` loads. Reloading that namespace
   takes over 100 ms, so these run with the integration tests."
  (:require
   [ai.miniforge.agent.implementer.prompt :as impl-prompt]
   [ai.miniforge.agent.prompts :as prompts]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} reload-implementer-prompt!
  "Load `ai.miniforge.agent.implementer.prompt` again, as at startup."
  []
  (require 'ai.miniforge.agent.implementer.prompt :reload))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-bad-implementer-window-setting-stops-the-namespace-loading
  (testing "given implementer.edn with a negative reserve → loading implementer.prompt throws"
    (try
      (with-redefs [prompts/load-prompt-data (constantly {:prompt/context-window-reserve-tokens -1})]
        (is (thrown? Exception (reload-implementer-prompt!))))
      (finally (reload-implementer-prompt!))))
  (testing "given implementer.edn with a new inline cap → loading implementer.prompt reads it"
    (try
      (with-redefs [prompts/load-prompt-data (constantly {:prompt/max-inline-window-fraction 0.25})]
        (reload-implementer-prompt!)
        (is (= {:reserve 50000 :max-inline-fraction 0.25} impl-prompt/implementer-window)))
      (finally (reload-implementer-prompt!))))
  (testing "given the shipped implementer.edn again → its settings"
    (is (= {:reserve 50000 :max-inline-fraction 0.5} impl-prompt/implementer-window))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
