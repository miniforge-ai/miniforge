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
   list with the codex pin kept, the error for a prompt that does not fit,
   an invoke that sheds or bails before any model call, and a backend
   without context tools, which never sheds."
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

(def ^{:stratum 0} ^:private pin-body
  "The codex pin's body, which a shed prompt keeps inlined."
  "pin-marker-9d2e: landings")

(deftest ^{:stratum 0} test-implementer-edn-sets-the-reserve-and-a-half-window-cap
  (testing "given implementer.edn → a reserve of 50,000 and an inline cap of 0.5"
    (is (= {:reserve 50000 :max-inline-fraction 0.5} impl-prompt/implementer-window))))

(deftest ^{:stratum 0} test-a-prompt-that-cannot-fit-is-an-error-that-wrote-nothing
  (doseq [[shed? files k] [[true 1 :implementer/context-overflow-after-shed]
                           [false 1 :implementer/context-overflow-unshed]
                           [false 0 :implementer/context-overflow-nothing-to-shed]]]
    (testing (str "given an over-window budget, shed? " shed? " with " files
                  " files → the catalog's message and the overflow facts")
      (let [result (sut/overflow-error {:shed? shed? :file-count files :est-final 900 :window 200})]
        (is (response/error? result))
        (is (= (msg/t k) (get-in result [:error :message])))
        (is (= {:context-overflow true :estimated-tokens 900 :context-window 200
                :implementer/wrote-nothing? true}
               (get-in result [:error :data])))))))

(defn- ^{:stratum 0} budget
  "`sut/assemble-within-budget` for `task-input` with a window of 200
   tokens (so implementer.edn's reserve is clamped to half of it, an
   effective window of 100, and an inline cap of 50), `estimate-fn` as
   the size estimate, and context tools unless `context-tools?` is false."
  ([task-input estimate-fn] (budget task-input estimate-fn true))
  ([task-input estimate-fn context-tools?]
   (with-redefs [llm/context-window-for-model-id (fn [_] 200)
                 llm/prompt-size-telemetry estimate-fn]
     (sut/assemble-within-budget (impl-prompt/task->text task-input) task-input "system" "a-model"
                                 context-tools?))))

(defn- ^{:stratum 0} invoke!
  "Invoke the implementer on `task-input` with a `backend` client that
   sends \"a-model\", the one model with a window (200 tokens), and the
   extra `client-opts`, with `estimate-fn` as the size estimate. Returns
   [result calls events]: the prompts `invoke-with-llm` was given and the
   roles of the prompt-size events published."
  ([backend task-input estimate-fn] (invoke! backend task-input estimate-fn {}))
  ([backend task-input estimate-fn client-opts]
   (let [calls (atom [])
         events (atom [])]
     (with-redefs [model/resolve-llm-client-for-role (fn [_role client] client)
                   llm/context-window-for-model-id (fn [model-id] (when (= "a-model" model-id) 200))
                   llm/prompt-size-telemetry estimate-fn
                   context-budget/emit-prompt-size! (fn [_ctx role _budget] (swap! events conj role))
                   implementer/invoke-with-llm (fn [_client user-prompt & _]
                                                 (swap! calls conj user-prompt)
                                                 (response/success {:code/files []} {}))]
       [(core/invoke (implementer/create-implementer
                      {:llm-backend (llm/create-client (merge {:backend backend :model "a-model"} client-opts))})
                     {} task-input)
        @calls
        @events]))))

(deftest ^{:stratum 0} test-only-the-claude-and-codex-backends-have-context-tools
  (testing "given backends.edn → :claude and :codex clients have context tools, the others do not"
    (is (= #{:claude :codex}
           (set (filter #(llm/client-context-tools? (llm/create-client {:backend %}))
                        (keys llm/backends))))))
  (testing "given an isolated :claude or :codex client → no context tools"
    (doseq [backend [:claude :codex]]
      (is (false? (llm/client-context-tools? (llm/create-client {:backend backend :isolated? true}))))))
  (testing "given something that is not a client → no context tools"
    (is (false? (llm/client-context-tools? ::client)))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private input
  "A task with one existing file."
  {:task/description "Rename foo to bar"
   :task/existing-files [{:path "src/foo.clj" :content body}]})

(def ^{:stratum 1} ^:private pinned-input
  "`input` with the codex pin among its existing files."
  {:task/description "Rename foo to bar"
   :task/existing-files [{:path "src/foo.clj" :content body}
                         {:path ".miniforge/codex-pin.md" :content pin-body :keep-inline? true}]})

(defn- ^{:stratum 1} estimate
  "A size estimate of `full` tokens for a prompt with the file's body
   inlined and `shed` for one without it."
  [full shed]
  (fn [_system user]
    {:estimated-input-tokens (if (str/includes? user body) full shed)}))

(defn- ^{:stratum 1} pin-estimate
  "A size estimate of `full` tokens for a prompt with the file's body
   inlined, `with-pin` for a shed one that keeps the pin, and `manifest`
   for one with neither."
  [full with-pin manifest]
  (fn [_system user]
    {:estimated-input-tokens (cond (str/includes? user body) full
                                   (str/includes? user pin-body) with-pin
                                   :else manifest)}))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-the-shed-section-lists-files-without-their-bodies
  (testing "given existing files → the section heading and each path, with no body"
    (let [section (impl-prompt/format-existing-files-shed (:task/existing-files input))]
      (is (str/starts-with? section (str "\n\n## " (repo-messages/t :prompt/existing-files-section-title))))
      (is (str/includes? section "src/foo.clj"))
      (is (str/includes? section context-budget/manifest-header))
      (is (not (str/includes? section body)))))
  (testing "given the codex pin among the files → the pin's body inlined and the other files listed"
    (let [section (impl-prompt/format-existing-files-shed (:task/existing-files pinned-input))]
      (is (= 1 (count (re-seq #"\n## " section))))
      (is (str/includes? section pin-body))
      (is (str/includes? section "- src/foo.clj"))
      (is (not (str/includes? section body)))))
  (testing "given only the pin → the pin inlined and no file list"
    (let [section (impl-prompt/format-existing-files-shed [(peek (:task/existing-files pinned-input))])]
      (is (str/includes? section pin-body))
      (is (not (str/includes? section context-budget/manifest-header)))))
  (testing "given no files → no section"
    (is (nil? (impl-prompt/format-existing-files-shed [])))))

(deftest ^{:stratum 2} test-the-whole-map-fallback-leaves-file-bodies-out
  (testing "given a task with only a title and criteria, over the cap → a shed prompt with the title and no body"
    (let [task {:task/title "Rename foo" :task/acceptance-criteria ["bar exists"]
                :task/existing-files (:task/existing-files input)}
          r (budget task (estimate 80 30))]
      (is (true? (:shed? r)))
      (is (str/includes? (:user-prompt r) "Rename foo"))
      (is (not (str/includes? (:user-prompt r) body))))))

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
      (let [r (sut/assemble-within-budget "task" input "system" nil true)]
        (is (false? (:over-after-shed? r)))
        (is (str/includes? (:user-prompt r) body))))))

(deftest ^{:stratum 2} test-an-invoke-sheds-or-bails-before-the-model-call
  (testing "given a prompt over the inline cap whose manifest fits → the model gets the shed prompt"
    (let [[_ calls events] (invoke! :claude input (estimate 80 30))]
      (is (= 1 (count calls)))
      (is (not (str/includes? (first calls) body)))
      (is (= [:implementer] events))))
  (testing "given a prompt over the window even after the shed → no model call, the overflow error"
    (let [[result calls events] (invoke! :codex input (estimate 300 150))]
      (is (empty? calls))
      (is (= (msg/t :implementer/context-overflow-after-shed) (get-in result [:error :message])))
      (is (true? (get-in result [:error :data :implementer/wrote-nothing?])))
      (is (= [:implementer] events)))))

(deftest ^{:stratum 2} test-an-http-backend-gets-the-full-prompt-or-the-overflow-error
  (testing "given :anthropic-api and a prompt over the inline cap that fits the window → the full prompt, no manifest"
    (let [[_ calls] (invoke! :anthropic-api input (estimate 80 30))]
      (is (= 1 (count calls)))
      (is (str/includes? (first calls) body))
      (is (not (str/includes? (first calls) context-budget/manifest-header)))))
  (testing "given an isolated :codex client and a prompt over the inline cap that fits the window → the full prompt, no manifest"
    (let [[_ calls] (invoke! :codex input (estimate 80 30) {:isolated? true})]
      (is (= 1 (count calls)))
      (is (str/includes? (first calls) body))
      (is (not (str/includes? (first calls) context-budget/manifest-header)))))
  (testing "given :anthropic-api and a prompt past the window → no model call, the unshed overflow error"
    (let [[result calls] (invoke! :anthropic-api input (estimate 300 30))]
      (is (empty? calls))
      (is (= (msg/t :implementer/context-overflow-unshed) (get-in result [:error :message]))))))

(deftest ^{:stratum 2} test-the-shed-keeps-the-codex-pin-unless-it-alone-overflows
  (testing "given a prompt over the cap whose shed with the pin fits → the pin stays, the other body sheds"
    (let [r (budget pinned-input (pin-estimate 80 40 30))]
      (is (true? (:shed? r)))
      (is (false? (:over-after-shed? r)))
      (is (str/includes? (:user-prompt r) pin-body))
      (is (not (str/includes? (:user-prompt r) body)))
      (is (= 2 (:file-count r)))))
  (testing "given a shed with the pin still over the window → every body sheds, the pin's too"
    (let [r (budget pinned-input (pin-estimate 300 150 30))]
      (is (true? (:shed? r)))
      (is (false? (:over-after-shed? r)))
      (is (not (str/includes? (:user-prompt r) pin-body)))
      (is (str/includes? (:user-prompt r) ".miniforge/codex-pin.md"))
      (is (= 2 (:file-count r)))))
  (testing "given only the pin, over the cap but within the window → the full prompt, nothing shed"
    (let [r (budget (update pinned-input :task/existing-files #(subvec % 1)) (pin-estimate 300 80 30))]
      (is (false? (:shed? r)))
      (is (false? (:over-after-shed? r)))
      (is (str/includes? (:user-prompt r) pin-body)))))

(deftest ^{:stratum 2} test-a-manifest-past-the-window-gives-way-to-a-full-prompt-that-fits
  (testing "given a prompt over the cap that fits the window and a shed past it → the full prompt, not over"
    (let [r (budget input (estimate 80 150))]
      (is (false? (:shed? r)))
      (is (false? (:over-after-shed? r)))
      (is (str/includes? (:user-prompt r) body)))))

(deftest ^{:stratum 2} test-without-context-tools-nothing-sheds
  (testing "given no context tools and a prompt over the cap that fits the window → the full prompt"
    (let [r (budget input (estimate 80 30) false)]
      (is (false? (:shed? r)))
      (is (false? (:over-after-shed? r)))
      (is (str/includes? (:user-prompt r) body))
      (is (= 1 (:file-count r)))))
  (testing "given no context tools and a prompt past the window → over, with nothing shed"
    (let [r (budget pinned-input (pin-estimate 300 40 30) false)]
      (is (false? (:shed? r)))
      (is (true? (:over-after-shed? r))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
