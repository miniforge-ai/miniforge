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
(ns ai.miniforge.workflow.observe-phase-pr-numbers-test
  "enter-observe scopes the PR monitor to the run's own PR numbers. The
   monitor and gh are stubbed: nothing here reaches the network."
  (:require
   [ai.miniforge.pr-lifecycle.interface :as pr-lifecycle]
   [ai.miniforge.workflow.observe-phase :as sut]
   [ai.miniforge.workflow.observe-phase.config :as observe-config]
   [ai.miniforge.workflow.observe-phase.worklist :as worklist]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private stub-self-author
  "Stub self-author returned by the resolve-monitor-config stub.
   Must be non-blank so enter-observe proceeds past the blank-author guard."
  "test-bot")

(def ^{:stratum 0} ^:private deref-timeout-ms
  "Upper bound for deref calls on the monitor future in async tests.
   The stub loop-fn returns nil immediately, so this headroom is generous."
  2000)

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private stub-monitor-config
  "Minimal monitor config returned by the resolve-monitor-config stub.
   :pr-numbers will be assoc'd in by enter-observe before create-pr-monitor
   is called; this map only needs to pass the :self-author check."
  {:self-author stub-self-author})

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} enter-observe-passes-pr-numbers-in-monitor-config-test
  (testing "monitor config holds :pr-numbers equal to the run's PR numbers"
    (testing "from the :pr/number, :pr-number and :pr/id shapes; an info with no number adds nothing"
      (let [captured-config (atom nil)
            pr-infos        [{:pr/number 42 :pr/url "https://github.com/o/r/pull/42"}
                             {:pr-number 43 :pr/url "https://github.com/o/r/pull/43"}
                             {:pr/id     44 :pr/url "https://github.com/o/r/pull/44"}
                             {:pr/url "https://github.com/o/r/pull/45"}]
            ctx             {:execution/dag-pr-infos pr-infos}]
        (with-redefs [observe-config/resolve-monitor-config
                      (fn [& _] stub-monitor-config)

                      pr-lifecycle/create-pr-monitor
                      (fn [cfg]
                        (reset! captured-config cfg)
                        ::mock-monitor)

                      pr-lifecycle/run-pr-monitor-loop
                      (fn [& _] nil)

                      worklist/try-persist-worklist!
                      (fn [& _] nil)]
          (let [result         (sut/enter-observe ctx)
                monitor-future (:execution/pr-monitor-future result)]
            (when monitor-future
              (deref monitor-future deref-timeout-ms :timeout))
            (is (some? @captured-config)
                "create-pr-monitor must be called with the monitor config")
            (is (= #{42 43 44} (:pr-numbers @captured-config))
                ":pr-numbers in the config must equal the integers extracted from all three key shapes")
            (is (= 3 (get-in result [:phase :result :output :observe/prs-monitored]))
                "the PR info with no number is not counted as monitored")))))))

(deftest ^{:stratum 2} enter-observe-skips-when-no-pr-numbers-test
  (testing "skips without starting the monitor when all pr-infos have no extractable number"
    (let [monitor-created? (atom false)
          loop-called?     (atom false)
          ;; pr-infos that carry a URL but no :pr/number, :pr-number, or :pr/id
          pr-infos         [{:pr/url "https://github.com/o/r/pull/42"}]
          ctx              {:execution/dag-pr-infos pr-infos}]
      (with-redefs [observe-config/resolve-monitor-config
                    (fn [& _] stub-monitor-config)

                    pr-lifecycle/create-pr-monitor
                    (fn [_]
                      (reset! monitor-created? true)
                      ::mock-monitor)

                    pr-lifecycle/run-pr-monitor-loop
                    (fn [& _]
                      (reset! loop-called? true)
                      nil)]
        (let [result (sut/enter-observe ctx)]
          (is (not @monitor-created?)
              "create-pr-monitor must not be called when no PR numbers can be extracted")
          (is (not @loop-called?)
              "run-pr-monitor-loop must not be called when no PR numbers can be extracted")
          (is (nil? (:execution/pr-monitor-future result))
              "no monitor future should be attached to ctx on a skip")
          (is (= :completed (get-in result [:phase :status]))
              "phase must complete (not fail) on a no-numbers skip")
          (is (= :skipped (get-in result [:phase :result :output :observe/status]))
              "observe/status must be :skipped in the phase result"))))))
