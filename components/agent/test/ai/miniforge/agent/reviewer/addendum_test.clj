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
(ns ai.miniforge.agent.reviewer.addendum-test
  (:require
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.agent.reviewer.addendum :as addendum]
   [ai.miniforge.agent.reviewer.window :as window]
   [ai.miniforge.llm.interface :as llm]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private base-system "BASE")

(def ^{:stratum 0} ^:private user-prompt "USER")

(def ^{:stratum 0} ^:private effective-window
  "Leaves room for 12 characters of addendum beside `base-system` and
   `user-prompt` under `char-count-estimate`."
  21)

(def ^{:stratum 0} ^:private base-only-window
  "Exactly the size of `base-system` plus `user-prompt`: nothing fits."
  8)

(def ^{:stratum 0} ^:private paragraphs
  "Three 4-character paragraphs: the first two share a chunk, the third
   gets its own."
  ["AAAA" "BBBB" "CCCC"])

(def ^{:stratum 0} ^:private oversized-paragraph
  "One paragraph longer than the 12 characters of room."
  (apply str (repeat 30 "x")))

(defn- ^{:stratum 0} char-count-estimate
  "Stand-in for `llm/prompt-size-telemetry`: one token per character."
  [system prompt]
  {:estimated-input-tokens (+ (count system) (count prompt))})

(defn- ^{:stratum 0} compiled-addendum
  "An addendum in the shape `load-and-filter-behaviors` compiles: each
   paragraph after a blank line."
  [paras]
  (apply str (map #(str "\n\n" %) paras)))

(defn- ^{:stratum 0} over-budget
  [window]
  {:over-after-shed? true :effective-window window})

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} session-systems
  [addendum-text prompt-budget]
  (with-redefs [llm/prompt-size-telemetry char-count-estimate]
    (addendum/review-session-systems base-system addendum-text user-prompt prompt-budget)))

(defn- ^{:stratum 1} all-fit?
  [systems]
  (with-redefs [llm/prompt-size-telemetry char-count-estimate]
    (every? #(window/fits-effective-window? % user-prompt effective-window) systems)))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-addendum-split-into-sessions-that-each-fit
  (testing "given a prompt within budget after shedding → one system with the whole addendum"
    (let [text (compiled-addendum paragraphs)]
      (is (= [(str base-system text)]
             (session-systems text {:over-after-shed? false})))))
  (testing "given an over-budget addendum → paragraphs packed into chunks that each fit"
    (let [systems (session-systems (compiled-addendum paragraphs) (over-budget effective-window))]
      (is (= 2 (count systems)))
      (is (all-fit? systems))
      (is (every? #(str/starts-with? % base-system) systems))
      (doseq [para paragraphs]
        (is (= 1 (count (filter #(str/includes? % para) systems))) para))))
  (testing "given one paragraph larger than the room → character chunks that each fit"
    (let [systems (session-systems (compiled-addendum [oversized-paragraph])
                                   (over-budget effective-window))]
      (is (< 1 (count systems)))
      (is (all-fit? systems))
      (is (= oversized-paragraph
             (apply str (map #(subs % (count base-system)) systems))))))
  (testing "given no room beside the base system → nil"
    (is (nil? (session-systems (compiled-addendum paragraphs) (over-budget base-only-window))))))
