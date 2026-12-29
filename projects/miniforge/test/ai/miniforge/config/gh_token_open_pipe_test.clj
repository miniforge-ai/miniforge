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
(ns ai.miniforge.config.gh-token-open-pipe-test
  "The gh token lookup's read of gh's output is bounded by its deadline.
   A project test: its gh leaves a child behind holding stdout, and the
   test waits out a deadline, longer than a brick test may take."
  (:require
   [ai.miniforge.config.profile :as profile]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-a-child-holding-gh-s-stdout-after-the-token-times-the-lookup-out
  (testing "given gh printing the token and one line break, then exiting while a child it started holds its
            stdout open past the deadline → :timeout, within the deadline, and not the token"
    (let [started (System/currentTimeMillis)]
      (is (= :timeout (#'profile/gh-cli-token ["sh" "-c" "sleep 2 & printf 'ghp_one\\n'"] 300)))
      (is (< (- (System/currentTimeMillis) started) 1500)))))
