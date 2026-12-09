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
(ns ai.miniforge.web-dashboard.views.workflows-test
  (:require
   [ai.miniforge.web-dashboard.views.workflows :as sut]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} render-str
  [form]
  (str form))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} workflow-detail-panel-renders-dependency-issues
  (testing "workflow panel shows dependency attribution and dependency section"
    (let [workflow {:id "wf-1"
                    :status :failed
                    :phase :plan
                    :progress 35
                    :dependency-issues [{:dependency/id :anthropic
                                         :dependency/vendor :anthropic
                                         :dependency/kind :provider
                                         :dependency/status :unavailable
                                         :dependency/class :outage
                                         :dependency/retryability :retryable
                                         :dependency/message "Dependency anthropic unavailable"}]
                    :failure-attribution {:dependency/id :anthropic
                                          :dependency/vendor :anthropic
                                          :dependency/kind :provider
                                          :dependency/status :unavailable}}
          result (render-str (sut/workflow-detail-panel workflow []))]
      (is (str/includes? result "Dependency Health"))
      (is (str/includes? result "Anthropic"))
      (is (str/includes? result "Unavailable"))
      (is (str/includes? result "Provider"))
      (is (str/includes? result "Dependency anthropic unavailable")))))

(deftest ^{:stratum 1} workflow-list-fragment-renders-dependency-issue-count
  (testing "workflow cards show dependency issue count badge"
    (let [workflows [{:id "wf-2"
                      :name "Dependency Count"
                      :status :running
                      :phase :implement
                      :progress 50
                      :started-at nil
                      :dependency-severity :warning
                      :dependency-issues [{:dependency/id :anthropic
                                           :dependency/status :degraded}]}]
          result (render-str (sut/workflow-list-fragment workflows))]
      (is (str/includes? result "1 dependency issue(s)")))))

(deftest ^{:stratum 1} workflow-list-fragment-normalizes-dependency-severity
  (testing "valid keyword severities are preserved"
    (let [workflow {:id "wf-severity"
                    :name "Severity"
                    :status :running
                    :dependency-severity :error
                    :dependency-issues [{}]}
          result (render-str (sut/workflow-list-fragment [workflow]))]
      (is (str/includes? result "badge-error"))))
  (testing "absent and malformed severities use the warning badge"
    (let [workflow {:id "wf-severity"
                    :name "Severity"
                    :status :running
                    :dependency-issues [{}]}
          result (render-str (sut/workflow-list-fragment [workflow]))]
      (is (str/includes? result "badge-warning")))
    (doseq [severity [nil false "error" 42 []]
            :let [workflow {:id "wf-severity"
                            :name "Severity"
                            :status :running
                            :dependency-severity severity
                            :dependency-issues [{}]}
                  result (render-str (sut/workflow-list-fragment [workflow]))]]
      (is (str/includes? result "badge-warning")
          (str "normalized " (pr-str severity))))))

(deftest ^{:stratum 1} workflow-list-fragment-empty-state-is-text-only
  (let [result (render-str (sut/workflow-list-fragment []))]
    (testing "empty list explains how to start a run"
      (is (str/includes? result "No Workflows Yet"))
      (is (str/includes? result "miniforge workflow run")))
    (testing "no emoji icon above the heading"
      (is (not (str/includes? result "⚙")))
      (is (not (str/includes? result "empty-icon"))))))
