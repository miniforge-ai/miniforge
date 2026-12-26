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
(ns ai.miniforge.agent.context-budget-roles-test
  "The pieces of N12 §5 budgeting the planner and reviewer share: the shed
   path's manifest, the :agent/prompt-size event, and the window settings
   their prompt EDN carries."
  (:require
   [ai.miniforge.agent.context-budget :as sut]
   [ai.miniforge.agent.messages :as msg]
   [ai.miniforge.agent.planner.prompt :as planner-prompt]
   [ai.miniforge.agent.reviewer.prompts :as reviewer-prompts]
   [ai.miniforge.event-stream.interface :as es]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private budget
  "An assemble-within-budget result that shed its files."
  {:est-full 9000 :window 16384 :reserve 0 :reserve-clamped? false
   :effective-window 16384 :inline-cap 8192 :shed? true :est-final 400 :file-count 2})

(deftest ^{:stratum 0} test-the-manifest-lists-each-file-with-its-action-and-size
  (testing "given files → the header, then a line per file"
    (is (= (str sut/manifest-header "\n"
                "- a.clj (10 lines)\n"
                "- b.clj (modify) (3 chars)\n"
                "- c.clj")
           (sut/format-manifest [{:path "a.clj" :lines 10 :content "x"}
                                 {:path "b.clj" :action :modify :content "abc"}
                                 {:path "c.clj"}]))))
  (testing "given no files → nil"
    (is (nil? (sut/format-manifest [])))))

(deftest ^{:stratum 0} test-the-window-config-is-checked-and-defaulted
  (testing "given both keys → their values"
    (is (= {:reserve 1000 :max-inline-fraction 0.25}
           (sut/window-config {:prompt/context-window-reserve-tokens 1000
                               :prompt/max-inline-window-fraction 0.25}))))
  (testing "given neither key → the defaults"
    (is (= {:reserve sut/default-reserve-tokens :max-inline-fraction sut/default-max-inline-fraction}
           (sut/window-config {:prompt/id :planner}))))
  (testing "given a negative reserve, a fraction above 1 or a fraction as text → it throws"
    (is (thrown? Exception (sut/window-config {:prompt/context-window-reserve-tokens -1})))
    (is (thrown? Exception (sut/window-config {:prompt/max-inline-window-fraction 1.5})))
    (is (thrown? Exception (sut/window-config {:prompt/max-inline-window-fraction "0.5"})))))

(deftest ^{:stratum 0} test-the-roles-read-their-shipped-window-settings
  (testing "given planner.edn → its reserve and its 0.5 inline cap"
    (is (= {:reserve 50000 :max-inline-fraction 0.5} planner-prompt/planner-window)))
  (testing "given reviewer.edn, which sets no inline cap → its reserve and 1.0"
    (is (= {:reserve 50000 :max-inline-fraction 1.0} reviewer-prompts/reviewer-window))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-the-prompt-size-event-names-the-role
  (testing "given a stream and a workflow id → one :agent/prompt-size event for the role"
    (let [stream (es/create-event-stream {:sinks []})
          wf-id (random-uuid)]
      (sut/emit-prompt-size! {:event-stream stream :workflow/id wf-id} :reviewer budget)
      (let [[event & more] (es/get-events stream {:event-type :agent/prompt-size})]
        (is (nil? more))
        (is (= :reviewer (:agent/id event)))
        (is (= (msg/t :context-budget/prompt-size-shed {:role "reviewer" :estimated 9000 :window 16384})
               (:message event)))
        (is (= [9000 8192 true 400 2]
               ((juxt :prompt/estimated-input-tokens :prompt/inline-cap :prompt/shed?
                      :prompt/estimated-after-shed :prompt/file-count) event))))))
  (testing "given no stream → nothing is published"
    (is (nil? (sut/emit-prompt-size! {:workflow/id (random-uuid)} :planner budget)))))

(deftest ^{:stratum 1} test-a-failing-sink-or-subscriber-does-not-fail-the-emitter
  (testing "given a sink and a subscriber that throw → the event is returned and recorded"
    (let [stream (es/create-event-stream {:sinks [(fn [_] (throw (ex-info "sink down" {})))]})
          wf-id (random-uuid)
          _ (es/subscribe! stream :failing (fn [_] (throw (ex-info "subscriber down" {}))))
          event (sut/emit-prompt-size! {:event-stream stream :workflow/id wf-id} :planner budget)]
      (is (= :planner (:agent/id event)))
      (is (= [(:event/id event)]
             (mapv :event/id (es/get-events stream {:event-type :agent/prompt-size})))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
