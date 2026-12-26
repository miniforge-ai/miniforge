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
   at least the floor, so a git stopped there can remove its lock files,
   and waits for every snapshotted descendant, not only the child."
  (:require [ai.miniforge.dag-executor.protocols.impl.runtime.process :as sut]
            [ai.miniforge.dag-executor.protocols.impl.runtime.process-shutdown :as shutdown]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} passed-ms
  "Time left before a deadline that passed 5 ms ago."
  -5)

(def ^{:stratum 0 :private true} git-floor-ms
  "Provisioning's SIGTERM floor (`deadline/git-bound`)."
  200)

(def ^{:stratum 0 :private true} no-floor-ms
  "A strict call's SIGTERM floor outside provisioning."
  0)

(def ^{:stratum 0 :private true} minute-left-ms
  "Time left that is more than the graceful wait."
  60000)

(def ^{:stratum 0 :private true} short-left-ms
  "Time left that is less than the graceful wait and more than the floor."
  600)

(defn- ^{:stratum 0} stop-call
  "The [after-SIGTERM after-SIGKILL awaited] arguments
   `destroy-process-tree-by!` gives `shutdown/stop!`, with LEFT-MS before
   the deadline and FLOOR-MS."
  [left-ms floor-ms]
  (let [seen (atom nil)]
    (with-redefs [shutdown/stop! (fn [_ grace-ms forced-ms awaited] (reset! seen [grace-ms forced-ms awaited]))]
      (sut/destroy-process-tree-by! (+ (System/nanoTime) (* left-ms 1000000)) floor-ms nil)
      @seen)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} stop-waits
  "The [after-SIGTERM after-SIGKILL] waits of `stop-call`."
  [left-ms floor-ms]
  (subvec (stop-call left-ms floor-ms) 0 2))

(deftest ^{:stratum 1} test-a-call-stopped-at-its-deadline-waits-for-every-descendant
  (testing "given a call stopped at its deadline → its waits are for the whole
            snapshotted tree"
    (is (= :tree (peek (stop-call passed-ms git-floor-ms))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-call-stopped-at-its-deadline-waits-the-floor-after-sigterm
  (testing "given the deadline passed and a 200 ms floor → 200 ms after SIGTERM,
            then the graceful wait after SIGKILL"
    (is (= [git-floor-ms sut/graceful-shutdown-ms] (stop-waits passed-ms git-floor-ms))))
  (testing "given the deadline passed and no floor → no wait after SIGTERM"
    (is (zero? (first (stop-waits passed-ms no-floor-ms))))))

(deftest ^{:stratum 2} test-a-call-stopped-before-its-deadline-waits-what-is-left
  (testing "given more left than the graceful wait → the graceful wait"
    (is (= sut/graceful-shutdown-ms (first (stop-waits minute-left-ms git-floor-ms)))))
  (testing "given less left than the graceful wait, more than the floor → what is left"
    (is (<= git-floor-ms (first (stop-waits short-left-ms git-floor-ms)) short-left-ms))))

(comment (clojure.test/run-tests 'ai.miniforge.dag-executor.protocols.impl.runtime.process-strict-stop-test))
