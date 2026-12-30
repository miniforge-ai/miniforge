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
(ns ai.miniforge.agent.implementer-task-sections-test
  "task-sections is the one predicate list behind both prompt rendering
   and the :implementer/prompt-sections telemetry — so the log can only
   claim what task->text actually rendered."
  (:require [clojure.edn :as edn]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [ai.miniforge.agent.implementer.prompt :as impl-prompt]
            [ai.miniforge.agent.implementer.repair-history :as history]
            [ai.miniforge.agent.reviewer.scope :as review-scope]
            [ai.miniforge.repo-index.interface :as messages]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} gate-denial
  "One gate's denial in the :task/gate-failures shape."
  [message]
  [{:gate :g :errors [{:message message}]}])

(def ^{:stratum 0} earlier-header
  "The earlier-denials section header, read from the catalog the prompt uses."
  (messages/t :prompt/earlier-gate-failures-header))

(def ^{:stratum 0} owned-path
  "A path the plan gives a DAG task."
  "docs/architecture/adr-n5.md")

(def ^{:stratum 0} line-break-path
  "A path holding a line break, which a bullet cannot show as written."
  "docs/a\nb.md")

(def ^{:stratum 0} escaped-line-break-path
  "A path whose characters spell `line-break-path`'s EDN literal: a quote,
   a backslash and an n where that path has its line break."
  "\"docs/a\\nb.md\"")

(def ^{:stratum 0} criteria
  "A DAG task's acceptance criteria, in the plan's order."
  ["The ADR exists at its planned path" "Option C is chosen"])

(defn ^{:stratum 0} dag-task
  "A DAG task's implementer task with FILES and CRITERIA, and a description
   and plan whose text marks where each renders."
  [files criteria]
  {:task/description "DESCRIPTION"
   :task/files-in-scope files
   :task/acceptance-criteria criteria
   :task/plan "PLAN"})

(deftest ^{:stratum 0} admit-history-only-with-headroom
  (is (history/fits? "system" "short" "codellama-34b"))
  (is (not (history/fits? "system" "short" nil)))
  (is (not (history/fits? (apply str (repeat 300000 "x")) "short" "codellama-34b"))))

(deftest ^{:stratum 0} bounded-recall-is-evidence
  (let [row {:position 1 :phase :verify :outcome :denied :reported 1
             :unassessed 1 :rules ["std/named-constants@58"]}
        task {:task/description "task" :task/repair-history [row]}
        text (impl-prompt/task->text task)]
    (is (= [:task/repair-history] (impl-prompt/task-sections task)))
    (is (str/includes? text "No authority"))
    (is (str/includes? text "std/named-constants@58"))
    (is (< (count text) 512))
    (doseq [rows [[(assoc row :rules ["std/name\nretry"])]
                  [(assoc row :phase :release)] (vec (repeat 4 row))]]
      (let [bad (assoc task :task/repair-history rows)]
        (is (empty? (impl-prompt/task-sections bad)))
        (is (= (impl-prompt/task->text {:task/description "task"})
               (impl-prompt/task->text bad)))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} task-sections-mirror-what-renders-test
  (testing "an EMPTY :task/gate-failures is neither rendered nor claimed"
    (let [task {:task/description "x" :task/gate-failures []}]
      (is (= [] (impl-prompt/task-sections task)))
      (is (not (str/includes? (impl-prompt/task->text task) "Gate denial")))))
  (testing "a non-empty denial is both rendered and claimed, in render order"
    (let [task {:task/description "x"
                :task/verify-failures {:test-results {:fail-count 1}}
                :task/gate-failures (gate-denial "m")}]
      (is (= [:task/gate-failures :task/verify-failures]
             (impl-prompt/task-sections task)))
      (is (str/includes? (impl-prompt/task->text task) "Gate denial"))))
  (testing "given latest and earlier denials → both claimed; earlier renders
            under its own header after the latest"
    (let [task {:task/description "x"
                :task/gate-failures (gate-denial "LATEST-DENIAL")
                :task/earlier-gate-failures (gate-denial "EARLIER-DENIAL")}
          text (impl-prompt/task->text task)]
      (is (= [:task/gate-failures :task/earlier-gate-failures]
             (impl-prompt/task-sections task)))
      (is (< (str/index-of text "LATEST-DENIAL")
             (str/index-of text earlier-header)
             (str/index-of text "EARLIER-DENIAL")))))
  (testing "given an EMPTY :task/earlier-gate-failures → neither rendered nor claimed"
    (let [task {:task/description "x" :task/earlier-gate-failures []}]
      (is (= [] (impl-prompt/task-sections task)))
      (is (not (str/includes? (impl-prompt/task->text task) earlier-header)))))
  (testing "given gate warnings → claimed and rendered under their own header,
            after the denials, each under its gate with its files and lines"
    (let [warnings-header (messages/t :prompt/gate-warnings-header)
          task {:task/description "x"
                :task/gate-failures (gate-denial "LATEST-DENIAL")
                :task/gate-warnings [{:gate :stale-references
                                      :warnings [{:message "WARNED"
                                                  :files ["src/b.clj"]
                                                  :hits [{:file "src/b.clj" :line 3 :text "(:a/key m)"}]}]}]}
          text (impl-prompt/task->text task)]
      (is (= [:task/gate-failures :task/gate-warnings] (impl-prompt/task-sections task)))
      (is (< (str/index-of text "LATEST-DENIAL")
             (str/index-of text warnings-header)
             (str/index-of text "- [stale-references] WARNED")))
      (is (str/includes? text "  - src/b.clj:3: (:a/key m)"))))
  (testing "given an EMPTY :task/gate-warnings → neither rendered nor claimed"
    (let [task {:task/description "x" :task/gate-warnings []}]
      (is (= [] (impl-prompt/task-sections task)))
      (is (not (str/includes? (impl-prompt/task->text task)
                              (messages/t :prompt/gate-warnings-header)))))))

(deftest ^{:stratum 1} a-dag-task's-files-and-criteria-render-after-its-description-test
  (let [files-header    (messages/t :prompt/task-files-header)
        criteria-header (messages/t :prompt/acceptance-criteria-header)]
    (testing "given files and criteria → bulleted sections, after the
              description and before the plan"
      (let [text (impl-prompt/task->text (dag-task [owned-path] criteria))]
        (is (str/includes? text (str "- " (pr-str owned-path))))
        (is (< (str/index-of text "DESCRIPTION")
               (str/index-of text files-header)
               (str/index-of text criteria-header)
               (str/index-of text (str "- " (first criteria)))
               (str/index-of text (str "- " (second criteria)))
               (str/index-of text "PLAN")))))
    (testing "given a multi-line criterion, split by LF, CRLF or a bare CR →
              its later lines are indented under its one bullet"
      (doseq [line-end ["\n" "\r\n" "\r"]]
        (let [text (impl-prompt/task->text
                    (dag-task [owned-path] [(str "Option C is chosen" line-end "with SSE for streaming")]))]
          (is (str/includes? text "- Option C is chosen\n  with SSE for streaming")
              (pr-str line-end)))))
    (testing "given a path with a line break and a path spelling that break's
              escape → two different one-line bullets, each reading back as
              its own path"
      (let [paths [line-break-path escaped-line-break-path]
            text (impl-prompt/task->text (dag-task paths criteria))
            bullets (map #(str "- " (pr-str %)) paths)]
        (is (= escaped-line-break-path (pr-str line-break-path)))
        (is (apply distinct? bullets))
        (doseq [bullet bullets]
          (is (str/includes? text (str bullet "\n"))))
        (is (= paths (map #(edn/read-string (subs % 2)) bullets)))))
    (testing "given criteria and no paths → the criteria section renders and
              the paths section does not"
      (let [text (impl-prompt/task->text (dag-task nil criteria))]
        (is (str/includes? text criteria-header))
        (is (str/includes? text (str "- " (first criteria))))
        (is (not (str/includes? text files-header)))))
    (testing "given a criterion with a leading or trailing newline → trimmed:
              no empty bullet, no blank line inside the section"
      (let [text (impl-prompt/task->text
                  (dag-task [owned-path] (map #(str "\n" % "\n") criteria)))]
        (is (str/includes? text (str "- " (first criteria) "\n- " (second criteria))))
        (is (not (re-find #"(?m)^- *$" text)))))
    (testing "given padded, blank, nil and repeated paths → the paths listed
              are exactly the ones review scopes to"
      (let [paths [(str "  " owned-path " ") nil "" owned-path "docs/other.md"]
            text (impl-prompt/task->text (dag-task paths nil))
            section (subs text (str/index-of text files-header) (str/index-of text "PLAN"))
            listed (->> (str/split-lines section)
                        (filter #(str/starts-with? % "- "))
                        (map #(edn/read-string (subs % 2))))]
        (is (= (review-scope/effective-review-scope {:task/files-in-scope paths})
               listed))))
    (testing "given a lone-string criterion → one bullet"
      (let [text (impl-prompt/task->text (dag-task [owned-path] (first criteria)))]
        (is (str/includes? text (str "- " (first criteria))))))
    (testing "given paths and criteria but no description or other section →
              the whole-map fallback, which keeps the task's other keys"
      (let [task (-> (dag-task [owned-path] criteria)
                     (dissoc :task/description :task/plan)
                     (assoc :task/title "TITLE"))]
        (is (= (pr-str task) (impl-prompt/task->text task)))))
    (testing "given paths and criteria with a plan or review feedback but no
              description → both sections render, before that section"
      (doseq [[k marker] [[:task/plan "PLAN"] [:task/review-feedback "FEEDBACK"]]]
        (let [text (impl-prompt/task->text
                    (-> (dag-task [owned-path] criteria)
                        (dissoc :task/description :task/plan)
                        (assoc k marker)))
              [files-at criteria-at marker-at]
              (map #(str/index-of text %) [files-header criteria-header marker])]
          (is (and files-at criteria-at marker-at (< files-at criteria-at marker-at))
              (str k)))))
    (testing "given only nil or blank entries, or scalars a hand-written plan
              may hold → no section, and no throw"
      (doseq [task [(dag-task [nil " "] [nil ""]) (dag-task :all 3)]]
        (let [text (impl-prompt/task->text task)]
          (is (not (str/includes? text files-header)))
          (is (not (str/includes? text criteria-header))))))
    (testing "given no files and no criteria, nil or empty → no section, and
              task-sections claims neither (they define the task; they are
              not evidence)"
      (doseq [task [(dag-task nil nil) (dag-task [] [])]]
        (let [text (impl-prompt/task->text task)]
          (is (not (str/includes? text files-header)))
          (is (not (str/includes? text criteria-header)))
          (is (= [] (impl-prompt/task-sections task))))))))
