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
(ns ai.miniforge.tui-views.events-test
  "Tests for TUI event handlers in update/events namespace.
   Covers workflow, agent, PR, train, chat, and batch action handlers."
  (:require
   [clojure.string :as str]
   [clojure.test :refer [deftest testing is]]
   [ai.miniforge.tui-views.model :as model]
   [ai.miniforge.tui-views.update.events :as events]))

;------------------------------------------------------------------------------ Layer 0

;; ---------------------------------------------------------------------------- Helpers
(defn ^{:stratum 0} fresh [] (model/init-model))

(defn ^{:stratum 0} with-workflow
  "Add a single workflow to the model."
  [model wf-id & {:keys [name] :or {name "test"}}]
  (events/handle-workflow-added model {:workflow-id wf-id :name name :spec nil}))

;; ---------------------------------------------------------------------------- Extracted helper functions
(deftest ^{:stratum 0} update-phase-status-test
  (testing "updates matching phase status and duration"
    (let [phases [{:phase :plan :status :running}
                  {:phase :implement :status :running}]
          result (events/update-phase-status phases :plan :success 1200)]
      (is (= :success (:status (first result))))
      (is (= 1200 (:duration-ms (first result))))
      (is (= :running (:status (second result))))))

  (testing "leaves phases unchanged when no match"
    (let [phases [{:phase :plan :status :running}]
          result (events/update-phase-status phases :review :success 500)]
      (is (= :running (:status (first result))))
      (is (nil? (:duration-ms (first result)))))))

(deftest ^{:stratum 0} normalize-artifact-test
  (testing "map artifact gets phase key added"
    (let [a (events/normalize-artifact {:id "a1" :type :file :name "foo.clj"} :implement)]
      (is (= :implement (:phase a)))
      (is (= "a1" (:id a)))))

  (testing "non-map artifact gets wrapped with defaults"
    (let [a (events/normalize-artifact "some-id" :plan)]
      (is (= "some-id" (:id a)))
      (is (= :plan (:phase a)))
      (is (= :unknown (:type a)))
      (is (= "some-id" (:name a))))))

(deftest ^{:stratum 0} apply-phase-completion-test
  (testing "updates phase status and appends artifacts"
    (let [model {:detail {:phases [{:phase :plan :status :running}]
                          :artifacts []}}
          result (events/apply-phase-completion model :plan :success 800
                                                [{:id "a1" :type :file :name "f.clj"}])]
      (is (= :success (get-in result [:detail :phases 0 :status])))
      (is (= 800 (get-in result [:detail :phases 0 :duration-ms])))
      (is (= 1 (count (get-in result [:detail :artifacts]))))))

  (testing "no artifacts leaves artifacts unchanged"
    (let [model {:detail {:phases [{:phase :plan :status :running}]
                          :artifacts [{:id "existing"}]}}
          result (events/apply-phase-completion model :plan :success 500 nil)]
      (is (= 1 (count (get-in result [:detail :artifacts])))))))

(deftest ^{:stratum 0} apply-workflow-completion-test
  (testing "sets evidence bundle-id and duration"
    (let [result (events/apply-workflow-completion {} "bundle-123" 5000)]
      (is (= "bundle-123" (get-in result [:detail :evidence :bundle-id])))
      (is (= 5000 (get-in result [:detail :duration-ms])))))

  (testing "nil values are not assoc'd"
    (let [result (events/apply-workflow-completion {} nil nil)]
      (is (nil? (get-in result [:detail :evidence :bundle-id])))
      (is (nil? (get-in result [:detail :duration-ms]))))))

(deftest ^{:stratum 0} apply-evidence-intent-test
  (testing "sets evidence intent from spec"
    (let [result (events/apply-evidence-intent {} {:name "My Spec"} "fallback")]
      (is (= "My Spec" (get-in result [:detail :evidence :intent :description])))))

  (testing "uses name fallback when spec has no :name"
    (let [result (events/apply-evidence-intent {} {:tasks []} "fallback")]
      (is (= "fallback" (get-in result [:detail :evidence :intent :description])))))

  (testing "nil spec is a no-op"
    (let [result (events/apply-evidence-intent {:existing :data} nil "name")]
      (is (= {:existing :data} result)))))

;------------------------------------------------------------------------------ Layer 1

;; ---------------------------------------------------------------------------- Workflow events
(deftest ^{:stratum 1} handle-workflow-added-test
  (testing "adds workflow to list"
    (let [wf-id (random-uuid)
          m (with-workflow (fresh) wf-id :name "my-wf")]
      (is (= 1 (count (:workflows m))))
      (is (= "my-wf" (:name (first (:workflows m)))))
      (is (= :running (:status (first (:workflows m)))))
      (is (some? (:last-updated m))))))

(deftest ^{:stratum 1} handle-workflow-added-upserts-existing-row-test
  (testing "workflow-added updates an existing row instead of duplicating it"
    (let [wf-id (random-uuid)
          m (-> (fresh)
                (with-workflow wf-id :name "old-name")
                (events/handle-workflow-added {:workflow-id wf-id :name "new-name" :spec nil}))]
      (is (= 1 (count (:workflows m))))
      (is (= "new-name" (get-in m [:workflows 0 :name]))))))

(deftest ^{:stratum 1} handle-workflow-added-uses-spec-name-test
  (testing "uses spec name when name is nil"
    (let [m (events/handle-workflow-added (fresh)
                                          {:workflow-id (random-uuid) :name nil :spec {:name "Spec Name"}})]
      (is (= "Spec Name" (:name (first (:workflows m))))))))

(deftest ^{:stratum 1} handle-phase-changed-test
  (testing "updates workflow phase"
    (let [wf-id (random-uuid)
          m (-> (fresh)
                (with-workflow wf-id)
                (events/handle-phase-changed {:workflow-id wf-id :phase :implement}))]
      (is (= :implement (get-in m [:workflows 0 :phase])))))

  (testing "ignores phase event for unknown workflow (DAG child)"
    (let [wf-id (random-uuid)
          m (events/handle-phase-changed (fresh) {:workflow-id wf-id :phase :plan})]
      (is (= 0 (count (:workflows m)))))))

(deftest ^{:stratum 1} handle-phase-changed-updates-detail-test
  (testing "updates detail phases when workflow is active in detail"
    (let [wf-id (random-uuid)
          m (-> (fresh)
                (with-workflow wf-id)
                (assoc-in [:detail :workflow-id] wf-id)
                (events/handle-phase-changed {:workflow-id wf-id :phase :plan}))]
      (is (some #(= :plan (:phase %)) (get-in m [:detail :phases]))))))

(deftest ^{:stratum 1} handle-phase-done-test
  (testing "increments workflow progress"
    (let [wf-id (random-uuid)
          m (-> (fresh)
                (with-workflow wf-id)
                (events/handle-phase-done {:workflow-id wf-id}))]
      (is (pos? (get-in m [:workflows 0 :progress]))))))

(deftest ^{:stratum 1} handle-phase-done-caps-at-100-test
  (testing "progress caps at 100"
    (let [wf-id (random-uuid)
          m (-> (fresh)
                (with-workflow wf-id)
                (assoc-in [:workflows 0 :progress] 95)
                (events/handle-phase-done {:workflow-id wf-id}))]
      (is (<= (get-in m [:workflows 0 :progress]) 100)))))

(deftest ^{:stratum 1} handle-workflow-done-test
  (testing "sets status and progress to 100"
    (let [wf-id (random-uuid)
          m (-> (fresh)
                (with-workflow wf-id)
                (events/handle-workflow-done {:workflow-id wf-id :status :success}))]
      (is (= :success (get-in m [:workflows 0 :status])))
      (is (= 100 (get-in m [:workflows 0 :progress]))))))

(deftest ^{:stratum 1} handle-workflow-failed-test
  (testing "sets status to failed and records error"
    (let [wf-id (random-uuid)
          m (-> (fresh)
                (with-workflow wf-id)
                (events/handle-workflow-failed {:workflow-id wf-id :error "LLM timeout"}))]
      (is (= :failed (get-in m [:workflows 0 :status])))
      (is (= "LLM timeout" (get-in m [:workflows 0 :error]))))))

;; ---------------------------------------------------------------------------- Agent events
(deftest ^{:stratum 1} handle-agent-status-test
  (testing "updates agent status on workflow"
    (let [wf-id (random-uuid)
          m (-> (fresh)
                (with-workflow wf-id)
                (events/handle-agent-status {:workflow-id wf-id
                                             :agent :planner
                                             :status :thinking
                                             :message "Analyzing"}))
          agent-entry (get-in m [:workflows 0 :agents :planner])]
      (is (= :thinking (:status agent-entry)))
      (is (= "Analyzing" (:message agent-entry))))))

(deftest ^{:stratum 1} handle-agent-output-test
  (testing "appends delta to detail agent output"
    (let [wf-id (random-uuid)
          m (-> (fresh)
                (with-workflow wf-id)
                (assoc-in [:detail :workflow-id] wf-id)
                (events/handle-agent-output {:workflow-id wf-id :delta "Hello "})
                (events/handle-agent-output {:workflow-id wf-id :delta "World"}))]
      (is (= "Hello World" (get-in m [:detail :agent-output]))))))

(deftest ^{:stratum 1} handle-agent-output-ignores-non-active-detail-test
  (testing "does not modify detail if workflow-id doesn't match"
    (let [wf-id (random-uuid)
          other-id (random-uuid)
          m (-> (fresh)
                (with-workflow wf-id)
                (assoc-in [:detail :workflow-id] other-id)
                (events/handle-agent-output {:workflow-id wf-id :delta "text"}))]
      (is (= "" (get-in m [:detail :agent-output]))))))

(deftest ^{:stratum 1} handle-agent-started-test
  (testing "sets agent status to started"
    (let [wf-id (random-uuid)
          m (-> (fresh)
                (with-workflow wf-id)
                (events/handle-agent-started {:workflow-id wf-id :agent :planner}))]
      (is (= :started (get-in m [:workflows 0 :agents :planner :status]))))))

(deftest ^{:stratum 1} handle-agent-completed-test
  (testing "sets agent status to completed"
    (let [wf-id (random-uuid)
          m (-> (fresh)
                (with-workflow wf-id)
                (events/handle-agent-completed {:workflow-id wf-id :agent :implementer}))]
      (is (= :completed (get-in m [:workflows 0 :agents :implementer :status]))))))

(deftest ^{:stratum 1} handle-agent-failed-test
  (testing "sets agent status to failed and flashes"
    (let [wf-id (random-uuid)
          m (-> (fresh)
                (with-workflow wf-id)
                (events/handle-agent-failed {:workflow-id wf-id :agent :reviewer}))]
      (is (= :failed (get-in m [:workflows 0 :agents :reviewer :status])))
      (is (str/includes? (:flash-message m) "reviewer")))))

;; ---------------------------------------------------------------------------- Gate events
(deftest ^{:stratum 1} handle-gate-result-passing-test
  (testing "passing gate records result"
    (let [wf-id (random-uuid)
          m (-> (fresh)
                (with-workflow wf-id)
                (events/handle-gate-result {:workflow-id wf-id :gate :lint :passed? true}))]
      (is (= 1 (count (get-in m [:workflows 0 :gate-results]))))
      ;; No flash for passing gate
      (is (nil? (:flash-message m))))))

(deftest ^{:stratum 1} handle-gate-result-failing-test
  (testing "failing gate sets flash message"
    (let [wf-id (random-uuid)
          m (-> (fresh)
                (with-workflow wf-id)
                (events/handle-gate-result {:workflow-id wf-id :gate :security :passed? false}))]
      (is (str/includes? (:flash-message m) "FAILED"))
      (is (str/includes? (:flash-message m) "security")))))

(deftest ^{:stratum 1} handle-gate-started-test
  (testing "sets flash message for gate running"
    (let [wf-id (random-uuid)
          m (-> (fresh)
                (with-workflow wf-id)
                (events/handle-gate-started {:workflow-id wf-id :gate :lint}))]
      (is (str/includes? (:flash-message m) "Gate running")))))

(deftest ^{:stratum 1} handle-gate-started-nil-gate-test
  (testing "handles nil gate gracefully"
    (let [wf-id (random-uuid)
          m (-> (fresh)
                (with-workflow wf-id)
                (events/handle-gate-started {:workflow-id wf-id :gate nil}))]
      (is (str/includes? (:flash-message m) "unknown")))))

;; ---------------------------------------------------------------------------- Tool events
(deftest ^{:stratum 1} handle-tool-invoked-test
  (testing "tool invoked updates agent status"
    (let [wf-id (random-uuid)
          m (-> (fresh)
                (with-workflow wf-id)
                (events/handle-tool-invoked {:workflow-id wf-id :agent :planner :tool :tools/read-file}))]
      (is (= :tool-running (get-in m [:workflows 0 :agents :planner :status]))))))

(deftest ^{:stratum 1} handle-tool-completed-test
  (testing "tool completed updates agent status"
    (let [wf-id (random-uuid)
          m (-> (fresh)
                (with-workflow wf-id)
                (events/handle-tool-completed {:workflow-id wf-id :agent :planner :tool :tools/read-file}))]
      (is (= :tool-completed (get-in m [:workflows 0 :agents :planner :status]))))))

(deftest ^{:stratum 1} handle-tool-nil-agent-test
  (testing "nil agent defaults to :agent"
    (let [wf-id (random-uuid)
          m (-> (fresh)
                (with-workflow wf-id)
                (events/handle-tool-invoked {:workflow-id wf-id :agent nil :tool :tools/read}))]
      (is (some? (get-in m [:workflows 0 :agents :agent]))))))

;; ---------------------------------------------------------------------------- PR events
(deftest ^{:stratum 1} handle-prs-synced-test
  (testing "replaces pr-items and shows count"
    (let [prs [{:pr/repo "r1" :pr/number 1} {:pr/repo "r2" :pr/number 2}]
          m (events/handle-prs-synced (fresh) {:pr-items prs})]
      (is (= 2 (count (:pr-items m))))
      (is (str/includes? (:flash-message m) "2 PRs")))))

(deftest ^{:stratum 1} handle-prs-synced-refreshes-active-detail-and-filter-test
  (testing "sync updates the active PR detail and recomputes an active filter"
    (let [old-pr {:pr/repo "r1" :pr/number 1 :pr/title "Old"}
          new-pr {:pr/repo "r1" :pr/number 1 :pr/title "New" :pr/status :merged}
          other-pr {:pr/repo "r2" :pr/number 2 :pr/title "Other" :pr/status :open}
          m (-> (fresh)
                (assoc :active-filter "status:merged")
                (assoc-in [:detail :selected-pr] old-pr)
                (events/handle-prs-synced {:pr-items [new-pr other-pr]}))]
      (is (= "New" (get-in m [:detail :selected-pr :pr/title])))
      (is (= #{0} (:filtered-indices m))))))

(deftest ^{:stratum 1} handle-prs-synced-empty-test
  (testing "empty sync clears items"
    (let [m (-> (fresh)
                (assoc :pr-items [{:pr/repo "r1" :pr/number 1}])
                (events/handle-prs-synced {:pr-items []}))]
      (is (empty? (:pr-items m))))))

(deftest ^{:stratum 1} handle-prs-synced-nil-test
  (testing "nil pr-items treated as empty"
    (let [m (events/handle-prs-synced (fresh) {:pr-items nil})]
      (is (empty? (:pr-items m))))))

(deftest ^{:stratum 1} handle-policy-evaluated-passed-test
  (testing "passed policy shows passed flash"
    (let [m (-> (fresh)
                (assoc :pr-items [{:pr/repo "r1" :pr/number 42 :pr/title "test"}])
                (events/handle-policy-evaluated
                 {:pr-id ["r1" 42]
                  :result {:evaluation/passed? true}}))]
      (is (str/includes? (:flash-message m) "passed")))))

(deftest ^{:stratum 1} handle-policy-evaluated-failed-test
  (testing "failed policy shows violation count"
    (let [m (-> (fresh)
                (assoc :pr-items [{:pr/repo "r1" :pr/number 42}])
                (events/handle-policy-evaluated
                 {:pr-id ["r1" 42]
                  :result {:evaluation/passed? false
                           :evaluation/violations [{:rule :r1} {:rule :r2}]}}))]
      (is (str/includes? (:flash-message m) "FAILED"))
      (is (str/includes? (:flash-message m) "2 violation")))))

(deftest ^{:stratum 1} handle-policy-evaluated-error-test
  (testing "nil passed? shows error flash"
    (let [m (-> (fresh)
                (assoc :pr-items [{:pr/repo "r1" :pr/number 42}])
                (events/handle-policy-evaluated
                 {:pr-id ["r1" 42]
                  :result {:evaluation/passed? nil
                           :evaluation/error "timeout"}}))]
      (is (str/includes? (:flash-message m) "error")))))

(deftest ^{:stratum 1} handle-policy-evaluated-updates-detail-test
  (testing "updates active detail PR policy"
    (let [m (-> (fresh)
                (assoc :pr-items [{:pr/repo "r1" :pr/number 42}])
                (assoc-in [:detail :selected-pr] {:pr/repo "r1" :pr/number 42})
                (events/handle-policy-evaluated
                 {:pr-id ["r1" 42]
                  :result {:evaluation/passed? true}}))]
      (is (true? (get-in m [:detail :selected-pr :pr/policy :evaluation/passed?]))))))

;; ---------------------------------------------------------------------------- Train events
(deftest ^{:stratum 1} handle-train-created-test
  (testing "sets active train id and flashes"
    (let [m (events/handle-train-created (fresh) {:train-id :t1 :train-name "Release Train"})]
      (is (= :t1 (:active-train-id m)))
      (is (str/includes? (:flash-message m) "Release Train")))))

(deftest ^{:stratum 1} handle-prs-added-to-train-test
  (testing "sets selected train and flashes count"
    (let [m (events/handle-prs-added-to-train (fresh) {:train {:train/id :t1} :added 5})]
      (is (= {:train/id :t1} (get-in m [:detail :selected-train])))
      (is (str/includes? (:flash-message m) "5 PR")))))

(deftest ^{:stratum 1} handle-merge-started-test
  (testing "flashes merging message"
    (let [m (events/handle-merge-started (fresh) {:pr-number 99})]
      (is (str/includes? (:flash-message m) "#99")))))

;; ---------------------------------------------------------------------------- Batch action events
(deftest ^{:stratum 1} handle-review-completed-test
  (testing "updates PRs with policy results"
    (let [prs [{:pr/repo "r1" :pr/number 1} {:pr/repo "r2" :pr/number 2}]
          results [{:pr-id ["r1" 1] :result {:evaluation/passed? true}}
                   {:pr-id ["r2" 2] :result {:evaluation/passed? false}}]
          m (-> (fresh)
                (assoc :pr-items prs)
                (events/handle-review-completed {:results results}))]
      (is (some? (get-in m [:pr-items 0 :pr/policy])))
      (is (str/includes? (:flash-message m) "Review complete")))))

(deftest ^{:stratum 1} handle-remediation-completed-test
  (let [m (events/handle-remediation-completed (fresh) {:fixed 3 :failed 1})]
    (is (str/includes? (:flash-message m) "3 fixed"))))

(deftest ^{:stratum 1} handle-decomposition-started-test
  (let [m (events/handle-decomposition-started (fresh)
                                               {:pr-id [:repo 42] :sub-prs [1 2 3]})]
    (is (str/includes? (:flash-message m) "3 sub-PRs"))))

;; ---------------------------------------------------------------------------- Repos events
(deftest ^{:stratum 1} handle-repos-discovered-success-test
  (testing "success path updates fleet repos"
    (let [m (events/handle-repos-discovered (fresh)
                                            {:success? true :repos ["r1" "r2"] :discovered 2 :added 1 :owner "acme"})]
      (is (= ["r1" "r2"] (:fleet-repos m)))
      (is (str/includes? (:flash-message m) "Discovered")))))

(deftest ^{:stratum 1} handle-repos-discovered-failure-test
  (testing "failure path shows error"
    (let [m (events/handle-repos-discovered (fresh)
                                            {:success? false :error "auth failed"})]
      (is (str/includes? (:flash-message m) "failed")))))

(deftest ^{:stratum 1} handle-repos-browsed-success-test
  (testing "success populates browse-repos and clears loading"
    (let [m (-> (fresh)
                (assoc :browse-repos-loading? true)
                (events/handle-repos-browsed {:success? true
                                              :repos ["r1" "r2"]
                                              :provider :github}))]
      (is (= ["r1" "r2"] (:browse-repos m)))
      (is (false? (:browse-repos-loading? m)))
      (is (str/includes? (:flash-message m) "github")))))

(deftest ^{:stratum 1} handle-repos-browsed-failure-test
  (testing "failure clears loading and shows error"
    (let [m (-> (fresh)
                (assoc :browse-repos-loading? true)
                (events/handle-repos-browsed {:success? false
                                              :error "rate limited"
                                              :error-source :rest}))]
      (is (false? (:browse-repos-loading? m)))
      (is (str/includes? (:flash-message m) "rate limited")))))

(deftest ^{:stratum 1} handle-repos-browsed-no-error-detail-test
  (testing "nil error shows fallback message"
    (let [m (-> (fresh)
                (assoc :browse-repos-loading? true)
                (events/handle-repos-browsed {:success? false :error nil}))]
      (is (str/includes? (:flash-message m) "no error details")))))

(deftest ^{:stratum 1} handle-repos-browsed-repo-manager-source-test
  (testing "source :repo-manager resets repo manager state"
    (let [m (-> (fresh)
                (assoc :browse-repos-loading? true
                       :selected-idx 5
                       :selected-ids #{"old"})
                (events/handle-repos-browsed {:success? true
                                              :source :repo-manager
                                              :repos ["r1"]}))]
      (is (= :browse (:repo-manager-source m)))
      (is (= 0 (:selected-idx m)))
      (is (= #{} (:selected-ids m))))))

;; ---------------------------------------------------------------------------- Chat events
(deftest ^{:stratum 1} handle-chat-response-test
  (testing "appends assistant message and clears pending"
    (let [m (-> (fresh)
                (assoc-in [:chat :pending?] true)
                (events/handle-chat-response {:content "Hello!" :actions []}))
          msgs (get-in m [:chat :messages])]
      (is (= 1 (count msgs)))
      (is (= :assistant (:role (first msgs))))
      (is (= "Hello!" (:content (first msgs))))
      (is (false? (get-in m [:chat :pending?]))))))

(deftest ^{:stratum 1} handle-chat-response-nil-content-test
  (testing "nil content defaults to 'No response'"
    (let [m (events/handle-chat-response (fresh) {:content nil :actions nil})
          msg (first (get-in m [:chat :messages]))]
      (is (= "No response" (:content msg))))))

(deftest ^{:stratum 1} handle-chat-action-result-test
  (testing "success action result sets flash"
    (let [m (events/handle-chat-action-result (fresh) {:success? true :message "Done"})]
      (is (= "Done" (:flash-message m)))))

  (testing "failure with no message uses default"
    (let [m (events/handle-chat-action-result (fresh) {:success? false})]
      (is (= "Action failed" (:flash-message m))))))

;; ---------------------------------------------------------------------------- Unknown workflow-id handling
(deftest ^{:stratum 1} unknown-workflow-id-is-noop-test
  (testing "events for unknown workflow-ids are no-ops (DAG children)"
    (let [wf-id (random-uuid)
          m (events/handle-agent-status (fresh)
                                        {:workflow-id wf-id :agent :planner :status :thinking :message "hi"})]
      (is (= 0 (count (:workflows m)))))))

(deftest ^{:stratum 1} known-workflow-not-duplicated-test
  (testing "multiple events for same known workflow don't add duplicates"
    (let [wf-id (random-uuid)
          m (-> (fresh)
                (with-workflow wf-id)
                (events/handle-agent-status {:workflow-id wf-id :agent :a :status :ok :message ""}))
          m2 (events/handle-phase-changed m {:workflow-id wf-id :phase :plan})]
      (is (= 1 (count (:workflows m2)))))))

;; ---------------------------------------------------------------------------- PR update/remove
(deftest ^{:stratum 1} handle-pr-updated-test
  (testing "merges updated fields into matching PR"
    (let [m (-> (fresh)
                (assoc :pr-items [{:pr/repo "r1" :pr/number 1 :pr/title "Old" :pr/status :open}])
                (events/handle-pr-updated {:pr/repo "r1" :pr/number 1 :pr/status :merge-ready}))]
      (is (= :merge-ready (get-in m [:pr-items 0 :pr/status])))
      (is (= "Old" (get-in m [:pr-items 0 :pr/title]))))))

(deftest ^{:stratum 1} handle-pr-removed-test
  (testing "removes matching PR from items"
    (let [m (-> (fresh)
                (assoc :pr-items [{:pr/repo "r1" :pr/number 1}
                                  {:pr/repo "r2" :pr/number 2}])
                (events/handle-pr-removed {:pr/repo "r1" :pr/number 1}))]
      (is (= 1 (count (:pr-items m))))
      (is (= "r2" (get-in m [:pr-items 0 :pr/repo]))))))

;; ---------------------------------------------------------------------------- PR sync with cached risk
(deftest ^{:stratum 1} handle-prs-synced-applies-cached-risk-test
  (testing "cached-risk is merged into model when agent-risk is empty"
    (let [cached {["r1" 1] {:level :high :reason "risky"}}
          m (events/handle-prs-synced (fresh)
                                      {:pr-items [{:pr/repo "r1" :pr/number 1}]
                                       :cached-risk cached})]
      (is (= cached (:agent-risk m)))))

  (testing "cached-risk is NOT applied when model already has agent-risk"
    (let [existing {["r1" 1] {:level :low :reason "safe"}}
          cached {["r1" 1] {:level :high :reason "risky"}}
          m (-> (fresh)
                (assoc :agent-risk existing)
                (events/handle-prs-synced {:pr-items [{:pr/repo "r1" :pr/number 1}]
                                           :cached-risk cached}))]
      (is (= existing (:agent-risk m))))))

(deftest ^{:stratum 1} handle-prs-synced-triggers-batch-policy-eval-test
  (testing "unevaluated PRs trigger batch-evaluate-policy side-effect"
    (let [prs [{:pr/repo "r1" :pr/number 1 :pr/title "t1"}
               {:pr/repo "r2" :pr/number 2 :pr/title "t2" :pr/policy {:evaluation/passed? true}}]
          m (events/handle-prs-synced (fresh) {:pr-items prs})]
      ;; Should fire side-effects for risk triage and batch policy eval
      (is (some? (:side-effects m)))
      (is (some #(= :batch-evaluate-policy (:type %)) (:side-effects m))))))

(deftest ^{:stratum 1} handle-prs-synced-triggers-risk-triage-test
  (testing "new PRs trigger fleet-risk-triage side-effect"
    (let [prs [{:pr/repo "r1" :pr/number 1 :pr/title "t1"}]
          m (events/handle-prs-synced (fresh) {:pr-items prs})]
      (is (some #(= :fleet-risk-triage (:type %)) (:side-effects m))))))

(deftest ^{:stratum 1} handle-prs-synced-skips-triage-when-hash-unchanged-test
  (testing "no risk triage when PR hash hasn't changed"
    (let [prs [{:pr/repo "r1" :pr/number 1 :pr/title "t1" :pr/policy {:evaluation/passed? true}}]
          ;; First sync — establishes the hash
          m1 (events/handle-prs-synced (fresh) {:pr-items prs})
          ;; Second sync — same PRs, hash unchanged
          m2 (events/handle-prs-synced (dissoc m1 :side-effects :side-effect) {:pr-items prs})]
      (is (nil? (some #(= :fleet-risk-triage (:type %)) (:side-effects m2)))))))

(deftest ^{:stratum 1} handle-prs-synced-error-test
  (testing "error payload shows error flash"
    (let [m (events/handle-prs-synced (fresh) {:pr-items [] :error "API timeout"})]
      (is (str/includes? (:flash-message m) "PR sync failed")))))

;; ---------------------------------------------------------------------------- Policy cache side-effect
(deftest ^{:stratum 1} handle-policy-evaluated-emits-cache-side-effect-test
  (testing "policy evaluation emits cache-policy-result side-effect"
    (let [m (-> (fresh)
                (assoc :pr-items [{:pr/repo "r1" :pr/number 42}])
                (events/handle-policy-evaluated
                 {:pr-id ["r1" 42]
                  :result {:evaluation/passed? true}}))]
      (is (= :cache-policy-result (:type (:side-effect m))))
      (is (= ["r1" 42] (:pr-id (:side-effect m)))))))

;; ---------------------------------------------------------------------------- Fleet risk triage — cache side-effect
(deftest ^{:stratum 1} handle-fleet-risk-triaged-emits-cache-side-effect-test
  (testing "risk triage emits cache-risk-triage side-effect"
    (let [m (events/handle-fleet-risk-triaged (fresh)
                                              {:assessments [{:id ["r1" 1] :level "high" :reason "risky"}]})]
      (is (= :cache-risk-triage (:type (:side-effect m)))))))

;; ---------------------------------------------------------------------------- ensure-workflow
(deftest ^{:stratum 1} ensure-workflow-test
  (testing "adds placeholder workflow when id is unknown"
    (let [wf-id (random-uuid)
          m (events/ensure-workflow (fresh) wf-id)]
      (is (= 1 (count (:workflows m))))
      (is (= :running (:status (first (:workflows m)))))))

  (testing "no-op when workflow already exists"
    (let [wf-id (random-uuid)
          m (-> (fresh) (with-workflow wf-id) (events/ensure-workflow wf-id))]
      (is (= 1 (count (:workflows m))))))

  (testing "no-op when workflow-id is nil"
    (let [m (events/ensure-workflow (fresh) nil)]
      (is (= 0 (count (:workflows m)))))))
