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
(ns ai.miniforge.agent.prompts-test
  (:require
   [ai.miniforge.agent.artifact-session.cli-config :as cli-config]
   [ai.miniforge.agent.prompts :as prompts]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} submit-mention
  "The word `submit` in any case, as text naming the removed submit tool
   spells it; `submission` does not match."
  #"(?i)\bsubmit\b")

(def ^{:stratum 0} mcp-tool-name
  "Claude's name for an MCP tool, `mcp__<server>__<tool>`, as the tool
   policy lists it."
  #"mcp__\w+__\w+")

(def ^{:stratum 0} per-task-test-split
  "Planner text asking for a :test task for every :implement task, which
   moves each task's tests out of the task that writes the code."
  #"(?i)for each :implement task, create|every :implement task should\s+have a corresponding :test task")

(def ^{:stratum 0} single-parent-rule
  "Planner text limiting a task to one dependency. The DAG runs a task
   with several dependencies from a merge of their branches, so the limit
   only makes the planner chain independent tasks."
  #"(?i)at most ONE entry|depend on exactly ONE upstream|dag-non-forest")

(def ^{:stratum 0} each-task-verified-alone
  "Planner text saying verify runs on each task by itself, with the tests
   of every component that depends on what it changed, and needs them all to
   pass, those that failed before the task included."
  #"Verify runs on each\s+task alone, with the tests of every component that depends on what it\s+changed, and all of them must pass\. That a task breaks nothing is not\s+enough")

(def ^{:stratum 0} merge-across-components
  "Planner text saying a task that leaves tests failing until a later task
   lands is merged with that task, whichever components the two change."
  #"would leave one of those tests failing until a later task lands is\s+merged with that later task, across component boundaries too")

(def ^{:stratum 0} name-only-task-merged
  "Planner text putting a change that only adds a name for one later task
   into that task. Without it the planner still gives a one-line export a
   task of its own, since the export by itself breaks no test."
  #"only add a name that one later task uses, such as an export\s+or a schema key in another component\. It is part of that later task")

(def ^{:stratum 0} one-task-heuristic
  "The heading of the heuristic that merges such tasks. The number is part
   of it: the prompt's split-per-component rules refer to it by number."
  #"\n7\. \*\*Work that only passes verify together = one task\.\*\*")

(def ^{:stratum 0} split-rule-exceptions
  "The two split-per-component rules, each naming heuristic 7 as its
   exception."
  [#"separate tasks per boundary, unless\s+heuristic 7 merges them"
   #"One component = one task, unless heuristic 7 merges them"])

(def ^{:stratum 0} example-plan-section
  "The planner prompt's worked example plan, from its heading to the note
   that follows it."
  #"(?s)### Example: Multi-Component Decomposition.*?\nNote: ")

(def ^{:stratum 0} exclusive-files-vector
  "A task's `:task/exclusive-files` vector in the example plan text; group 1
   holds its entries."
  #"(?s):task/exclusive-files \[(.*?)\]")

(def ^{:stratum 0} ex-info-form
  "The throw form the exceptions-as-data policy rule tells an agent not to
   reach for. A prompt that names it prescribes what that rule forbids."
  "ex-info")

(def ^{:stratum 0} policy-rules-heading
  "The heading of the policy-rule section the runtime appends to an agent's
   system prompt (`phase/format-behavior-addendum`)."
  "## Policy Rules \u2014 Required Behaviors")

(def ^{:stratum 0} policy-rules-precedence
  "Implementer text ranking an appended policy rule above its generic
   guidelines."
  #"Where an\s+entry and the Guidelines above disagree, the entry wins")

(def ^{:stratum 0} uncited-exemption-ban
  "Implementer text forbidding a claim in the source that a rule or
   policy does not apply unless a repository file grants it."
  #"unless a rule or a file in the repository grants that exemption;\s+then cite the file")

(def ^{:stratum 0} design-recap-stays-out
  "Implementer text keeping a design recap out of the source."
  #"leave that recap out of comments and docstrings")

(def ^{:stratum 0} needed-comments-stay-in
  "Implementer text keeping there required comments, reasons and
   invariants the code does not show, and caller duties."
  #"Keep in the\s+source a comment that a rule requires beside the code, a reason or an\s+invariant the code does not show, and what a caller must know or do")

(def ^{:stratum 0} uncited-exemption-blocks
  "Reviewer text making an uncited exemption claim a blocking issue."
  #"is a\s+blocking issue unless it cites a rule or a repository file that grants\s+the exemption")

(def ^{:stratum 0} warnings-never-block
  "Reviewer text saying that only blocking issues block a review."
  #"Only `:blocking` issues block\. Warnings and nits never do")

(def ^{:stratum 0} warnings-block-rule
  "Reviewer text letting several warnings justify :changes-requested."
  #"multiple warning")

(def ^{:stratum 0} blocker-overrides-approval
  "Reviewer text saying that an approval listing a blocking issue
   requests changes."
  #"An\s+`:approved` or `:conditionally-approved` decision that lists a `:blocking`\s+issue is treated as `:changes-requested`")

(def ^{:stratum 0} layer-placement-left-to-lint
  "Reviewer text leaving a def's layer to the :lint gate in a file its
   declared stratum-lint covers."
  #"In such a file, do not\s+raise a `:blocking` issue about which layer a def sits in")

(def ^{:stratum 0} lint-coverage-condition
  "Reviewer text making the exemption depend on a declared stratum-lint
   linter whose extensions cover the file."
  #"`:lint/linters` entry that runs it[\s\S]*whose `:extensions` include the file's extension")

(def ^{:stratum 0} uncovered-file-reviewed
  "Reviewer text keeping placement review in a file no such linter covers."
  #"In a Clojure file no such linter covers,\s+review layer placement against the repository's rules")

(def ^{:stratum 0} upward-call-still-blocks
  "Reviewer text keeping upward calls and the layer budget blocking."
  #"In any Clojure\s+file, still block on a def that calls a def in a higher layer of the\s+same file, and on a file with more than three layers")

(defn- ^{:stratum 0} fault-anomaly
  [f]
  (try+
    (f)
    (catch [:anomaly/category :anomalies/fault] m
      m)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} missing-prompt-resource-carries-invalid-config-marker
  (testing "load-prompt reports a missing classpath prompt as invalid config"
    (with-redefs [io/resource (constantly nil)]
      (let [anomaly (fault-anomaly #(prompts/load-prompt :missing-agent))]
        (is (= :anomalies/fault (:anomaly/category anomaly)))
        (is (= :invalid-config (:config/error anomaly)))
        (is (= :missing-agent (:agent-type anomaly)))
        (is (= "prompts/missing-agent.edn" (:resource-path anomaly)))))))

(deftest ^{:stratum 1} missing-prompt-data-resource-carries-invalid-config-marker
  (testing "load-prompt-data reports a missing classpath prompt as invalid config"
    (with-redefs [io/resource (constantly nil)]
      (let [anomaly (fault-anomaly #(prompts/load-prompt-data :missing-agent))]
        (is (= :anomalies/fault (:anomaly/category anomaly)))
        (is (= :invalid-config (:config/error anomaly)))
        (is (= :missing-agent (:agent-type anomaly)))
        (is (= "prompts/missing-agent.edn" (:resource-path anomaly)))))))

(deftest ^{:stratum 1} non-map-prompt-data-carries-invalid-config-marker
  (testing "load-prompt reports malformed prompt EDN without bypassing anomaly data"
    (let [prompt-file (java.io.File/createTempFile "miniforge-prompt" ".edn")]
      (.deleteOnExit prompt-file)
      (spit prompt-file "[]")
      (with-redefs [io/resource (constantly (.toURL (.toURI prompt-file)))]
        (let [anomaly (fault-anomaly #(prompts/load-prompt :malformed-agent))]
          (is (= :anomalies/fault (:anomaly/category anomaly)))
          (is (= :invalid-config (:config/error anomaly)))
          (is (= :malformed-agent (:agent-type anomaly)))
          (is (= "prompts/malformed-agent.edn" (:resource-path anomaly)))
          (is (= "class clojure.lang.PersistentVector"
                 (:prompt-data/type anomaly)))
          (is (nil? (:keys anomaly))))))))

(deftest ^{:stratum 1} implementer-prompt-names-only-tools-the-role-may-call
  (let [texts   (filter string? (vals (prompts/load-prompt-data :implementer)))
        allowed (cli-config/role-allowed-tools :implementer)]
    (testing "given the implementer prompt → no text names a submit tool"
      (doseq [text texts]
        (is (nil? (re-find submit-mention text)))))
    (testing "given an MCP tool the prompt names → the role's tool policy allows it"
      (doseq [tool (distinct (mapcat #(re-seq mcp-tool-name %) texts))]
        (is (contains? allowed tool)
            (str tool " is not in the implementer's tool policy"))))))

(deftest ^{:stratum 1} planner-prompt-keeps-tests-in-the-implementing-task
  (let [system  (:prompt/system (prompts/load-prompt-data :planner))
        example (re-find example-plan-section system)]
    (testing "given the planner prompt → it never asks for a :test task per :implement task"
      (is (nil? (re-find per-task-test-split system))))
    (testing "given the example plan → each :implement task's exclusive files include its test file"
      (let [implement-tasks (filter #(str/includes? % ":task/type :implement")
                                    (rest (str/split (str example) #"\{:task/id")))]
        (is (seq implement-tasks) "the example plan has :implement tasks")
        (doseq [task implement-tasks]
          (is (re-find #"_test\.clj" (str (second (re-find exclusive-files-vector task))))
              task))))))

(deftest ^{:stratum 1} test-planner-prompt-allows-several-dependencies
  (testing "given the planner prompt → it does not limit a task to one dependency"
    (is (nil? (re-find single-parent-rule
                       (:prompt/system (prompts/load-prompt-data :planner)))))))

(deftest ^{:stratum 1} test-planner-prompt-keeps-work-that-only-passes-verify-together
  (let [system (:prompt/system (prompts/load-prompt-data :planner))]
    (testing "given the planner prompt → it says each task is verified by itself"
      (is (re-find each-task-verified-alone system)))
    (testing "given the planner prompt → it merges tasks that only pass verify together, across components too"
      (is (re-find merge-across-components system))
      (is (re-find name-only-task-merged system)))
    (testing "given the planner prompt → both rules that split per component name that heuristic as their exception"
      (is (re-find one-task-heuristic system))
      (is (every? #(re-find % system) split-rule-exceptions)))))

(deftest ^{:stratum 1} test-prompts-defer-error-handling-to-the-policy-rules
  (testing "given the implementer and reviewer prompts → no text prescribes ex-info, which the exceptions-as-data policy rule forbids"
    (doseq [role [:implementer :reviewer]
            text (filter string? (vals (prompts/load-prompt-data role)))]
      (is (not (str/includes? text ex-info-form)) (str role))))
  (testing "given the implementer prompt → it names the appended policy-rule section and ranks it above its guidelines"
    (let [system (:prompt/system (prompts/load-prompt-data :implementer))]
      (is (str/includes? system policy-rules-heading))
      (is (re-find policy-rules-precedence system)))))

(deftest ^{:stratum 1} test-implementer-keeps-a-design-recap-out-of-the-source
  (testing "given the implementer prompt → a design recap stays out of comments and docstrings, and the notes a reader needs stay in"
    (let [system (:prompt/system (prompts/load-prompt-data :implementer))]
      (is (re-find design-recap-stays-out system))
      (is (re-find needed-comments-stay-in system)))))

(deftest ^{:stratum 1} test-prompts-require-a-source-for-any-exemption
  (testing "given the implementer prompt → it forbids claiming an exemption no repository file grants"
    (is (re-find uncited-exemption-ban
                 (:prompt/system (prompts/load-prompt-data :implementer)))))
  (testing "given the reviewer prompt → an uncited exemption claim is a blocking issue"
    (is (re-find uncited-exemption-blocks
                 (:prompt/system (prompts/load-prompt-data :reviewer))))))

(deftest ^{:stratum 1} test-reviewer-prompt-blocks-on-severity-alone
  (testing "given the reviewer prompt → only :blocking issues block, a :blocking issue blocks an approval, and no rule lets warnings block"
    (let [system (:prompt/system (prompts/load-prompt-data :reviewer))]
      (is (re-find warnings-never-block system))
      (is (re-find blocker-overrides-approval system))
      (is (nil? (re-find warnings-block-rule system))))))

(deftest ^{:stratum 1} test-reviewer-prompt-leaves-layer-placement-to-lint
  (testing "given the reviewer prompt → layer placement does not block in a file a declared stratum-lint covers, is reviewed elsewhere, and upward calls and the layer budget block everywhere"
    (let [system (:prompt/system (prompts/load-prompt-data :reviewer))]
      (is (re-find layer-placement-left-to-lint system))
      (is (re-find lint-coverage-condition system))
      (is (re-find uncovered-file-reviewed system))
      (is (re-find upward-call-still-blocks system)))))
