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
(ns ai.miniforge.workflow.runner-environment-persist-test
  "A persist that does not happen must say so. Every non-persisting
   outcome of persist-workspace-at-phase-boundary! leaves a log entry
   naming the phase and the reason; a worktree known only to the phase
   context still persists. Each boundary's result is tracked on the run:
   the phases still unpersisted, those still unpublished and the commit
   last pushed."
  (:require [clojure.test :refer [deftest is testing]]
            [ai.miniforge.dag-executor.interface :as dag]
            [ai.miniforge.dag-executor.result :as result]
            [ai.miniforge.gate.interface :as gate]
            [ai.miniforge.logging.interface :as log]
            [ai.miniforge.phase.interface.boundary-commit :as boundary-commit]
            [ai.miniforge.workflow.messages :as messages]
            [ai.miniforge.workflow.context :as ctx]
            [ai.miniforge.workflow.execution :as execution]
            [ai.miniforge.workflow.phase-test-support :as phase-test-support]
            [ai.miniforge.workflow.runner-environment :as env]
            [ai.miniforge.workflow.runner-events :as events]
            [ai.miniforge.workflow.runner-phase-step :as phase-step]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private commit-1
  "A commit a boundary persist pushed, as `git rev-parse HEAD` gives it."
  (apply str (repeat 40 "1")))

(def ^{:stratum 0} ^:private commit-2
  (apply str (repeat 40 "2")))

(def ^{:stratum 0} ^:private commit-3
  (apply str (repeat 40 "3")))

(defn- ^{:stratum 0} capturing-logger
  "A logger whose entries land in `sink`."
  [sink]
  (log/create-logger {:min-level :debug
                      :output (fn [entry] (swap! sink conj entry))}))

(defn- ^{:stratum 0} events-of [sink]
  (mapv (juxt :log/event #(get-in % [:data :reason])) @sink))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-the-last-pushed-commit-is-kept
  (testing "given a push, or the remote branch found at HEAD → that commit is
            recorded; given a held commit, nothing to do, a rejected or a
            skipped persist → the last one is kept"
    (let [pushed (env/track-pushed (result/ok {:persisted? true :pushed? true :commit-sha commit-2})
                                   {:execution/pushed-sha commit-1})]
      (is (= commit-2 (:execution/pushed-sha pushed)))
      (is (= commit-3 (:execution/pushed-sha
                       (env/track-pushed (result/ok {:persisted? false :no-changes? true :on-remote? true
                                                     :commit-sha commit-3})
                                         pushed))))
      (doseq [r [(result/ok {:persisted? true :pushed? false :commit-sha commit-3})
                 (result/ok {:persisted? false :commit-sha nil :no-changes? true})
                 (result/err :persist-push-failed "rejected")
                 nil]]
        (is (= commit-2 (:execution/pushed-sha (env/track-pushed r pushed))) (pr-str r))))))

(deftest ^{:stratum 1} test-work-is-unpublished-until-a-push
  (testing "given a held commit, a rejected or a skipped persist → its phase
            is unpublished; given nothing to do from the local tier → the
            phases stay as they were; given a push, or the remote branch
            found at HEAD → they clear"
    (let [at    (fn [phase] {:execution/current-phase phase})
          held  (env/track-unpublished (at :implement) (result/ok {:persisted? true :pushed? false :commit-sha commit-1}) {})
          clean (env/track-unpublished (at :verify) (result/ok {:persisted? false :commit-sha nil :no-changes? true}) held)]
      (is (= #{:implement} (:execution/unpublished-phases held)))
      (is (= #{:implement} (:execution/unpublished-phases clean)))
      (doseq [r [(result/err :persist-push-failed "rejected") nil]]
        (is (= #{:implement :review} (:execution/unpublished-phases (env/track-unpublished (at :review) r clean)))
            (pr-str r)))
      (doseq [r [(result/ok {:persisted? true :pushed? true :commit-sha commit-3})
                 (result/ok {:persisted? false :no-changes? true :on-remote? true :commit-sha commit-1})]]
        (is (nil? (:execution/unpublished-phases (env/track-unpublished (at :release) r clean))) (pr-str r))))))

(deftest ^{:stratum 1} test-a-held-persist-at-the-pushed-commit-adds-nothing
  (testing "given a held persist whose HEAD is the commit the run last put on
            the branch → nothing is added; given one at another commit → its
            phase is added"
    (let [at     (fn [phase] {:execution/current-phase phase})
          held   (fn [sha] (result/ok {:persisted? true :pushed? false :commit-sha sha}))
          pushed {:execution/pushed-sha commit-1}]
      (is (nil? (:execution/unpublished-phases (env/track-unpublished (at :review) (held commit-1) pushed))))
      (is (= #{:review} (:execution/unpublished-phases (env/track-unpublished (at :review) (held commit-2) pushed))))
      (is (= #{:review} (:execution/unpublished-phases (env/track-unpublished (at :review) (held commit-1) {})))
          "nothing pushed yet"))))

(deftest ^{:stratum 1} test-each-phase-step-tracks-its-boundary-persist
  (testing "given a rejected push → its phase stays unpersisted and
            unpublished, and the last pushed commit as it was; given a later
            push → the phase is cleared and its commit recorded"
    (let [control-state (atom {:paused false :stopped false :adjustments {}})
          context  (ctx/create-context {:workflow/id :test :workflow/version "1.0.0"
                                        :workflow/pipeline [{:phase phase-test-support/runner-test-done}]}
                                       {:task "Test"} {})
          persists (atom [(result/err :persist-push-failed "rejected")
                          (result/ok {:persisted? true :pushed? true :commit-sha commit-2})])]
      (with-redefs [execution/execute-phase-step (fn [_pipeline ctx & _] ctx)
                    env/persist-workspace-at-phase-boundary! (fn [_ _] (ffirst (swap-vals! persists rest)))
                    events/check-backend-health-at-boundary! (constantly nil)]
        (let [rejected (phase-step/execute-phase [] context {} control-state)
              pushed   (phase-step/execute-phase [] rejected {} control-state)]
          (is (seq (:execution/unpersisted-phases rejected)))
          (is (seq (:execution/unpublished-phases rejected)))
          (is (nil? (:execution/pushed-sha rejected)))
          (is (empty? (:execution/unpersisted-phases pushed)))
          (is (empty? (:execution/unpublished-phases pushed)))
          (is (= commit-2 (:execution/pushed-sha pushed))))))))

(deftest ^{:stratum 1} skipped-persist-is-logged-with-its-reason
  (let [sink (atom [])]
    (with-redefs [env/env-logger (capturing-logger sink)
                  dag/persist-workspace! (fn [& _] (result/ok {:persisted? true}))]
      (testing "no worktree anywhere -> :no-worktree"
        (is (nil? (env/persist-workspace-at-phase-boundary!
                   {:execution/executor ::stub :execution/environment-id (random-uuid)}
                   {:execution/current-phase :implement})))
        (is (= [[:workflow/persist-skipped :no-worktree]] (events-of sink))))
      (testing "no environment id -> :no-environment-id"
        (reset! sink [])
        (env/persist-workspace-at-phase-boundary!
         {:execution/executor ::stub :execution/worktree-path "/tmp/wt"}
         {:execution/current-phase :implement})
        (is (= [[:workflow/persist-skipped :no-environment-id]] (events-of sink))))
      (testing "no executor -> :no-executor"
        (reset! sink [])
        (env/persist-workspace-at-phase-boundary! {} {:execution/current-phase :verify})
        (is (= [[:workflow/persist-skipped :no-executor]] (events-of sink)))))))

(deftest ^{:stratum 1} worktree-known-only-to-the-phase-context-still-persists
  (let [sink (atom []) opts-seen (atom nil)]
    (with-redefs [env/env-logger (capturing-logger sink)
                  gate/outgoing-secrets (constantly {:passed? true})
                  dag/persist-workspace! (fn [_ _ opts] (reset! opts-seen opts)
                                           (result/ok {:persisted? false :no-changes? true :branch "task-x"}))]
      (env/persist-workspace-at-phase-boundary!
       {:execution/executor ::stub :execution/environment-id (random-uuid)}
       {:execution/current-phase :implement :execution/worktree-path "/tmp/phase-wt"})
      (is (= "/tmp/phase-wt" (:workdir @opts-seen)) "the phase context's worktree is used")
      (is (= [[:workflow/persist-no-changes nil]] (events-of sink))
          "a clean worktree is reported, not silent"))))

(deftest ^{:stratum 1} rejected-persist-is-logged
  (let [sink (atom [])]
    (with-redefs [env/env-logger (capturing-logger sink)
                  gate/outgoing-secrets (constantly {:passed? true})
                  dag/persist-workspace! (fn [& _] (result/err :worktree-missing "gone"))]
      (env/persist-workspace-at-phase-boundary!
       {:execution/executor ::stub :execution/environment-id (random-uuid)
        :execution/worktree-path "/tmp/wt" :execution/current-phase :implement}
       {:execution/current-phase :verify})
      (is (= [:workflow/persist-rejected] (mapv :log/event @sink)))
      (is (= "Workspace persist rejected at implement: :worktree-missing"
             (:log/message (first @sink)))
          "the executor's error code is in the message"))))

(deftest ^{:stratum 1} an-unscannable-worktree-is-committed-but-not-pushed
  (let [sink (atom []) opts-seen (atom nil)]
    (with-redefs [env/env-logger (capturing-logger sink)
                  dag/persist-workspace! (fn [_ _ opts] (reset! opts-seen opts)
                                           (result/ok {:persisted? true :pushed? false :branch "task-x"}))]
      (env/persist-workspace-at-phase-boundary!
       {:execution/executor ::stub :execution/environment-id (random-uuid)
        :execution/worktree-path "/nonexistent/not-a-repo"}
       {:execution/current-phase :plan})
      (is (false? (:push? @opts-seen)) "the commit is held back from the remote")
      (is (= [[:workflow/persist-unscanned :worktree-uninspectable]
              [:workflow/persist-held :worktree-uninspectable]]
             (events-of sink))
          "a warning names the reason"))))

(deftest ^{:stratum 1} the-persist-scan-uses-the-carried-task-base
  (testing "the implement phase's recorded base refs reach the scan, ahead of the environment base"
    (let [seen (atom nil)]
      (with-redefs [env/env-logger (capturing-logger (atom []))
                    gate/outgoing-secrets (fn [ctx] (reset! seen ctx) {:passed? true})
                    dag/persist-workspace! (fn [& _] (result/ok {:persisted? false :no-changes? true}))]
        (env/persist-workspace-at-phase-boundary!
         {:execution/executor ::stub :execution/environment-id (random-uuid)
          :execution/worktree-path "/tmp/wt"
          :execution/environment-metadata {:base-sha "restored-head"}}
         {:execution/current-phase :plan
          :execution/phase-results {:implement {:artifact {:code/base-refs ["task-base"]}}}})
        (is (= ["task-base"] (:execution/task-base-refs @seen)))))))

(deftest ^{:stratum 1} persist-carries-the-environment-fork-commit
  (testing "the environment's recorded fork commit reaches the executor beside its branch"
    (let [opts-seen (atom nil)]
      (with-redefs [env/env-logger (capturing-logger (atom []))
                    gate/outgoing-secrets (constantly {:passed? true})
                    dag/persist-workspace! (fn [_ _ opts] (reset! opts-seen opts)
                                             (result/ok {:persisted? true}))]
        (env/persist-workspace-at-phase-boundary!
         {:execution/executor ::stub :execution/environment-id (random-uuid)
          :execution/worktree-path "/tmp/wt"
          :execution/environment-metadata {:base-branch "HEAD" :base-sha "fork-sha"}}
         {:execution/current-phase :implement})
        (is (= "fork-sha" (:base-sha @opts-seen)))
        (is (= "HEAD" (:base-branch @opts-seen)))))))

(deftest ^{:stratum 1} governed-persistence-runs-in-the-capsule-checkout
  (testing "the capsule executor is given the capsule's checkout, not the host worktree path"
    (let [opts-seen (atom nil)]
      (with-redefs [env/env-logger (capturing-logger (atom []))
                    gate/outgoing-secrets (constantly {:passed? true})
                    dag/persist-workspace! (fn [_ _ opts] (reset! opts-seen opts)
                                             (result/ok {:persisted? false :no-changes? true}))]
        (env/persist-workspace-at-phase-boundary!
         {:execution/executor ::capsule :execution/environment-id (random-uuid)
          :execution/mode :governed
          :execution/worktree-path "/host/worktrees/task-1"
          :execution/capsule-workdir "/workspace"}
         {:execution/current-phase :implement})
        (is (= "/workspace" (:workdir @opts-seen)))))))

(deftest ^{:stratum 1} a-phase-whose-persist-failed-is-named-by-the-next-commit
  (testing "work a failed persist left in the worktree keeps its phase on the
            next boundary commit, and a successful persist clears it"
    (let [failed    (env/track-unpersisted {:execution/current-phase :implement}
                                           {:execution/current-phase :verify}
                                           (result/err :persist-push-failed "rejected"))
          skipped   (env/track-unpersisted {:execution/current-phase :implement}
                                           {:execution/current-phase :verify}
                                           nil)
          opts-seen (atom nil)]
      (is (= #{:implement} (:execution/unpersisted-phases failed)))
      (is (= #{:implement} (:execution/unpersisted-phases skipped)))
      (with-redefs [env/env-logger (capturing-logger (atom []))
                    gate/outgoing-secrets (constantly {:passed? true})
                    dag/persist-workspace! (fn [_ _ opts] (reset! opts-seen opts)
                                             (result/ok {:persisted? true :pushed? true}))]
        (env/persist-workspace-at-phase-boundary!
         (assoc failed :execution/executor ::stub :execution/environment-id (random-uuid)
                :execution/worktree-path "/tmp/wt")
         {:execution/current-phase :review}))
      (is (= (boundary-commit/with-phase-trailers
               (messages/t :env/persist-message {:phase "verify"}) [:implement :verify])
             (:message @opts-seen)))
      (is (not (contains? (env/track-unpersisted failed failed (result/ok {:persisted? true}))
                          :execution/unpersisted-phases)))))
  (testing "a phase the governed guard refused ran nothing, so it is not noted"
    (is (not (contains? (env/track-unpersisted {:execution/current-phase :implement}
                                               {:execution/current-phase :implement
                                                :execution/governed-refusal {:phase :implement}}
                                               nil)
                        :execution/unpersisted-phases)))))
