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
(ns ai.miniforge.compliance-scanner.scan-pack-config-test
  "A pack rule's file scope as the scanner's file predicate sees it."
  (:require [clojure.test :refer [deftest is testing]]
            [ai.miniforge.compliance-scanner.scan-pack-config :as sut]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} shell-rule
  "A content-scan rule scoped like bb-over-shell (740), with `applies-to`."
  [applies-to]
  {:rule/id         :std/bb-over-shell
   :rule/category   "740"
   :rule/title      "Use bb tasks for automation"
   :rule/detection  {:type :content-scan :pattern "^#!.*\\bbash\\b"}
   :rule/applies-to applies-to})

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} file-pred-honours-exclude-globs-test
  (let [file-pred (:file-pred (sut/pack-rule->detection-config
                               (shell-rule {:file-globs    ["**/*.sh"]
                                            :exclude-globs ["examples/demo-polyglot-repo/**"
                                                            "**/fixtures/**"]})))]
    (testing "an excluded path is not scanned"
      (is (false? (file-pred "examples/demo-polyglot-repo/scripts/setup.sh")))
      (is (false? (file-pred "components/x/test/fixtures/run.sh"))))
    (testing "other matching paths are scanned"
      (is (true? (file-pred "examples/demo/run-demo.sh")))
      (is (true? (file-pred "tools/release/run.sh"))))))

(deftest ^{:stratum 1} file-pred-without-exclude-globs-test
  (testing "a rule without exclude globs scans every path its globs match"
    (let [file-pred (:file-pred (sut/pack-rule->detection-config
                                 (shell-rule {:file-globs ["**/*.sh"]})))]
      (is (true? (file-pred "examples/demo-polyglot-repo/scripts/setup.sh")))
      (is (false? (file-pred "src/core.clj"))))))
