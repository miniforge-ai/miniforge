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
(ns ai.miniforge.pr-lifecycle.branch-rebase.remote-address-test
  (:require
   [ai.miniforge.pr-lifecycle.branch-rebase.remote-address :as remote-address]
   [babashka.fs :as fs]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} only-windows-has-drives-test
  (testing "given one letter before an address's colon → on Windows it is a drive of this machine, unless it names a helper, and elsewhere a host that ssh reaches"
    (is (= [["file" nil nil] [nil nil nil]]
           (for [windows? [true false]]
             (with-redefs [fs/windows? (constantly windows?)]
               (mapv remote-address/local-transport ["c:/repos/project.git" "c::repos" "c://repos"])))))))
