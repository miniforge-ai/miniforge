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
(ns ai.miniforge.policy-pack.mdc-compiler.rule-config-test
  "Tests for `detection.multiline` in MDC frontmatter.

   The bb-over-shell rule (740) scans for a shell or Python shebang in a
   file that never mentions `bb`. That takes a whole-file match: per line,
   the scan cannot see the `exec bb` that makes a script a permitted shim.

   Layer 0: `build-detection-config` sets `:multiline?` only on `true`
   Layer 1: the 740 rule compiled by `mdc->rule` halts a plain script and
            passes a shim"
  (:require
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.policy-pack.detection :as detection]
   [ai.miniforge.policy-pack.mdc-compiler :as compiler]
   [ai.miniforge.policy-pack.mdc-compiler.rule-config :as sut]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} shell-without-bb-pattern
  "The 740 detection pattern, as miniforge-standards declares it."
  "\\A#![^\\n]*\\b(bash|sh|zsh|python[0-9.]*)\\b(?![\\s\\S]*\\bbb\\b)")

(def ^{:stratum 0} thin-shim
  "A permitted shim: it does nothing but invoke a bb task."
  "#!/bin/sh\nexec bb embed:jvm \"$@\"\n")

(def ^{:stratum 0} shell-script
  "Automation written in shell, which 740 forbids."
  "#!/usr/bin/env bash\nset -e\ncp build/app dist/app\n")

(defn ^{:stratum 0} script-artifact
  [content]
  {:artifact/path "scripts/run.sh" :artifact/content content})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} detection-block
  "A grouped frontmatter detection block, as `mdc->rule` passes it."
  [extra]
  (merge {"mode" "positive" "pattern" shell-without-bb-pattern} extra))

(defn ^{:stratum 1} bb-over-shell-mdc
  "The 740 rule's MDC text, with `detection.multiline` when given."
  [multiline-line]
  (str "---\ndewey: \"740\"\n"
       "description: Use bb tasks for automation\n"
       "globs:\n  - \"**/*.sh\"\n"
       "detection.mode: positive\n"
       multiline-line
       "detection.pattern: '" shell-without-bb-pattern "'\n"
       "enforcement.action: hard-halt\n"
       "---\n\n# Bb over shell\n\nbody"))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} build-detection-config-multiline-test
  (testing "`true` sets :multiline?"
    (is (true? (:multiline? (sut/build-detection-config
                             (detection-block {"multiline" true}))))))
  (testing "absent or `false` leaves the scan per line"
    (is (not (contains? (sut/build-detection-config (detection-block {}))
                        :multiline?)))
    (is (not (contains? (sut/build-detection-config
                         (detection-block {"multiline" false}))
                        :multiline?)))))

(deftest ^{:stratum 2} bb-over-shell-scan-passes-shims-test
  (let [rule (:rule (compiler/mdc->rule "bb-over-shell.mdc"
                                        (bb-over-shell-mdc "detection.multiline: true\n")))]
    (testing "the frontmatter key compiles through mdc->rule"
      (is (true? (get-in rule [:rule/detection :multiline?])))
      (is (= :hard-halt (get-in rule [:rule/enforcement :action]))))
    (testing "a script with no bb is flagged"
      (is (some? (detection/detect-content-scan rule (script-artifact shell-script) {}))))
    (testing "a shim that invokes bb passes"
      (is (nil? (detection/detect-content-scan rule (script-artifact thin-shim) {}))))))

(deftest ^{:stratum 2} bb-over-shell-scan-per-line-flags-shims-test
  (testing "without the key the pattern runs per line and flags the shim too"
    (let [rule (:rule (compiler/mdc->rule "bb-over-shell.mdc" (bb-over-shell-mdc "")))]
      (is (some? (detection/detect-content-scan rule (script-artifact thin-shim) {}))))))
