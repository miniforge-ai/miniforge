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
(ns ai.miniforge.workflow.dag-merge-git-test
  "A merge's git under the run's deadline: the timeout and grace
   `run-git` gives `subprocess/run-bounded` leave room, before the
   deadline, for each wait of the stop that follows a timeout (N11 §2.2)."
  (:require
   [ai.miniforge.clock.interface :as clock]
   [ai.miniforge.subprocess.interface :as subprocess]
   [ai.miniforge.workflow.dag-merge-git :as merge-git]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private now-ms
  "The epoch millisecond the fixed test clock reads."
  1000000)

(def ^{:stratum 0} ^:private budgets
  "Time left before the deadline, and the timeout and grace git's run
   gets for it with the shipped 2 s stop grace. The stop may wait its
   grace three times (after SIGTERM, after SIGKILL, and for the output),
   so the timeout is the time left less three graces, each at most a
   quarter of the time left."
  [{:left-ms 60000 :timeout-ms 54000 :grace-ms 2000}
   {:left-ms 4000  :timeout-ms 1000  :grace-ms 1000}
   {:left-ms 400   :timeout-ms 100   :grace-ms 100}
   {:left-ms 3     :timeout-ms 3     :grace-ms 0}])

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} run-bounded-opts
  "The options `run-git` gives `subprocess/run-bounded` with LEFT-MS
   before its deadline."
  [left-ms]
  (let [seen (atom nil)]
    (with-redefs [clock/now-ms           (constantly now-ms)
                  subprocess/run-bounded (fn [_ opts]
                                           (reset! seen (select-keys opts [:timeout-ms :grace-ms]))
                                           {:outcome :exited :exit 0 :out "" :err ""})]
      (binding [merge-git/*deadline-ms* (+ now-ms left-ms)]
        (merge-git/run-git "." "--version")))
    @seen))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-merge-git-leaves-time-for-each-wait-of-its-stop
  (doseq [{:keys [left-ms timeout-ms grace-ms]} budgets]
    (testing (str "given " left-ms " ms left → git runs " timeout-ms " ms with a " grace-ms
                  " ms grace, so its stop's three waits end by the deadline")
      (is (= {:timeout-ms timeout-ms :grace-ms grace-ms} (run-bounded-opts left-ms))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.workflow.dag-merge-git-test)
  :leave-this-here)
