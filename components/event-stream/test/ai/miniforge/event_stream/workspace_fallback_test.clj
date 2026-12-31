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
(ns ai.miniforge.event-stream.workspace-fallback-test
  "The :workspace/fallback event: a worktree not made at its base."
  (:require
   [ai.miniforge.event-stream.event-type-registry :as registry]
   [ai.miniforge.event-stream.interface :as es]
   [ai.miniforge.event-stream.messages :as messages]
   [ai.miniforge.event-stream.schema :as schema]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} fallback
  {:kind :detached-head :base-ref "develop" :reason "fatal: invalid reference: develop"})

(deftest ^{:stratum 0} the-workspace-fallback-event-is-registered-and-public-test
  (let [entry (some #(when (= "workspace-fallback" (:constructor %)) %)
                    registry/event-type-registry)]
    (is (= :workspace/fallback (:event-type entry)))
    (is (= "workspace/fallback" (:json-string entry))))
  (testing "public, so an audit log carries it"
    (is (= :public (schema/event-privacy :workspace/fallback)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} the-workspace-fallback-event-names-the-worktree-and-its-base-test
  (let [stream (es/create-event-stream {:sinks []})
        run-id (random-uuid)
        event  (es/workspace-fallback stream run-id "task-1234" fallback)]
    (is (= :workspace/fallback (:event/type event)))
    (is (= run-id (:workflow/id event)))
    (is (= "task-1234" (:workspace/environment-id event)))
    (is (= fallback (:workspace/fallback event)))
    (testing "its message is the catalog's, naming the worktree and the base"
      (is (= (messages/t :workspace/fallback {:environment "task-1234" :base-ref "develop"})
             (:message event)))
      (is (.contains ^String (:message event) "develop")))))
