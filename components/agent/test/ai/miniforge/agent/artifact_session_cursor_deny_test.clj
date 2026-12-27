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
(ns ai.miniforge.agent.artifact-session-cursor-deny-test
  "Cursor's deny rules in .cursor/cli.json, checked as the Cursor CLI
   checks a write: `Write(G)` refuses it when G, with every regex
   character escaped and `*` read as any text, matches the whole absolute
   path, letter case included (the bundle's `matchesPathEntry` and
   `matchGlob`). Other spellings of a protected path are refused too."
  (:require
   [ai.miniforge.agent.artifact-session.cli-config :as cli-config]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} cursor-denies?
  "True when a `Write` rule in `deny` matches absolute `path` as Cursor
   matches it."
  [deny path]
  (boolean
   (some (fn [rule]
           (when-let [[_ glob] (re-find #"^\s*Write\s*\((.*)\)\s*$" rule)]
             (let [js-space "[\\t\\n\\x0B\\f\\r \\x{A0}\\x{1680}\\x{2000}-\\x{200A}\\x{2028}\\x{2029}\\x{202F}\\x{205F}\\x{3000}\\x{FEFF}]"
                   trimmed  (str/replace glob (re-pattern (str "^" js-space "+|" js-space "+$")) "")
                   escaped  (str/replace trimmed #"[.*+?^${}()|\[\]\\]" #(str "\\" %))]
               (re-find (re-pattern (str "^" (str/replace escaped "\\*" ".*") "$")) path))))
         deny)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} other-spellings-of-a-protected-path-are-refused-test
  (let [deny (cli-config/cursor-managed-deny)]
    (testing "a component capitalized or upper-cased, the same file on a case-insensitive volume"
      (doseq [p ["/w/.Git/config" "/w/.GIT/HEAD" "/w/.Cursor/cli.json" "/w/.cursor/CLI.JSON" "/w/.CURSOR/Cli.json"
                 "/w/pkg/.Claude/Settings.json" "/w/.MCP.JSON" "/w/.Miniforge-session/claude-settings.json"]]
        (is (cursor-denies? deny p) p)))
    (testing "the spelling as written is refused, and the files next to it stay writable"
      (doseq [p ["/w/.git/config" "/w/.cursor/cli.json"]]
        (is (cursor-denies? deny p) p))
      (doseq [p ["/w/.cursor/rules/x.mdc" "/w/.Cursor/rules/x.mdc" "/w/src/git.clj" "/w/.github/workflows/ci.yml"]]
        (is (not (cursor-denies? deny p)) p)))))
