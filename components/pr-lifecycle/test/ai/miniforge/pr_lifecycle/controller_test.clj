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
(ns ai.miniforge.pr-lifecycle.controller-test
  "Unit tests for the PR lifecycle controller state machine.

   Tests controller creation, state initialization, configuration,
   state machine transitions, invalid transition rejection,
   fix iteration enforcement, history tracking, and the extracted
   PR creation step functions."
  (:require
   [clojure.test :refer [deftest testing is]]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.pr-lifecycle.controller :as controller]
   [ai.miniforge.pr-lifecycle.controller-state :as state]
   [ai.miniforge.pr-lifecycle.controller-config :as controller-config]
   [ai.miniforge.pr-lifecycle.merge :as merge]
   [ai.miniforge.pr-lifecycle.messages :as messages]
   [ai.miniforge.pr-lifecycle.events :as events]
   [ai.miniforge.pr-lifecycle.fix-loop :as fix]
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.release-executor.interface :as release]
   [ai.miniforge.schema.interface :as schema]))

;------------------------------------------------------------------------------ Layer 0

;------------------------------------------------------------------------------ Test Data
(def ^{:stratum 0} test-task
  {:task/id "task-abc"
   :task/title "Implement feature X"
   :task/description "Add the feature"
   :task/acceptance-criteria ["Tests pass" "No lint errors"]
   :task/constraints ["No breaking changes"]})

(defn- ^{:stratum 0} max-fix-iterations-exceeded-pattern
  []
  (re-pattern
   (java.util.regex.Pattern/quote
    (messages/t :controller/max-fix-iterations-exceeded))))

(defn- ^{:stratum 0} release-success
  [data]
  (merge {:success? true} data))

(defn- ^{:stratum 0} release-failure
  [error]
  {:success? false
   :error error})

(defn- ^{:stratum 0} fix-success
  [data]
  (merge {:success? true} data))

(defn- ^{:stratum 0} fix-failure
  [reason]
  {:success? false
   :reason reason})

(defn- ^{:stratum 0} pr-info
  "Factory for the `pr-lifecycle` PR-info map stored on `(:pr @controller)`.
   Defaults exercise the fix-loop's expected shape (id/branch/head-sha);
   pass overrides to vary individual fields per test."
  [& {:as overrides}]
  (merge {:pr/id       123
          :pr/branch   "feat/x"
          :pr/head-sha "abc"}
         overrides))

(defn ^{:stratum 0} make-event-collector
  "Create a minimal event bus that collects published events."
  []
  (let [events (atom [])]
    {:publish! (fn [event] (swap! events conj event) nil)
     :events events}))

(defn ^{:stratum 0} transition-error-data
  "Return anomaly data for an invalid controller status transition."
  [controller target-status]
  (let [result (state/update-status! controller target-status)]
    (when (anomaly/anomaly? result)
      (:anomaly/data result))))

;------------------------------------------------------------------------------ Layer 1

;------------------------------------------------------------------------------ Controller Creation
(deftest ^{:stratum 1} create-controller-initial-state-test
  (testing "Controller initializes with :pending status"
    (let [ctrl (controller/create-controller
                "dag-1" "run-1" "task-1" test-task
                :worktree-path "/tmp/repo")]
      (is (= :pending (:status @ctrl)))
      (is (nil? (:pr @ctrl)))
      (is (= 0 (:fix-iterations @ctrl)))
      (is (= 0 (:ci-retries @ctrl)))
      (is (empty? (:history @ctrl)))
      (is (inst? (:created-at @ctrl)))
      (is (inst? (:updated-at @ctrl))))))

(deftest ^{:stratum 1} create-controller-ids-test
  (testing "Controller stores DAG/run/task IDs"
    (let [ctrl (controller/create-controller
                "dag-1" "run-1" "task-1" test-task
                :worktree-path "/tmp")]
      (is (= "dag-1" (:dag/id @ctrl)))
      (is (= "run-1" (:run/id @ctrl)))
      (is (= "task-1" (:task/id @ctrl)))
      (is (uuid? (:controller/id @ctrl))))))

(deftest ^{:stratum 1} create-controller-stores-task-test
  (testing "Controller stores the task definition"
    (let [ctrl (controller/create-controller
                "dag" "run" "task" test-task
                :worktree-path "/tmp")]
      (is (= test-task (:task @ctrl))))))

(deftest ^{:stratum 1} create-controller-default-config-test
  (testing "Controller uses default configuration values"
    (let [defaults (controller-config/controller-defaults)
          ctrl (controller/create-controller
                "dag" "run" "task" test-task
                :worktree-path "/tmp/repo")]
      (is (= "/tmp/repo" (get-in @ctrl [:config :worktree-path])))
      (is (= (:max-fix-iterations defaults)
             (get-in @ctrl [:config :max-fix-iterations])))
      (is (= (:ci-poll-interval-ms defaults)
             (get-in @ctrl [:config :ci-poll-interval-ms])))
      (is (= (:review-poll-interval-ms defaults)
             (get-in @ctrl [:config :review-poll-interval-ms])))
      (is (= merge/default-merge-policy (get-in @ctrl [:config :merge-policy])))
      (is (= (:auto-resolve-comments defaults)
             (get-in @ctrl [:config :auto-resolve-comments])))
      (is (= (:branch-name-prefix defaults)
             (get-in @ctrl [:config :branch-name-prefix]))))))

(deftest ^{:stratum 1} create-controller-custom-config-test
  (testing "Controller accepts custom configuration"
    (let [custom-policy {:method :rebase :require-ci-green? false}
          ctrl (controller/create-controller
                "dag" "run" "task" test-task
                :worktree-path "/custom/path"
                :max-fix-iterations 10
                :ci-poll-interval-ms 5000
                :review-poll-interval-ms 10000
                :merge-policy custom-policy
                :auto-resolve-comments false)]
      (is (= "/custom/path" (get-in @ctrl [:config :worktree-path])))
      (is (= 10 (get-in @ctrl [:config :max-fix-iterations])))
      (is (= 5000 (get-in @ctrl [:config :ci-poll-interval-ms])))
      (is (= 10000 (get-in @ctrl [:config :review-poll-interval-ms])))
      (is (= custom-policy (get-in @ctrl [:config :merge-policy])))
      (is (false? (get-in @ctrl [:config :auto-resolve-comments])))
      (is (= (:branch-name-prefix (controller-config/controller-defaults))
             (get-in @ctrl [:config :branch-name-prefix]))))))

(deftest ^{:stratum 1} create-controller-nil-options-preserve-defaults-test
  (testing "Nil options do not overwrite configured defaults"
    (let [defaults (controller-config/controller-defaults)
          ctrl (controller/create-controller
                "dag" "run" "task" test-task
                :worktree-path "/tmp/repo"
                :ci-poll-interval-ms nil
                :review-poll-interval-ms nil
                :auto-resolve-comments nil)]
      (is (= (:ci-poll-interval-ms defaults)
             (get-in @ctrl [:config :ci-poll-interval-ms])))
      (is (= (:review-poll-interval-ms defaults)
             (get-in @ctrl [:config :review-poll-interval-ms])))
      (is (= (:auto-resolve-comments defaults)
             (get-in @ctrl [:config :auto-resolve-comments]))))))

(deftest ^{:stratum 1} create-controller-with-dependencies-test
  (testing "Controller stores event-bus, logger, generate-fn"
    (let [bus (make-event-collector)
          gen-fn (fn [& _] nil)
          ctrl (controller/create-controller
                "dag" "run" "task" test-task
                :worktree-path "/tmp"
                :event-bus bus
                :generate-fn gen-fn)]
      (is (= bus (:event-bus @ctrl)))
      (is (= gen-fn (:generate-fn @ctrl))))))

;------------------------------------------------------------------------------ Config Validation
(deftest ^{:stratum 1} create-controller-nil-worktree-path-test
  (testing "Controller accepts nil worktree-path (stored as nil in config)"
    (let [ctrl (controller/create-controller
                "dag" "run" "task" test-task)]
      (is (nil? (get-in @ctrl [:config :worktree-path])))
      (is (= :pending (:status @ctrl))))))

(deftest ^{:stratum 1} create-controller-merge-policy-validation-test
  (testing "Custom merge policy is stored verbatim without defaults merging"
    (let [partial-policy {:method :rebase}
          ctrl (controller/create-controller
                "dag" "run" "task" test-task
                :worktree-path "/tmp"
                :merge-policy partial-policy)]
      (is (= partial-policy (get-in @ctrl [:config :merge-policy])))
      (is (nil? (get-in @ctrl [:config :merge-policy :require-ci-green?]))
          "Partial policy should not be merged with defaults"))))

(deftest ^{:stratum 1} create-controller-zero-max-iterations-test
  (testing "Controller allows zero max-fix-iterations"
    (let [ctrl (controller/create-controller
                "dag" "run" "task" test-task
                :worktree-path "/tmp"
                :max-fix-iterations 0)]
      (is (= 0 (get-in @ctrl [:config :max-fix-iterations]))))))

(deftest ^{:stratum 1} create-controller-config-keys-complete-test
  (testing "Config map contains exactly the expected keys"
    (let [ctrl (controller/create-controller
                "dag" "run" "task" test-task
                :worktree-path "/tmp")]
      (is (= #{:worktree-path :merge-policy :max-fix-iterations
               :ci-poll-interval-ms :review-poll-interval-ms
               :auto-resolve-comments :branch-name-prefix}
             (set (keys (:config @ctrl))))))))

;------------------------------------------------------------------------------ State Machine Transitions via update-status!
(deftest ^{:stratum 1} update-status-returns-new-status-test
  (testing "update-status! returns the new status value"
    (let [ctrl (controller/create-controller
                "dag" "run" "task" test-task
                :worktree-path "/tmp")]
      (is (= :creating-pr (state/update-status! ctrl :creating-pr))))))

(deftest ^{:stratum 1} update-status-updates-timestamp-test
  (testing "update-status! updates the :updated-at timestamp"
    (let [ctrl (controller/create-controller
                "dag" "run" "task" test-task
                :worktree-path "/tmp")]
      ;; Backdate the initial :updated-at so the post-update timestamp is
      ;; unambiguously later, regardless of clock resolution.
      (swap! ctrl assoc :updated-at
             (java.util.Date. (- (System/currentTimeMillis) 1000)))
      (let [before-ts (:updated-at @ctrl)]
        (state/update-status! ctrl :monitoring-ci)
        (let [after-ts (:updated-at @ctrl)]
          (is (not= before-ts after-ts))
          (is (.after ^java.util.Date after-ts ^java.util.Date before-ts)))))))

(deftest ^{:stratum 1} state-machine-full-happy-path-test
  (testing "State transitions through the full happy path: pending -> creating-pr -> monitoring-ci -> monitoring-review -> ready-to-merge -> merging -> merged"
    (let [ctrl (controller/create-controller
                "dag" "run" "task" test-task
                :worktree-path "/tmp")]
      (is (= :pending (:status @ctrl)))

      (state/update-status! ctrl :creating-pr)
      (is (= :creating-pr (:status @ctrl)))

      (state/update-status! ctrl :monitoring-ci)
      (is (= :monitoring-ci (:status @ctrl)))

      (state/update-status! ctrl :monitoring-review)
      (is (= :monitoring-review (:status @ctrl)))

      (state/update-status! ctrl :ready-to-merge)
      (is (= :ready-to-merge (:status @ctrl)))

      ;; The controller uses :merging internally via attempt-merge!
      (state/update-status! ctrl :merged)
      (is (= :merged (:status @ctrl))))))

(deftest ^{:stratum 1} state-machine-ci-failure-fix-loop-test
  (testing "State transitions through CI failure/fix loop: pending -> creating-pr -> monitoring-ci -> fixing -> monitoring-ci -> monitoring-review -> merged"
    (let [ctrl (controller/create-controller
                "dag" "run" "task" test-task
                :worktree-path "/tmp")]
      (is (= :pending (:status @ctrl)))

      (state/update-status! ctrl :creating-pr)
      (is (= :creating-pr (:status @ctrl)))

      (state/update-status! ctrl :monitoring-ci)
      (is (= :monitoring-ci (:status @ctrl)))

      ;; CI failure triggers fix
      (state/update-status! ctrl :fixing)
      (is (= :fixing (:status @ctrl)))

      ;; Fix pushed, back to CI monitoring
      (state/update-status! ctrl :monitoring-ci)
      (is (= :monitoring-ci (:status @ctrl)))

      ;; CI passes, move to review
      (state/update-status! ctrl :monitoring-review)
      (is (= :monitoring-review (:status @ctrl)))

      ;; Review approved, merge
      (state/update-status! ctrl :ready-to-merge)
      (is (= :ready-to-merge (:status @ctrl)))

      (state/update-status! ctrl :merged)
      (is (= :merged (:status @ctrl))))))

(deftest ^{:stratum 1} state-machine-review-changes-requested-loop-test
  (testing "State transitions through review changes requested loop"
    (let [ctrl (controller/create-controller
                "dag" "run" "task" test-task
                :worktree-path "/tmp")]
      (state/update-status! ctrl :creating-pr)
      (state/update-status! ctrl :monitoring-ci)
      (state/update-status! ctrl :monitoring-review)

      ;; Reviewer requests changes -> fix loop
      (state/update-status! ctrl :fixing)
      (is (= :fixing (:status @ctrl)))

      ;; Fix pushed, re-run CI
      (state/update-status! ctrl :monitoring-ci)
      (is (= :monitoring-ci (:status @ctrl)))

      ;; CI passes, back to review
      (state/update-status! ctrl :monitoring-review)
      (is (= :monitoring-review (:status @ctrl)))

      ;; Approved this time
      (state/update-status! ctrl :ready-to-merge)
      (state/update-status! ctrl :merged)
      (is (= :merged (:status @ctrl))))))

(deftest ^{:stratum 1} state-machine-failure-terminal-test
  (testing ":failed is a terminal state - controller records failure"
    (let [ctrl (controller/create-controller
                "dag" "run" "task" test-task
                :worktree-path "/tmp")]
      (state/update-status! ctrl :monitoring-ci)
      (state/update-status! ctrl :failed)
      (is (= :failed (:status @ctrl))))))

;------------------------------------------------------------------------------ Invalid / Unexpected State Transitions
(deftest ^{:stratum 1} invalid-status-value-rejected-test
  (testing "Controller rejects unknown statuses and preserves the current state"
    (let [ctrl (controller/create-controller
                "dag" "run" "task" test-task
                :worktree-path "/tmp")
          error-data (transition-error-data ctrl :bogus-status)]
      (is (= :invalid-target-status (:error error-data)))
      (is (= :pending (:status @ctrl))))))

(deftest ^{:stratum 1} backward-transition-rejected-test
  (testing "Controller rejects backward transitions that are outside the FSM"
    (let [ctrl (controller/create-controller
                "dag" "run" "task" test-task
                :worktree-path "/tmp")
          _ (state/update-status! ctrl :monitoring-ci)
          error-data (transition-error-data ctrl :pending)]
      (is (= :invalid-transition (:error error-data)))
      (is (= :monitoring-ci (:status @ctrl)))
      (is (= #{:monitoring-ci :monitoring-review :fixing :failed}
             (:valid-targets error-data))))))

(deftest ^{:stratum 1} transition-from-terminal-state-rejected-test
  (testing "Transitioning away from :merged is rejected"
    (let [ctrl (controller/create-controller
                "dag" "run" "task" test-task
                :worktree-path "/tmp")]
      (state/update-status! ctrl :creating-pr)
      (state/update-status! ctrl :monitoring-ci)
      (state/update-status! ctrl :monitoring-review)
      (state/update-status! ctrl :ready-to-merge)
      (state/update-status! ctrl :merged)
      (let [error-data (transition-error-data ctrl :monitoring-ci)]
        (is (= :terminal-state (:error error-data)))
        (is (= :merged (:status @ctrl)))))))

(deftest ^{:stratum 1} transition-from-failed-state-rejected-test
  (testing "Transitioning away from :failed is rejected"
    (let [ctrl (controller/create-controller
                "dag" "run" "task" test-task
                :worktree-path "/tmp")]
      (state/update-status! ctrl :failed)
      (let [error-data (transition-error-data ctrl :creating-pr)]
        (is (= :terminal-state (:error error-data)))
        (is (= :failed (:status @ctrl)))))))

(deftest ^{:stratum 1} idempotent-transition-remains-valid-test
  (testing "Controller allows same-state transitions for idempotent status updates"
    (let [ctrl (controller/create-controller
                "dag" "run" "task" test-task
                :worktree-path "/tmp")]
      (state/update-status! ctrl :monitoring-ci)
      (is (= :monitoring-ci (state/update-status! ctrl :monitoring-ci)))
      (is (= :monitoring-ci (:status @ctrl))))))

;------------------------------------------------------------------------------ add-history! Function
(deftest ^{:stratum 1} add-history-appends-event-test
  (testing "add-history! appends an event with type, data, and timestamp"
    (let [ctrl (controller/create-controller
                "dag" "run" "task" test-task
                :worktree-path "/tmp")]
      (state/add-history! ctrl :pr-created {:pr-id 42})
      (is (= 1 (count (:history @ctrl))))
      (let [event (first (:history @ctrl))]
        (is (= :pr-created (:type event)))
        (is (= {:pr-id 42} (:data event)))
        (is (inst? (:timestamp event)))))))

(deftest ^{:stratum 1} add-history-returns-nil-test
  (testing "add-history! returns nil"
    (let [ctrl (controller/create-controller
                "dag" "run" "task" test-task
                :worktree-path "/tmp")]
      (is (nil? (state/add-history! ctrl :test-event {}))))))

(deftest ^{:stratum 1} add-history-preserves-order-test
  (testing "add-history! preserves chronological order"
    (let [ctrl (controller/create-controller
                "dag" "run" "task" test-task
                :worktree-path "/tmp")]
      (state/add-history! ctrl :first {:n 1})
      (state/add-history! ctrl :second {:n 2})
      (state/add-history! ctrl :third {:n 3})
      (is (= [:first :second :third]
             (mapv :type (:history @ctrl)))))))

;------------------------------------------------------------------------------ Fix Iteration Enforcement
(deftest ^{:stratum 1} handle-ci-failure-max-iterations-test
  (testing "handle-ci-failure! returns anomaly when max iterations exceeded"
    (let [ctrl (controller/create-controller
                "dag" "run" "task" test-task
                :worktree-path "/tmp"
                :max-fix-iterations 3)]
      ;; Simulate having already used all iterations
      (swap! ctrl assoc :fix-iterations 3)
      (let [result (controller/handle-ci-failure! ctrl "some ci logs")]
        (is (anomaly/anomaly? result))
        (is (= :conflict (:anomaly/type result)))
        (is (re-find (max-fix-iterations-exceeded-pattern)
                     (:anomaly/message result)))))))

(deftest ^{:stratum 1} handle-review-feedback-max-iterations-test
  (testing "handle-review-feedback! returns anomaly when max iterations exceeded"
    (let [ctrl (controller/create-controller
                "dag" "run" "task" test-task
                :worktree-path "/tmp"
                :max-fix-iterations 2)]
      (swap! ctrl assoc :fix-iterations 2)
      (let [result (controller/handle-review-feedback! ctrl [{:body "Fix"}])]
        (is (anomaly/anomaly? result))
        (is (= :conflict (:anomaly/type result)))
        (is (re-find (max-fix-iterations-exceeded-pattern)
                     (:anomaly/message result)))))))

(deftest ^{:stratum 1} handle-ci-failure-increments-iteration-before-max-test
  (testing "handle-ci-failure! transitions to :fixing and increments counter"
    (let [ctrl (controller/create-controller
                "dag" "run" "task" test-task
                :worktree-path "/tmp"
                :max-fix-iterations 5
                :generate-fn (fn [& _] nil))]
      ;; We need to set up PR info for the fix loop
      (swap! ctrl assoc
             :status :monitoring-ci
             :pr (pr-info)
             :fix-iterations 0)
      ;; The actual fix-ci-failure call will fail because generate-fn
      ;; returns nil, but we can verify the state transitions happened
      (try
        (controller/handle-ci-failure! ctrl "CI logs here")
        (catch Exception _e
          ;; Expected - fix generation will fail
          nil))
      ;; Verify state was updated before the fix attempt
      (is (= :fixing (:status @ctrl)))
      (is (= 1 (:fix-iterations @ctrl))))))

(deftest ^{:stratum 1} handle-ci-failure-sets-failed-on-max-test
  (testing "handle-ci-failure! sets :failed status when at max"
    (let [ctrl (controller/create-controller
                "dag" "run" "task" test-task
                :worktree-path "/tmp"
                :max-fix-iterations 3)]
      (swap! ctrl assoc :fix-iterations 3)
      (controller/handle-ci-failure! ctrl "logs")
      (is (= :failed (:status @ctrl))))))

(deftest ^{:stratum 1} handle-ci-failure-records-history-on-max-exceeded-test
  (testing "handle-ci-failure! records :max-fix-iterations-exceeded in history"
    (let [ctrl (controller/create-controller
                "dag" "run" "task" test-task
                :worktree-path "/tmp"
                :max-fix-iterations 2)]
      (swap! ctrl assoc :fix-iterations 2)
      (controller/handle-ci-failure! ctrl "logs")
      (is (some #(= :max-fix-iterations-exceeded (:type %)) (:history @ctrl))))))

(deftest ^{:stratum 1} handle-ci-failure-zero-max-iterations-test
  (testing "handle-ci-failure! immediately returns anomaly when max-fix-iterations is 0"
    (let [ctrl (controller/create-controller
                "dag" "run" "task" test-task
                :worktree-path "/tmp"
                :max-fix-iterations 0)
          result (controller/handle-ci-failure! ctrl "logs")]
      (is (anomaly/anomaly? result))
      (is (= :conflict (:anomaly/type result)))
      (is (re-find (max-fix-iterations-exceeded-pattern)
                   (:anomaly/message result))))))

(deftest ^{:stratum 1} handle-ci-failure-records-normalized-result-status-test
  (testing "handle-ci-failure! records normalized result status in history"
    (let [ctrl (controller/create-controller
                "dag" "run" "task" test-task
                :worktree-path "/tmp"
                :generate-fn (fn [& _] nil))]
      (swap! ctrl assoc
             :status :monitoring-ci
             :pr (pr-info)
             :fix-iterations 0)
      (with-redefs [fix/fix-ci-failure (fn [& _]
                                         (fix-success {:commit-sha "abc123"}))]
        (controller/handle-ci-failure! ctrl "logs")
        (is (= {:result-status :succeeded}
               (:data (last (:history @ctrl)))))))))

(deftest ^{:stratum 1} handle-review-feedback-records-normalized-result-status-test
  (testing "handle-review-feedback! records normalized result status in history"
    (let [ctrl (controller/create-controller
                "dag" "run" "task" test-task
                :worktree-path "/tmp"
                :generate-fn (fn [& _] nil))]
      (swap! ctrl assoc
             :status :monitoring-review
             :pr (pr-info)
             :fix-iterations 0)
      (with-redefs [fix/fix-review-feedback (fn [& _]
                                              (fix-failure :fix-failed))]
        (controller/handle-review-feedback! ctrl [{:body "Fix"}])
        (is (= {:result-status :failed}
               (:data (last (:history @ctrl)))))))))

;------------------------------------------------------------------------------ State Manipulation (via atom)
(deftest ^{:stratum 1} controller-status-transitions-test
  (testing "Status can be manually transitioned for testing"
    (let [ctrl (controller/create-controller
                "dag" "run" "task" test-task
                :worktree-path "/tmp")]
      (is (= :pending (:status @ctrl)))

      (swap! ctrl assoc :status :creating-pr)
      (is (= :creating-pr (:status @ctrl)))

      (swap! ctrl assoc :status :monitoring-ci)
      (is (= :monitoring-ci (:status @ctrl)))

      (swap! ctrl assoc :status :monitoring-review)
      (is (= :monitoring-review (:status @ctrl)))

      (swap! ctrl assoc :status :ready-to-merge)
      (is (= :ready-to-merge (:status @ctrl)))

      (swap! ctrl assoc :status :merged)
      (is (= :merged (:status @ctrl))))))

(deftest ^{:stratum 1} controller-pr-info-storage-test
  (testing "PR info can be stored and retrieved"
    (let [ctrl (controller/create-controller
                "dag" "run" "task" test-task
                :worktree-path "/tmp")
          pr      (pr-info :pr/id 42
                           :pr/url "https://github.com/org/repo/pull/42"
                           :pr/branch "feat/bar"
                           :pr/head-sha "def456")]
      (swap! ctrl assoc :pr pr)
      (is (= 42 (get-in @ctrl [:pr :pr/id])))
      (is (= "feat/bar" (get-in @ctrl [:pr :pr/branch]))))))

(deftest ^{:stratum 1} controller-history-accumulation-test
  (testing "History events accumulate correctly"
    (let [ctrl (controller/create-controller
                "dag" "run" "task" test-task
                :worktree-path "/tmp")]
      (swap! ctrl update :history conj
             {:type :pr-created :data {:pr-id 1} :timestamp (java.util.Date.)})
      (swap! ctrl update :history conj
             {:type :ci-passed :data {} :timestamp (java.util.Date.)})
      (swap! ctrl update :history conj
             {:type :merged :data {:sha "abc"} :timestamp (java.util.Date.)})
      (is (= 3 (count (:history @ctrl))))
      (is (= [:pr-created :ci-passed :merged]
             (mapv :type (:history @ctrl)))))))

(deftest ^{:stratum 1} controller-fix-iteration-counter-test
  (testing "Fix iteration counter increments correctly"
    (let [ctrl (controller/create-controller
                "dag" "run" "task" test-task
                :worktree-path "/tmp")]
      (is (= 0 (:fix-iterations @ctrl)))
      (swap! ctrl update :fix-iterations inc)
      (is (= 1 (:fix-iterations @ctrl)))
      (swap! ctrl update :fix-iterations inc)
      (swap! ctrl update :fix-iterations inc)
      (is (= 3 (:fix-iterations @ctrl))))))

(deftest ^{:stratum 1} controller-monitors-nil-initially-test
  (testing "CI and review monitors are nil initially"
    (let [ctrl (controller/create-controller
                "dag" "run" "task" test-task
                :worktree-path "/tmp")]
      (is (nil? (:ci-monitor @ctrl)))
      (is (nil? (:review-monitor @ctrl))))))

;------------------------------------------------------------------------------ Extracted PR creation steps
(defn ^{:stratum 1} make-controller
  "Create a test controller with minimal config."
  ([] (make-controller {}))
  ([overrides]
   (let [ctrl (controller/create-controller
               "dag-1" "run-1" "task-00000001" test-task
               :worktree-path "/tmp/repo")]
     (when (seq overrides)
       (swap! ctrl merge overrides))
     ctrl)))

(deftest ^{:stratum 1} test-the-controller-keeps-the-head-it-pushed-on-record
  (doseq [[given step merged expected]
          [["a CI fix that pushed c1" #(controller/handle-ci-failure! % "logs") nil "c1"]
           ["a review fix that pushed c1" #(controller/handle-review-feedback! % [{:body "Fix"}]) nil "c1"]
           ["a rebase that pushed r1" controller/attempt-merge! (dag/ok {:merged? false :rebased? true :new-sha "r1"}) "r1"]
           ["a conflict resolution that pushed p1" controller/attempt-merge!
            (dag/ok {:pushed? true :pushed-sha "p1" :resolved? true :iterations 1}) "p1"]
           ["a rebase that pushed w1 and left the worktree behind" controller/attempt-merge!
            (dag/err :worktree-behind "behind" {:new-sha "w1"}) "w1"]
           ["a CI fix that failed" #(controller/handle-ci-failure! % "logs") nil "abc"]
           ["a rebase that failed" controller/attempt-merge! (dag/err :rebase-failed "no") "abc"]
           ["a resolution with no pushed commit" controller/attempt-merge! (dag/ok {:resolved? true}) "abc"]
           ["a push whose outcome is unknown" controller/attempt-merge!
            (dag/err :push-failed "timed out" {:new-sha "u1" :outcome-unknown? true}) "abc"]]]
    (testing (str "given " given " → the next fix is given a record with " expected " as its head")
      (let [heads   (atom [])
            results (atom (if (re-find #"failed" given) [(fix-failure :fix-gates-failed)] []))
            fixed   (fn [_task pr & _]
                      (swap! heads conj (:pr/head-sha pr))
                      (let [[r] @results] (swap! results (comp vec rest)) (or r (fix-success {:commit-sha "c1"}))))
            ctrl    (controller/create-controller "dag" "run" "task" test-task
                                                  :worktree-path "/tmp" :max-fix-iterations 5)]
        (swap! ctrl assoc :status :monitoring-review :pr (pr-info))
        (with-redefs [fix/fix-ci-failure fixed
                      fix/fix-review-feedback fixed
                      merge/attempt-merge (constantly merged)]
          (step ctrl)
          (is (= expected (get-in @ctrl [:pr :pr/head-sha])) "the record after the first step")
          (controller/handle-ci-failure! ctrl "logs"))
        (is (= expected (peek @heads)) "the record the next fix is given")))))

;------------------------------------------------------------------------------ Layer 2

;; fail-controller!
(deftest ^{:stratum 2} fail-controller-sets-status-and-returns-err
  (testing "fail-controller! sets :failed status and returns a DAG error"
    (let [ctrl (make-controller)]
      (is (= :pending (:status @ctrl)))
      (let [result (state/fail-controller! ctrl :some-error "boom")]
        (is (= :failed (:status @ctrl)))
        (is (dag/err? result))
        (is (= :some-error (get-in result [:error :code])))))))

;; create-and-checkout-branch!
(deftest ^{:stratum 2} create-and-checkout-branch-success
  (testing "Returns branch result on success"
    (let [ctrl (make-controller)]
      (with-redefs [release/create-branch! (fn [_path _name]
                                             (release-success {:base-branch "main"}))]
        (let [result (controller/create-and-checkout-branch! ctrl "/tmp" "feat/x")]
          (is (schema/succeeded? result))
          (is (= "main" (:base-branch result))))))))

(deftest ^{:stratum 2} create-and-checkout-branch-failure
  (testing "Returns DAG error on failure and adds history"
    (let [ctrl (make-controller)]
      (with-redefs [release/create-branch! (fn [_path _name]
                                             (release-failure "git error"))]
        (let [result (controller/create-and-checkout-branch! ctrl "/tmp" "feat/x")]
          (is (dag/err? result))
          (is (= :failed (:status @ctrl)))
          (is (some #(= :pr-creation-failed (:type %)) (:history @ctrl))))))))

(deftest ^{:stratum 2} run-lifecycle-pr-creation-failure-reports-current-status
  (testing "PR creation anomaly result reports the controller's actual status"
    (let [ctrl (make-controller)]
      (with-redefs [release/create-branch! (fn [_path _name]
                                             (release-failure "git error"))]
        (let [result (controller/run-lifecycle! ctrl {:code/files []})]
          (is (= (:status @ctrl) (:status result)))
          (is (= :failed (:status result)))
          (is (= "PR creation failed" (:error result))))))))

;; apply-code-to-files!
(deftest ^{:stratum 2} apply-code-to-files-success
  (testing "Returns apply result on success"
    (let [ctrl (make-controller)]
      (with-redefs [fix/apply-fix-to-worktree (fn [_path _artifact _logger]
                                                {:applied true})]
        (let [result (controller/apply-code-to-files! ctrl "/tmp" {:code/files []} nil)]
          (is (= {:applied true} result)))))))

(deftest ^{:stratum 2} apply-code-to-files-failure
  (testing "Returns DAG error when fix/apply returns error"
    (let [ctrl (make-controller)]
      (with-redefs [fix/apply-fix-to-worktree (fn [_path _artifact _logger]
                                                (dag/err :apply-failed "bad artifact"))]
        (let [result (controller/apply-code-to-files! ctrl "/tmp" {:code/files []} nil)]
          (is (dag/err? result))
          (is (= :failed (:status @ctrl))))))))

;; commit-changes!
(deftest ^{:stratum 2} commit-changes-success
  (testing "Returns commit result on success"
    (let [ctrl (make-controller)
          task-id "task-00000001"]
      (with-redefs [release/commit-changes! (fn [_path _msg]
                                              (release-success {:commit-sha "abc123"}))]
        (let [result (controller/commit-changes! ctrl "/tmp" test-task task-id)]
          (is (schema/succeeded? result))
          (is (= "abc123" (:commit-sha result))))))))

(deftest ^{:stratum 2} commit-changes-failure
  (testing "Returns DAG error on commit failure"
    (let [ctrl (make-controller)]
      (with-redefs [release/commit-changes! (fn [_path _msg]
                                              (release-failure "nothing to commit"))]
        (let [result (controller/commit-changes! ctrl "/tmp" test-task "t-1")]
          (is (dag/err? result))
          (is (= :failed (:status @ctrl))))))))

(deftest ^{:stratum 2} commit-changes-uses-task-title-in-message
  (testing "Commit message includes task title"
    (let [ctrl (make-controller)
          captured-msg (atom nil)]
      (with-redefs [release/commit-changes! (fn [_path msg]
                                              (reset! captured-msg msg)
                                              (release-success {:commit-sha "x"}))]
        (controller/commit-changes! ctrl "/tmp" test-task "t-1")
        (is (.contains @captured-msg "Implement feature X"))))))

;; push-and-create-pr!
(deftest ^{:stratum 2} push-and-create-pr-success
  (testing "Returns PR info map on success"
    (let [ctrl (make-controller)]
      (with-redefs [release/push-branch! (fn [_path _branch]
                                           (release-success {}))
                    release/create-pr! (fn [_path _opts]
                                         (release-success
                                          {:pr-number 42
                                           :pr-url "https://github.com/org/repo/pull/42"}))]
        (let [commit {:commit-sha "abc123"}
              result (controller/push-and-create-pr! ctrl "/tmp" "feat/x" "main"
                                                     test-task "t-1" commit)]
          (is (map? result))
          (is (not (dag/err? result)))
          (is (= 42 (:pr/id result)))
          (is (= "feat/x" (:pr/branch result)))
          (is (= "abc123" (:pr/head-sha result))))))))

(deftest ^{:stratum 2} push-and-create-pr-push-failure
  (testing "Returns DAG error when push fails"
    (let [ctrl (make-controller)]
      (with-redefs [release/push-branch! (fn [_path _branch]
                                           (release-failure "remote rejected"))]
        (let [result (controller/push-and-create-pr! ctrl "/tmp" "feat/x" "main"
                                                     test-task "t-1" {:commit-sha "x"})]
          (is (dag/err? result))
          (is (= :failed (:status @ctrl))))))))

(deftest ^{:stratum 2} push-and-create-pr-pr-creation-failure
  (testing "Returns DAG error when PR creation fails"
    (let [ctrl (make-controller)]
      (with-redefs [release/push-branch! (fn [_path _branch]
                                           (release-success {}))
                    release/create-pr! (fn [_path _opts]
                                         (release-failure "repo not found"))]
        (let [result (controller/push-and-create-pr! ctrl "/tmp" "feat/x" "main"
                                                     test-task "t-1" {:commit-sha "x"})]
          (is (dag/err? result)))))))

(deftest ^{:stratum 2} push-and-create-pr-includes-acceptance-criteria
  (testing "PR body includes acceptance criteria from task"
    (let [ctrl (make-controller)
          captured-opts (atom nil)]
      (with-redefs [release/push-branch! (fn [_path _branch] (release-success {}))
                    release/create-pr! (fn [_path opts]
                                         (reset! captured-opts opts)
                                         (release-success {:pr-number 1 :pr-url "url"}))]
        (controller/push-and-create-pr! ctrl "/tmp" "feat/x" "main"
                                        test-task "t-1" {:commit-sha "x"})
        (is (.contains (:body @captured-opts) "Tests pass"))
        (is (.contains (:body @captured-opts) "No lint errors"))))))

;; finalize-pr-creation!
(deftest ^{:stratum 2} finalize-pr-creation-records-pr-and-returns-ok
  (testing "Stores PR on controller, adds history, returns dag/ok"
    (let [ctrl (make-controller)
          pr     (pr-info :pr/id 42 :pr/url "url")
          result (controller/finalize-pr-creation! ctrl pr "dag" "run" "task" nil nil)]
      (is (dag/ok? result))
      (is (= 42 (get-in @ctrl [:pr :pr/id])))
      (is (some #(= :pr-created (:type %)) (:history @ctrl))))))

(deftest ^{:stratum 2} finalize-pr-creation-publishes-event
  (testing "Publishes pr-opened event when event-bus is present"
    (let [ctrl (make-controller)
          published (atom [])
          mock-bus (reify Object)
          pr     (pr-info :pr/id 42 :pr/url "url")]
      (with-redefs [events/publish! (fn [_bus event _logger]
                                      (swap! published conj event))]
        (controller/finalize-pr-creation! ctrl pr "dag" "run" "task" mock-bus nil)
        (is (= 1 (count @published)))))))
