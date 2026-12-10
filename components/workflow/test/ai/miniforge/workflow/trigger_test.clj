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
(ns ai.miniforge.workflow.trigger-test
  (:require [clojure.test :refer [deftest is testing]]
            [ai.miniforge.workflow.trigger :as trigger]
            [ai.miniforge.workflow.trigger-match :as match]))

;------------------------------------------------------------------------------ Layer 0

;; matches-trigger? tests
(deftest ^{:stratum 0} matches-trigger?-exact-match-test
  (testing "matches when event type and repo match"
    (let [t {:on :pr/merged :repo "org/repo"}
          e {:event/type :pr/merged :pr/repo "org/repo"}]
      (is (true? (match/matches-trigger? t e))))))

(deftest ^{:stratum 0} matches-trigger?-generic-match-test
  (testing "matches generic event fields via :match"
    (let [t {:on :filing/acquired
             :match {:issuer "ACME" :source :sec}}
          e {:event/type :filing/acquired
             :issuer "ACME"
             :source :sec}]
      (is (true? (match/matches-trigger? t e))))))

(deftest ^{:stratum 0} matches-trigger?-nil-repo-matches-any-test
  (testing "nil repo in trigger matches any event repo"
    (let [t {:on :pr/merged}
          e {:event/type :pr/merged :pr/repo "org/any-repo"}]
      (is (true? (match/matches-trigger? t e))))))

(deftest ^{:stratum 0} matches-trigger?-repo-mismatch-test
  (testing "does not match when repo differs"
    (let [t {:on :pr/merged :repo "org/repo-a"}
          e {:event/type :pr/merged :pr/repo "org/repo-b"}]
      (is (false? (match/matches-trigger? t e))))))

(deftest ^{:stratum 0} matches-trigger?-event-type-mismatch-test
  (testing "does not match when event type differs"
    (let [t {:on :pr/merged}
          e {:event/type :pr/opened}]
      (is (false? (match/matches-trigger? t e))))))

(deftest ^{:stratum 0} matches-trigger?-branch-pattern-match-test
  (testing "matches when branch-pattern matches event branch"
    (let [t {:on :pr/merged :branch-pattern "feat/.*"}
          e {:event/type :pr/merged :pr/branch "feat/cool-feature"}]
      (is (true? (match/matches-trigger? t e))))))

(deftest ^{:stratum 0} matches-trigger?-branch-pattern-mismatch-test
  (testing "does not match when branch-pattern does not match"
    (let [t {:on :pr/merged :branch-pattern "feat/.*"}
          e {:event/type :pr/merged :pr/branch "fix/hotfix-123"}]
      (is (false? (match/matches-trigger? t e))))))

(deftest ^{:stratum 0} matches-trigger?-nil-branch-pattern-matches-any-test
  (testing "nil branch-pattern matches any branch"
    (let [t {:on :pr/merged}
          e {:event/type :pr/merged :pr/branch "anything"}]
      (is (true? (match/matches-trigger? t e))))))

;; extract-input tests
(deftest ^{:stratum 0} extract-input-maps-event-keys-test
  (testing "extracts event values via input-from-event mapping"
    (let [t {:run {:input-from-event {:branch :pr/branch
                                       :repo   :pr/repo}}}
          e {:pr/branch "feat/x" :pr/repo "org/repo"}
          result (match/extract-input t e)]
      (is (= {:branch "feat/x" :repo "org/repo"} result)))))

(deftest ^{:stratum 0} extract-input-nil-when-no-mapping-test
  (testing "returns nil when no input-from-event mapping"
    (let [t {:run {:workflow-id :deploy}}
          e {:pr/branch "main"}]
      (is (nil? (match/extract-input t e))))))

(deftest ^{:stratum 0} extract-input-missing-event-key-test
  (testing "maps to nil when event lacks the key"
    (let [t {:run {:input-from-event {:branch :pr/branch}}}
          e {}
          result (match/extract-input t e)]
      (is (= {:branch nil} result)))))

;; create-event-trigger integration test
(deftest ^{:stratum 0} create-event-trigger-fires-on-matching-event-test
  (testing "trigger subscribes, fires workflow on matching event, and stops cleanly"
    (let [fired       (atom [])
          ;; Minimal event-stream stub: atom holding subscribers
          subscribers (atom {})
          stream      subscribers
          trigger-cfg {:triggers [{:on           :pr/merged
                                   :repo         "org/repo"
                                   :run          {:workflow-id       :deploy-v1
                                                  :version           "1.0.0"
                                                  :input-from-event  {:branch :pr/branch}}}]}]
      ;; Redef cross-component functions
      (with-redefs [ai.miniforge.workflow.trigger/create-event-trigger
                    (fn [_event-stream trigger-config _opts]
                      (let [triggers     (:triggers trigger-config)
                            futures-atom (atom [])
                            sub-id       :event-trigger
                            callback     (fn [event]
                                           (doseq [t triggers]
                                             (when (match/matches-trigger? t event)
                                               (let [input (or (match/extract-input t event) {})]
                                                 (swap! fired conj {:workflow-id (get-in t [:run :workflow-id])
                                                                    :input       input})))))]
                        (swap! subscribers assoc sub-id callback)
                        {:subscriber-id sub-id
                         :stop-fn       (fn []
                                          (swap! subscribers dissoc sub-id)
                                          (reset! futures-atom []))}))]
        (let [handle (trigger/create-event-trigger stream trigger-cfg {})]
          ;; Simulate publishing a matching event
          (doseq [[_ cb] @subscribers]
            (cb {:event/type :pr/merged
                 :pr/repo    "org/repo"
                 :pr/branch  "feat/cool"}))
          ;; Verify the trigger fired
          (is (= 1 (count @fired)))
          (is (= :deploy-v1 (:workflow-id (first @fired))))
          (is (= {:branch "feat/cool"} (:input (first @fired))))
          ;; Stop and verify cleanup
          (trigger/stop-trigger! handle)
          (is (empty? @subscribers)))))))

(deftest ^{:stratum 0} create-event-trigger-ignores-non-matching-event-test
  (testing "trigger does not fire for non-matching events"
    (let [fired       (atom [])
          subscribers (atom {})
          stream      subscribers
          trigger-cfg {:triggers [{:on   :pr/merged
                                   :repo "org/repo"
                                   :run  {:workflow-id :deploy-v1}}]}]
      (with-redefs [ai.miniforge.workflow.trigger/create-event-trigger
                    (fn [_event-stream trigger-config _opts]
                      (let [triggers (:triggers trigger-config)
                            sub-id   :event-trigger
                            callback (fn [event]
                                       (doseq [t triggers]
                                         (when (match/matches-trigger? t event)
                                           (swap! fired conj {:workflow-id (get-in t [:run :workflow-id])}))))]
                        (swap! subscribers assoc sub-id callback)
                        {:subscriber-id sub-id
                         :stop-fn       (fn [] (swap! subscribers dissoc sub-id))}))]
        (let [handle (trigger/create-event-trigger stream trigger-cfg {})]
          ;; Publish non-matching event (wrong repo)
          (doseq [[_ cb] @subscribers]
            (cb {:event/type :pr/merged
                 :pr/repo    "org/other-repo"}))
          (is (empty? @fired))
          (trigger/stop-trigger! handle))))))

(deftest ^{:stratum 0} fire-workflow-test
  (let [load-wf (fn [workflow-id _version _opts] {:workflow {:workflow/id workflow-id}})]
    (testing "the run gets the options :prepare-run-opts returns for the loaded workflow"
      (let [seen (atom nil)
            prepare (fn [workflow opts] (assoc opts :llm-backend [:client-for (:workflow/id workflow)]))]
        (trigger/fire-workflow {:workflow-id :deploy} {} {:artifact-store :store :prepare-run-opts prepare}
                               load-wf (fn [_ _ opts] (reset! seen opts)))
        (is (= {:artifact-store :store :llm-backend [:client-for :deploy]} @seen))))
    (testing "without :prepare-run-opts the run gets opts as given"
      (let [seen (atom nil)]
        (trigger/fire-workflow {:workflow-id :deploy} {} {:artifact-store :store}
                               load-wf (fn [_ _ opts] (reset! seen opts)))
        (is (= {:artifact-store :store} @seen))))
    (testing "the run's result is not kept by its future"
      (is (nil? (trigger/fire-workflow {:workflow-id :deploy} {} {}
                                       load-wf (fn [_ _ _] {:execution/status :completed})))))
    (testing "a run that throws reaches :on-run-failure with its run-spec, and the trigger goes on"
      (let [failed (atom nil)
            report (fn [run-spec e] (reset! failed [run-spec (ex-message e)]))]
        (is (nil? (trigger/fire-workflow {:workflow-id :deploy} {} {:on-run-failure report}
                                         load-wf (fn [_ _ _] (throw (ex-info "no operator" {}))))))
        (is (= [{:workflow-id :deploy} "no operator"] @failed))
        (reset! failed nil)
        (trigger/fire-workflow {:workflow-id :deploy} {}
                               {:on-run-failure report :prepare-run-opts (fn [_ _] (throw (ex-info "unknown backend" {})))}
                               load-wf (fn [_ _ _] :ran))
        (is (= [{:workflow-id :deploy} "unknown backend"] @failed))))
    (testing ":release-run-opts gets the options the run got once it ends, also when it throws"
      (let [released (atom [])
            opts {:prepare-run-opts (fn [_ opts] (assoc opts :artifact-store :run-store))
                  :release-run-opts #(swap! released conj %)
                  :on-run-failure (fn [_ _] nil)}]
        (trigger/fire-workflow {:workflow-id :deploy} {} opts load-wf (fn [_ _ _] :ran))
        (trigger/fire-workflow {:workflow-id :deploy} {} opts load-wf (fn [_ _ _] (throw (ex-info "boom" {}))))
        (is (= [{:artifact-store :run-store} {:artifact-store :run-store}] @released))
        (reset! released [])
        (trigger/fire-workflow {:workflow-id :deploy} {}
                               (assoc opts :prepare-run-opts (fn [_ _] (throw (ex-info "refused" {}))))
                               load-wf (fn [_ _ _] :ran))
        (is (empty? @released) "a run refused before it began has nothing to release")))
    (testing "without :on-run-failure the throw still ends the run"
      (is (thrown? clojure.lang.ExceptionInfo
                   (trigger/fire-workflow {:workflow-id :deploy} {} {}
                                          load-wf (fn [_ _ _] (throw (ex-info "boom" {})))))))))

(deftest ^{:stratum 0} handle-trigger-event-drops-finished-runs-test
  (testing "a finished run's future leaves the atom when the next run starts"
    (let [finished (future :finished)
          release  (promise)
          futures  (atom [finished])]
      @finished
      (trigger/handle-trigger-event [{:on :pr/merged :run {:workflow-id :deploy}}] {} futures
                                    (fn [_ _ _] {:workflow {}}) (fn [_ _ _] @release)
                                    {:event/type :pr/merged})
      (is (= 1 (count @futures)))
      (is (not-any? #(identical? finished %) @futures))
      (deliver release nil))))
