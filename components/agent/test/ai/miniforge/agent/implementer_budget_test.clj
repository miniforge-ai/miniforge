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
(ns ai.miniforge.agent.implementer-budget-test
  "The implementer's prompt is budgeted against the model's window (N12
   §5): implementer.edn's reserve and inline cap, the shed path's file
   list, the error for a prompt that does not fit, and an invoke that
   sheds or bails before any model call."
  (:require
   [ai.miniforge.agent.context-budget :as context-budget]
   [ai.miniforge.agent.core :as core]
   [ai.miniforge.agent.implementer :as implementer]
   [ai.miniforge.agent.implementer.budget :as sut]
   [ai.miniforge.agent.implementer.prompt :as impl-prompt]
   [ai.miniforge.agent.messages :as msg]
   [ai.miniforge.agent.model :as model]
   [ai.miniforge.llm.interface :as llm]
   [ai.miniforge.repo-index.interface :as repo-messages]
   [ai.miniforge.response.interface :as response]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private body
  "An existing file's body, which only an inlined prompt carries."
  "(defn body-marker-6c1f [] :inlined)")

(deftest ^{:stratum 0} test-implementer-edn-sets-the-reserve-and-a-half-window-cap
  (testing "given implementer.edn → a reserve of 50,000 and an inline cap of 0.5"
    (is (= {:reserve 50000 :max-inline-fraction 0.5} impl-prompt/implementer-window))))

(deftest ^{:stratum 0} test-a-prompt-that-cannot-fit-is-an-error-that-wrote-nothing
  (doseq [[shed? k] [[true :implementer/context-overflow-after-shed]
                     [false :implementer/context-overflow-nothing-to-shed]]]
    (testing (str "given an over-window budget, shed? " shed? " → the catalog's message and the overflow facts")
      (let [result (sut/overflow-error {:shed? shed? :est-final 900 :window 200})]
        (is (response/error? result))
        (is (= (msg/t k) (get-in result [:error :message])))
        (is (= {:context-overflow true :estimated-tokens 900 :context-window 200
                :implementer/wrote-nothing? true}
               (get-in result [:error :data])))))))

(defn- ^{:stratum 0} budget
  "`sut/assemble-within-budget` for `task-input` with a window of 200
   tokens (so implementer.edn's reserve is clamped to half of it, an
   effective window of 100, and an inline cap of 50) and
   `estimate-fn` as the size estimate."
  [task-input estimate-fn]
  (with-redefs [llm/context-window-for-model-id (fn [_] 200)
                llm/prompt-size-telemetry estimate-fn]
    (sut/assemble-within-budget (impl-prompt/task->text task-input) task-input "system" "a-model")))

(defn- ^{:stratum 0} invoke!
  "Invoke the implementer on `task-input`, whose client sends \"a-model\",
   the one model with a window (200 tokens), with
   `estimate-fn` as the size estimate. Returns [result calls events]: the
   prompts `invoke-with-llm` was given and the roles of the prompt-size
   events published."
  [task-input estimate-fn]
  (let [calls (atom [])
        events (atom [])]
    (with-redefs [model/resolve-llm-client-for-role (fn [_role client] client)
                  llm/client-model (constantly "a-model")
                  llm/context-window-for-model-id (fn [model-id] (when (= "a-model" model-id) 200))
                  llm/prompt-size-telemetry estimate-fn
                  context-budget/emit-prompt-size! (fn [_ctx role _budget] (swap! events conj role))
                  implementer/invoke-with-llm (fn [_client user-prompt & _]
                                                (swap! calls conj user-prompt)
                                                (response/success {:code/files []} {}))]
      [(core/invoke (implementer/create-implementer {:llm-backend ::client}) {} task-input)
       @calls
       @events])))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private input
  "A task with one existing file."
  {:task/description "Rename foo to bar"
   :task/existing-files [{:path "src/foo.clj" :content body}]})

(defn- ^{:stratum 1} estimate
  "A size estimate of `full` tokens for a prompt with the file's body
   inlined and `shed` for one without it."
  [full shed]
  (fn [_system user]
    {:estimated-input-tokens (if (str/includes? user body) full shed)}))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-the-shed-section-lists-files-without-their-bodies
  (testing "given existing files → the section heading and each path, with no body"
    (let [section (impl-prompt/format-existing-files-shed (:task/existing-files input))]
      (is (str/starts-with? section (str "\n\n## " (repo-messages/t :prompt/existing-files-section-title))))
      (is (str/includes? section "src/foo.clj"))
      (is (str/includes? section context-budget/manifest-header))
      (is (not (str/includes? section body)))))
  (testing "given no files → no section"
    (is (nil? (impl-prompt/format-existing-files-shed [])))))

(deftest ^{:stratum 2} test-the-prompt-keeps-bodies-sheds-them-or-is-over
  (testing "given a prompt under the inline cap → the bodies stay inlined"
    (let [r (budget input (estimate 40 10))]
      (is (false? (:shed? r)))
      (is (false? (:over-after-shed? r)))
      (is (str/includes? (:user-prompt r) body))))
  (testing "given a prompt over the cap whose manifest fits → the bodies shed to the manifest"
    (let [r (budget input (estimate 80 30))]
      (is (true? (:shed? r)))
      (is (false? (:over-after-shed? r)))
      (is (not (str/includes? (:user-prompt r) body)))
      (is (str/includes? (:user-prompt r) "src/foo.clj"))
      (is (= {:reserve 50000 :reserve-clamped? true :effective-window 100 :inline-cap 50 :file-count 1}
             (select-keys r [:reserve :reserve-clamped? :effective-window :inline-cap :file-count])))))
  (testing "given a prompt still over the window after the shed → over"
    (is (true? (:over-after-shed? (budget input (estimate 300 150))))))
  (testing "given no files and a prompt over the window → over, with nothing shed"
    (let [r (budget (dissoc input :task/existing-files) (constantly {:estimated-input-tokens 150}))]
      (is (false? (:shed? r)))
      (is (true? (:over-after-shed? r)))))
  (testing "given a model with no known window → the full prompt, never over"
    (with-redefs [llm/context-window-for-model-id (constantly nil)]
      (let [r (sut/assemble-within-budget "task" input "system" nil)]
        (is (false? (:over-after-shed? r)))
        (is (str/includes? (:user-prompt r) body))))))

(deftest ^{:stratum 2} test-an-invoke-sheds-or-bails-before-the-model-call
  (testing "given a prompt over the inline cap whose manifest fits → the model gets the shed prompt"
    (let [[_ calls events] (invoke! input (estimate 80 30))]
      (is (= 1 (count calls)))
      (is (not (str/includes? (first calls) body)))
      (is (= [:implementer] events))))
  (testing "given a prompt over the window even after the shed → no model call, the overflow error"
    (let [[result calls events] (invoke! input (estimate 300 150))]
      (is (empty? calls))
      (is (= (msg/t :implementer/context-overflow-after-shed) (get-in result [:error :message])))
      (is (true? (get-in result [:error :data :implementer/wrote-nothing?])))
      (is (= [:implementer] events)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
