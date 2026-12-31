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

(def ^{:stratum 0} files-changed-template-heading
  "A `## Files Changed` heading line in a prompt's PR-description template."
  #"(?m)^\s*## Files Changed\s*$")

(def ^{:stratum 0} files-list-left-to-executor
  "Releaser text leaving the changed-files list to the release executor."
  #"Do not add a `## Files Changed` section: the release executor appends\s+the list of changed files from every code artifact")

(def ^{:stratum 0} first-example-pr-description
  "The PR description of a prompt's first release-artifact example."
  #"(?s):release/pr-description \"(.*?)\"\s*\n\s*:release/files-summary")

(def ^{:stratum 0} markdown-heading
  "A `## <heading>` line, capturing the heading text."
  #"(?m)^##\s+(.+?)\s*$")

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

(def ^{:stratum 0} producer-shape-for-inputs
  "Implementer text requiring the shape the producing code writes, found
   within the reads the Turn Budget allows."
  #"use the exact key, nesting and value shape that code writes\. Find it in\s+the 'Existing Files' section, or read it as one of the reads your Turn\s+Budget allows")

(def ^{:stratum 0} read-with-no-writer-blocks
  "Reviewer text making a read that nothing outside tests writes a blocking
   issue, for data the repository produces."
  #"If nothing outside tests writes it, or the writer\s+uses another key, nesting or shape, the new code never runs outside its\s+tests\. That is `:blocking` even when the tests pass")

(def ^{:stratum 0} outside-input-exempt
  "Reviewer text keeping input from outside the repository out of the check."
  #"Input from outside\s+the repository, such as user config or an external API, has no writer\s+here, so this check does not apply to it")

(def ^{:stratum 0} criterion-does-not-exempt-a-read
  "Reviewer text keeping the check when a criterion or plan asks for the read."
  #"An acceptance\s+criterion or plan that asks for the read does not change this: the\s+read meets it only once the writer exists too")

(def ^{:stratum 0} plan-names-the-writer
  "Planner text naming the writer of a value a criterion reads, or planning
   one when nothing writes it."
  #"find the code\s+outside tests that writes it with `context_grep` and name it in the\s+criterion\.[\s\S]+?If nothing writes it, the read never gets a\s+value outside its tests: add a task that writes it, and make the reading\s+task depend on it")

(def ^{:stratum 0} writer-runs-outside-tests
  "Planner and reviewer text following a writer that runs only on input
   nothing outside tests produces back to that input's producer."
  #"A writer counts\s+only when it runs outside tests: if it runs\s+only on an event or key\s+that nothing outside tests produces, search for\s+that producer the\s+same way\.")

(def ^{:stratum 0} default-keeps-the-read
  "Reviewer text refusing a fallback default as the fix for a read with no
   writer."
  #"A default such as `\(or \(:k m\) fallback\)` keeps the read:\s+the fix writes the value or removes the read\.")

(def ^{:stratum 0} second-copy-of-a-decision-blocks
  "The reviewer item on a second copy of a decision, matched whole: its
   trigger, the trace past the call, the hardcoded-set example, the
   blocking rule and the fix. Nothing follows the fix in the item: next
   comes a sibling item, a blank line and then a line indented less
   than the item's text, or the end of the prompt."
  #"\*\*A second copy of a decision\*\*: when the change decides something a\s+function in the repository already decides, such as whether a check\s+passed or which group a violation falls in, find that function with\s+`context_grep` and trace the change's answer back to that function's\s+own answer\. A call to the function is not enough: the code can read\s+another field of its result, or work the answer out again beside it\.\s+A copy, such as a hardcoded set of the actions that block, can\s+disagree with the original\. Name an input on which the two give\s+different answers: that is `:blocking`, because a caller then gets\s+two answers to one question\. The fix uses the function's own answer,\s+or derives both answers from one place\.(?=\n[ ]{0,3}- |\n(?:[ ]*\n)+(?:[ ]{0,4}\S|\z)|\z)")

(def ^{:stratum 0} uncalled-code-blocks
  "The reviewer item on new code that only tests call, matched whole: its
   trigger, the search for a caller, registrations as callers, the
   blocking rule, parameters as reads, and the exemption for a criterion
   about the new code alone."
  #"\*\*New code that nothing calls\*\*: when an acceptance criterion says\s+what the system does, such as that every agent invocation records\s+its stop reason, find the code outside tests that calls the new code\s+on that path: search for the new namespace or function with\s+`context_grep`\. A registration the system loads counts as a caller,\s+such as a `defmethod` of a multimethod it calls or an entry in a\s+registry file it reads\. If only tests reach the new code, the\s+criterion is not met, however well those tests pass: that is\s+`:blocking`\. Name the caller in the issue, or say that you found\s+none\. A function's parameters are reads too: if nothing outside tests\s+calls the function, nothing writes them\. A criterion about the new\s+code alone, such as what a function returns for an input, needs no\s+caller\.(?=\n[ ]{0,3}- )")

(def ^{:stratum 0} plan-names-the-caller
  "Planner text putting a criterion about what the system does in a task
   that changes the code on that path."
  #"When a criterion says what the system does, such as\s+that every agent invocation records its stop reason, put it in a task\s+that changes the code on that path, and name that code in the\s+criterion: new code that only tests call does not meet it\.")

(def ^{:stratum 0} suggestions-follow-the-rules
  "The reviewer guideline that a suggestion at any severity follows the
   rules the review applies, matched whole up to the next guideline."
  #"- Make every suggestion, at every severity, follow the rules you review\s+against\. A fix that a Policy Rule or another of your findings\s+forbids, such as a `throw` outside a process boundary, sends the change\s+back again\. When the plain fix breaks a rule, suggest the fix the rule\s+allows\.(?=\n- )")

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

(deftest ^{:stratum 1} test-prompts-trace-a-read-to-its-writer
  (testing "given the implementer prompt → it uses the shape the producing code writes, in the code and in test inputs"
    (is (re-find producer-shape-for-inputs
                 (:prompt/system (prompts/load-prompt-data :implementer)))))
  (testing "given the reviewer prompt → a read of repository data that nothing outside tests writes is a blocking issue, and outside input is exempt"
    (let [system (:prompt/system (prompts/load-prompt-data :reviewer))]
      (is (re-find read-with-no-writer-blocks system))
      (is (re-find outside-input-exempt system))))
  (testing "given the reviewer prompt → a criterion or plan that asks for the read does not exempt it"
    (is (re-find criterion-does-not-exempt-a-read
                 (:prompt/system (prompts/load-prompt-data :reviewer)))))
  (testing "given the planner prompt → a criterion that reads a value names its writer, or a task adds one"
    (is (re-find plan-names-the-writer
                 (:prompt/system (prompts/load-prompt-data :planner)))))
  (testing "given the planner and reviewer prompts → a writer fed only by input nothing produces is traced back to that input"
    (is (re-find writer-runs-outside-tests
                 (:prompt/system (prompts/load-prompt-data :planner))))
    (is (re-find writer-runs-outside-tests
                 (:prompt/system (prompts/load-prompt-data :reviewer)))))
  (testing "given the reviewer prompt → a fallback default does not fix a read with no writer"
    (is (re-find default-keeps-the-read
                 (:prompt/system (prompts/load-prompt-data :reviewer))))))

(deftest ^{:stratum 1} test-prompts-trace-new-code-to-its-caller
  (testing "given the reviewer prompt → a criterion about the system is not met by code only tests call, and the whole item is present"
    (is (re-find uncalled-code-blocks
                 (:prompt/system (prompts/load-prompt-data :reviewer)))))
  (testing "given the planner prompt → a criterion about the system goes to a task that changes the code on that path"
    (is (re-find plan-names-the-caller
                 (:prompt/system (prompts/load-prompt-data :planner))))))

(deftest ^{:stratum 1} test-reviewer-prompt-blocks-a-second-copy-of-a-decision
  (testing "given the reviewer prompt → the whole second-copy item is present: trigger, trace past the call, hardcoded-set example, blocking rule and fix"
    (is (re-find second-copy-of-a-decision-blocks
                 (:prompt/system (prompts/load-prompt-data :reviewer))))))

(deftest ^{:stratum 1} test-reviewer-prompt-suggestions-follow-the-rules
  (testing "given the reviewer prompt → every suggestion, warnings included, follows the rules the review applies"
    (is (re-find suggestions-follow-the-rules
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

(deftest ^{:stratum 1} test-releaser-prompt-leaves-the-files-list-to-the-executor
  (testing "given the releaser prompt → its PR-description template has no ## Files Changed section, and it says the executor appends the list"
    (let [system (:prompt/system (prompts/load-prompt-data :releaser))]
      (is (nil? (re-find files-changed-template-heading system)))
      (is (re-find files-list-left-to-executor system)))))

(deftest ^{:stratum 1} test-releaser-example-description-has-the-required-sections
  (testing "given the releaser prompt's output-format example → its PR description has Summary, Why and Test plan, in that order"
    (let [system (:prompt/system (prompts/load-prompt-data :releaser))]
      (is (= ["Summary" "Why" "Test plan"]
             (some->> (re-find first-example-pr-description system)
                      second
                      (re-seq markdown-heading)
                      (mapv second)))))))
