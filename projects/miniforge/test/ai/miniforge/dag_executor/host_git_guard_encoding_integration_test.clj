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
(ns ai.miniforge.dag-executor.host-git-guard-encoding-integration-test
  "The guard's drift warning on a rewrite whose key holds a byte outside
   UTF-8: it shows the byte as `\\xFF`. A project test: its best warm run of
   three takes over 100 ms."
  (:require
   [ai.miniforge.dag-executor.host-git-guard.encoding-fixtures :as fx]
   [ai.miniforge.dag-executor.protocols.impl.host-guarded.lifecycle :as lifecycle]
   [clojure.java.shell :as shell]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-a-drift-warning-shows-the-bytes-as-text
  (fx/with-repo
    (fn [repo original]
      (let [warnings (atom [])]
        (lifecycle/reset-state!)
        (try
          (binding [shell/*sh-env*     fx/utf-8-environment
                    lifecycle/*warn-fn* #(swap! warnings conj %)]
            (lifecycle/acquire! fx/stub-delegate "task-bytes" {:repo-path (str repo)})
            (fx/write-config! repo original "[url \"https://h.invalid/\u00ff/\"]\n\tinsteadOf = https://o.invalid/\n")
            (lifecycle/release! fx/stub-delegate "env-bytes"))
          (testing "given a rewrite named with byte 0xFF added during a run → the warning writes it as \\xFF"
            (is (= 1 (count @warnings)))
            (is (str/includes? (first @warnings) "h.invalid/\\\\xFF/"))
            (is (not (str/includes? (first @warnings) "\u00ff"))))
          (finally (lifecycle/reset-state!)))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
