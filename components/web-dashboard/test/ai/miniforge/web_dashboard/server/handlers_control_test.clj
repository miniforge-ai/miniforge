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
(ns ai.miniforge.web-dashboard.server.handlers-control-test
  "The console's run controls now write governed intervention requests
   (Phase D D-4). These tests pin the command → intervention-verb
   mapping, the rejection of anything outside it, and that a failed
   write never reports success."
  (:require
   [cheshire.core :as json]
   [ai.miniforge.event-stream.interface :as event-stream]
   [ai.miniforge.pr-train.interface :as pr-train]
   [ai.miniforge.web-dashboard.control-identity :as control-identity]
   [ai.miniforge.web-dashboard.server.handlers :as sut]
   [ai.miniforge.web-dashboard.server.handlers.support :as support]
   [ai.miniforge.web-dashboard.state.core :as state-core]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

;; Helpers
(defn- ^{:stratum 0} fresh-state [] (state-core/create-state {}))

(defn- ^{:stratum 0} command-body [command] (json/generate-string {:command command}))

(defn- ^{:stratum 0} response-body [response] (json/parse-string (:body response) true))

;; Command vocabulary
(deftest ^{:stratum 0} console-controls-map-to-intervention-verbs
  (testing "pause/resume/cancel are the three verbs the console offers"
    (is (= {"pause" :pause "resume" :resume "cancel" :cancel}
           support/control-intervention-by-command))
    (testing "the legacy `stop` command name is gone with the .edn poller"
      (is (not (contains? support/control-intervention-by-command "stop"))))))

(deftest ^{:stratum 0} structured-action-ignores-a-body-supplied-requester
  (testing "build-control-action derives the requester server-side"
    (let [stream (event-stream/create-event-stream {:sinks []})
          state (control-identity/attach! (state-core/create-state {:event-stream stream}))
          action (support/build-control-action
                  {:action/type "cancel"
                   :action/requester {:principal "ceo@example.com" :role :admin}}
                  "wf-1" (:control/requester @state))
          requester (:action/requester action)]
      ;; whatever the body claimed, the recorded/authorized requester is
      ;; the surface's, so it cannot spoof the audit event or self-grant
      ;; a role to authorize-action.
      (is (not= "ceo@example.com" (:principal requester)))
      (is (= "dashboard" (:principal requester)))
      (is (uuid? (:listener-id requester)))
      (is (= :control (:capability requester)))
      (is (some #(= (:listener-id requester) (:listener/id %))
                (event-stream/list-listeners stream))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} train-action-reports-whether-the-train-changed
  (let [params {:train-id (str (random-uuid)) :action "pause"}]
    (testing "given no train manager → the response reports failure"
      (is (false? (:success (response-body
                             (sut/handle-api-train-action (atom {}) params))))))
    (testing "given a manager that has no such train → the response reports failure"
      (with-redefs [pr-train/pause-train (fn [& _] nil)]
        (is (false? (:success (response-body
                               (sut/handle-api-train-action
                                (atom {:pr-train-manager :mgr}) params)))))))
    (testing "given a manager that pauses the train → the response reports success"
      (with-redefs [pr-train/pause-train (fn [& _] {:train/paused? true})]
        (is (true? (:success (response-body
                              (sut/handle-api-train-action
                               (atom {:pr-train-manager :mgr}) params)))))))))

(deftest ^{:stratum 1} merge-next-reads-the-confirmed-pr-number
  (let [seen (atom ::not-called)]
    (with-redefs [pr-train/merge-next (fn [_ _ expected-pr]
                                        (reset! seen [:merged expected-pr])
                                        {:pr-number expected-pr})]
      (testing "given the page's pr-number → it reaches pr-train and the response reports success"
        (is (true? (:success (response-body
                              (sut/handle-api-train-action
                               (atom {:pr-train-manager :mgr})
                               {"train-id" (str (random-uuid)) "action" "merge-next" "pr-number" "12"})))))
        (is (= [:merged 12] @seen)))
      (testing "given no pr-number → the response reports failure"
        (reset! seen ::not-called)
        (is (false? (:success (response-body
                               (sut/handle-api-train-action
                                (atom {:pr-train-manager :mgr})
                                {:train-id (str (random-uuid)) :action "merge-next"})))))
        (is (= ::not-called @seen))))))

(deftest ^{:stratum 1} each-command-writes-its-intervention
  (doseq [[command expected-type] support/control-intervention-by-command]
    (testing command
      (let [requests (atom [])
            workflow-id (str (random-uuid))]
        (with-redefs [event-stream/request-intervention!
                      (fn [request]
                        (swap! requests conj request)
                        (assoc request :intervention/id (random-uuid)))]
          (let [response (sut/handle-api-workflow-command
                          (fresh-state) workflow-id (command-body command))
                request (first @requests)]
            (is (= 200 (:status response)))
            (is (= "requested" (:status (response-body response))))
            (is (= expected-type (:intervention/type request)))
            (is (= :workflow (:intervention/target-type request)))
            (is (= workflow-id (:intervention/target-id request)))
            (is (= :dashboard (:intervention/request-source request)))
            (is (= "dashboard" (:intervention/requested-by request)))))))))

(deftest ^{:stratum 1} a-body-supplied-requester-cannot-spoof-the-audit-identity
  (testing "the unauthenticated endpoint ignores any client-named principal"
    (let [requests (atom [])
          workflow-id (str (random-uuid))
          ;; The exact key the vulnerable `command-requester` read:
          ;; top-level `:action/requester` (namespaced), not nested
          ;; `:action → :requester`. JSON carries it as "action/requester".
          spoofed (json/generate-string
                   {:command "cancel"
                    :action/requester {:principal "ceo@example.com"
                                       :role :admin}})]
      (with-redefs [event-stream/request-intervention!
                    (fn [request]
                      (swap! requests conj request)
                      (assoc request :intervention/id (random-uuid)))]
        (let [response (sut/handle-api-workflow-command
                        (fresh-state) workflow-id spoofed)]
          (is (= 200 (:status response)))
          (is (= "dashboard" (:intervention/requested-by (first @requests)))
              "requested-by is server-derived, not the spoofed principal"))))))

(deftest ^{:stratum 1} unknown-commands-are-rejected-at-the-boundary
  (testing "an unrecognized command 4xxs instead of being written and dropped"
    (let [requests (atom [])]
      (with-redefs [event-stream/request-intervention!
                    (fn [request] (swap! requests conj request) request)]
        (let [response (sut/handle-api-workflow-command
                        (fresh-state) (str (random-uuid)) (command-body "stop"))]
          (is (<= 400 (:status response) 499))
          (is (empty? @requests)))))))

(deftest ^{:stratum 1} write-failure-is-reported-not-swallowed
  (testing "a throwing write yields an error response, never `requested`"
    (with-redefs [event-stream/request-intervention!
                  (fn [_request] (throw (ex-info "operator dir unwritable" {})))]
      (let [response (sut/handle-api-workflow-command
                      (fresh-state) (str (random-uuid)) (command-body "pause"))]
        (is (<= 500 (:status response) 599))
        (is (not= "requested" (:status (response-body response))))))))
