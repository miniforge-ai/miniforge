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
   `matchGlob`). Other spellings of a protected path, where links under
   the worktree lead from one, and the git dir and common dir a `.git`
   file names are refused too."
  (:require
   [ai.miniforge.agent.artifact-session :as session]
   [ai.miniforge.agent.artifact-session.cli-config :as cli-config]
   [babashka.fs :as fs]
   [cheshire.core :as json]
   [clojure.java.shell :as shell]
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

(deftest ^{:stratum 0} a-link-loop-still-writes-the-file-test
  (testing "a managed directory in a three-link loop has no canonical form; the file is written with the managed denies"
    (let [wt (fs/canonicalize (fs/create-temp-dir {:prefix "cursor-deny-loop-"}))]
      (try
        (fs/create-sym-link (fs/path wt ".claude") "x")
        (fs/create-sym-link (fs/path wt "x") "y")
        (fs/create-sym-link (fs/path wt "y") ".claude")
        (let [deny (-> (session/write-cursor-permissions! (str wt) :implementer session/mcp-tools nil)
                       slurp
                       json/parse-string
                       (get-in ["permissions" "deny"])
                       set)]
          (is (every? deny (cli-config/cursor-managed-deny))))
        (finally
          (fs/delete-tree wt))))))

(defn- ^{:stratum 0} git!
  "Run git `args` in directory `dir` with hooks off and no `GIT_`
   variable from this process; throws when it fails."
  [dir & args]
  (let [{:keys [exit err]} (apply shell/sh "git" "-c" "core.hooksPath=/dev/null" "-c" "user.name=t"
                                  "-c" "user.email=t@example.invalid" "-c" "commit.gpgsign=false"
                                  (concat args [:dir (str dir) :env (into {} (remove #(str/starts-with? (key %) "GIT_") (System/getenv)))]))]
    (when-not (zero? exit)
      (throw (ex-info (str "git failed: " err) {:args args})))))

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

(deftest ^{:stratum 1} where-a-link-leads-is-refused-test
  (let [tmp (fs/canonicalize (fs/create-temp-dir {:prefix "cursor-deny-links-"}))
        wt  (fs/path tmp "alias" "wt")
        out (fn [& parts] (str (apply fs/path tmp "out" parts)))]
    (try
      (fs/create-sym-link (fs/path tmp "alias") tmp)
      (fs/create-dirs (fs/path tmp "out" "claude"))
      (fs/create-dirs (fs/path tmp "out" "gitdir"))
      (fs/create-dirs (fs/path wt ".miniforge-session"))
      (fs/create-sym-link (fs/path wt ".claude") (fs/path tmp "alias" "out" "claude"))
      (fs/create-sym-link (fs/path wt ".git") (fs/path tmp "out" "gitdir"))
      (fs/create-sym-link (fs/path wt ".miniforge-session" "claude-settings.json") (fs/path ".." "cfg" "s.json"))
      (fs/create-sym-link (fs/path wt ".mcp.json") (fs/path "cfg" "m.json "))
      (fs/create-sym-link (fs/path wt "opencode.json") (fs/path ".." "oc.json"))
      (let [relative-root (str (fs/relativize (fs/absolutize (System/getProperty "user.dir")) wt) "/.")
            deny (-> (session/write-cursor-permissions! relative-root :implementer session/mcp-tools nil)
                     slurp
                     json/parse-string
                     (get-in ["permissions" "deny"]))]
        (testing "a managed file under a linked directory, by the target's resolved name"
          (doseq [p [(out "claude" "settings.json") (out "claude" "settings.local.json")]]
            (is (cursor-denies? deny p) p)))
        (testing "a file in the directory .git links to"
          (is (cursor-denies? deny (out "gitdir" "config"))))
        (testing "a relative link inside a managed directory, to a file not yet there: as followed and as canonical"
          (is (cursor-denies? deny (str (fs/path wt "cfg" "s.json"))))
          (is (cursor-denies? deny (str (fs/path tmp "wt" "cfg" "s.json")))))
        (testing "the config root is given relative to the working directory: every rule names an absolute path"
          (is (every? #(re-find #"^Write\((\*\*)?/" %) (filter #(str/starts-with? % "Write(") deny))))
        (testing "a top-level link that climbs out of the root, given with a trailing /."
          (is (cursor-denies? deny (str (fs/path tmp "oc.json")))))
        (testing "a target whose name ends in a space, which Cursor would trim from Write(T)"
          (is (cursor-denies? deny (str (fs/path wt "cfg" "m.json "))))
          (is (cursor-denies? deny (str (fs/path tmp "wt" "cfg" "m.json ")))))
        (testing "the rest of each target's directory stays writable"
          (doseq [p [(out "claude" "notes.md") (str (fs/path tmp "wt" "cfg" "t.json")) (str (fs/path tmp "wt" "cfg" "m.json"))]]
            (is (not (cursor-denies? deny p)) p))))
      (finally
        (fs/delete-tree tmp)))))

(deftest ^{:stratum 1} an-inherited-git-dir-does-not-answer-test
  (testing "GIT_DIR and GIT_WORK_TREE naming another repository in the environment: git answers for the root's own"
    (let [tmp   (fs/canonicalize (fs/create-temp-dir {:prefix "cursor-deny-env-"}))
          own   (fs/path tmp "own")
          other (fs/path tmp "other")
          env   (assoc (into {} (System/getenv)) "GIT_DIR" (str (fs/path other ".git")) "GIT_WORK_TREE" (str other))]
      (try
        (doseq [d [own other]]
          (fs/create-dirs d)
          (git! d "init" "-q"))
        (is (= [(str (fs/path own ".git")) ".git"] (cli-config/git-metadata-dirs own env)))
        (testing "and a git that prints back the options it does not know, exit 0, gives no answer"
          (with-redefs [shell/sh (constantly {:exit 0 :out "--absolute-git-dir\n--git-common-dir\n" :err ""})]
            (is (nil? (cli-config/git-metadata-dirs own env)))))
        (testing "and a relative common dir is taken from the root: the rules name only the root's .git"
          (is (= [(str "Write(" (fs/path own ".git") ")") (str "Write(" (fs/path own ".git") "/**)")]
                 (cli-config/cursor-git-dir-deny own))))
        (finally
          (fs/delete-tree tmp))))))
