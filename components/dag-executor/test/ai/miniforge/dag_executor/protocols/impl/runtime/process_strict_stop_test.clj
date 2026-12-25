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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.process-strict-stop-test
  "The SIGTERM wait `destroy-process-tree-by!` gives a call that must end
   at its deadline: what is left before it, at most the graceful wait, and
   at least the floor, so a git stopped there can remove its lock files."
  (:require [ai.miniforge.dag-executor.protocols.impl.runtime.process :as sut]
            [ai.miniforge.dag-executor.protocols.impl.runtime.process-shutdown :as shutdown]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} stop-waits
  "The [after-SIGTERM after-SIGKILL] waits `destroy-process-tree-by!` asks
   `shutdown/stop!` for, with LEFT-MS before the deadline and FLOOR-MS."
  [left-ms floor-ms]
  (let [seen (atom nil)]
    (with-redefs [shutdown/stop! (fn [_ grace-ms forced-ms] (reset! seen [grace-ms forced-ms]))]
      (sut/destroy-process-tree-by! (+ (System/nanoTime) (* left-ms 1000000)) floor-ms nil)
      @seen)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-call-stopped-at-its-deadline-waits-the-floor-after-sigterm
  (testing "given the deadline passed and a 200 ms floor → 200 ms after SIGTERM,
            then the graceful wait after SIGKILL"
    (is (= [200 sut/graceful-shutdown-ms] (stop-waits -5 200))))
  (testing "given the deadline passed and no floor → no wait after SIGTERM"
    (is (= 0 (first (stop-waits -5 0))))))

(deftest ^{:stratum 1} test-a-call-stopped-before-its-deadline-waits-what-is-left
  (testing "given more left than the graceful wait → the graceful wait"
    (is (= sut/graceful-shutdown-ms (first (stop-waits 60000 200)))))
  (testing "given less left than the graceful wait, more than the floor → what is left"
    (is (<= 200 (first (stop-waits 600 200)) 600))))

(comment (clojure.test/run-tests 'ai.miniforge.dag-executor.protocols.impl.runtime.process-strict-stop-test))
