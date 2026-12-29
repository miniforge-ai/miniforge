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
(ns ai.miniforge.pr-lifecycle.fix-helper-match-test
  "Which values the shipped helper allowlist accepts, and why it refuses
   the rest. Files in a temp layout stand in for PATH, git's exec path,
   the worktree and a program installed off PATH."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.fix-helper-match :as sut]
   [ai.miniforge.pr-lifecycle.fix-helper-paths :as helper-paths]
   [ai.miniforge.pr-lifecycle.fix-helper-rules :as rules]
   [babashka.fs :as fs]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} layout!
  "A temp directory, returned as a string, holding the worktree repo/
   with repo/.git and repo/tools/gpg, PATH programs bin/{gh,git-lfs,gpg,
   git}, an exec path exec/{git,git-credential-osxkeychain,
   git-credential-store}, one without git, nogit/git-credential-osxkeychain,
   off/git-credential-manager, and off/plain, without execute bits. Every
   other file is executable by its owner."
  []
  (let [base (str (fs/create-temp-dir {:prefix "fix-helper-match-"}))]
    (doseq [rel ["repo/.git/HEAD" "repo/tools/gpg" "bin/gh" "bin/git-lfs" "bin/gpg" "bin/git"
                 "exec/git" "exec/git-credential-osxkeychain" "exec/git-credential-store"
                 "nogit/git-credential-osxkeychain" "off/git-credential-manager"]
            :let [f (io/file base rel)]]
      (io/make-parents f)
      (spit f "")
      (.setExecutable f true))
    (spit (io/file base "off/plain") "")
    base))

(defn- ^{:stratum 0} with-manager-paths
  "The shipped rules with the git-credential-manager entry's :paths set to
   `paths`."
  [paths]
  (update rules/rules :fix-helpers/entries
          (partial mapv #(cond-> % (= "git-credential-manager" (:program %)) (assoc :paths paths)))))

(defn- ^{:stratum 0} ctx
  "The context of base/repo with PATH base/`path` and exec path
   base/`exec`."
  [base path exec]
  (helper-paths/context (str base "/repo") [(str base "/repo/.git")] {"PATH" (str base "/" path)}
    (str base "/" exec) 40))

(deftest ^{:stratum 0} test-exempt-and-unregistered-keys-are-not-judged
  (testing "given registry keys that are pinned, expanded or never read, and keys outside the registry → not judged; given registry keys with no exemption, also with a carriage return, U+0085, U+2028 or U+2029 in a subsection → judged, and a credential helper key with one is a credential helper key"
    (doseq [k ["core.hookspath" "core.askpass" "core.editor" "sequence.editor" "core.pager" "pager.log"
               "include.path" "includeif.onbranch:main.path" "alias.st" "sendemail.tocmd"
               "user.name" "core.autocrlf" "my.credential.helper.y"]]
      (is (not (sut/judged? rules/rules dag/command-config-keys k)) k))
    (doseq [k ["core.sshcommand" "core.gitproxy" "hook.pre.command" "credential.helper" "filter.x.clean"
               "diff.external" "merge.x.driver" "remote.origin.uploadpack"
               "filter.x\ry.clean" "filter.x\u0085y.clean" "filter.x\u2028y.clean" "filter.x\u2029y.clean"]]
      (is (sut/judged? rules/rules dag/command-config-keys k) (pr-str k)))
    (doseq [c ["\r" "\u0085" "\u2028" "\u2029"]]
      (is (sut/credential-key? rules/rules (str "credential.https://x" c "y.helper")) (pr-str c)))))

(deftest ^{:stratum 0} test-a-key-two-registry-entries-match-is-judged-whatever-one-exempts
  (testing (str "given a key that both an exempt registry entry and the custom transfer entry match → judged, and "
                "read two ways; a key that one registry entry matches and its exemption covers → not judged, and "
                "read one way")
    (is (sut/judged? rules/rules dag/command-config-keys "alias.lfs.customtransfer.agent.path"))
    (is (sut/several-readings? dag/command-config-keys "alias.lfs.customtransfer.agent.path"))
    (is (not (sut/judged? rules/rules dag/command-config-keys "alias.st")))
    (is (not (sut/several-readings? dag/command-config-keys "alias.st")))
    (is (not (sut/several-readings? dag/command-config-keys "credential.helper"))))
  (testing "given a registry with a second regex for alias.x, which concerns no git-lfs key → alias.x is judged"
    (is (sut/judged? rules/rules (conj dag/command-config-keys "alias\\.x") "alias.x"))))

(deftest ^{:stratum 0} test-the-keys-git-lfs-runs-are-judged
  (testing (str "given a git-lfs extension's clean or smudge key and a custom transfer agent's path or args key, "
                "also in another case, with İ for i or ſ for s, and an agent's path in another section → judged; "
                "given git-lfs keys that run nothing → not judged")
    (doseq [k ["lfs.extension.x.clean" "lfs.extension.x.smudge" "lfs.customtransfer.x.path"
               "lfs.customtransfer.x.args" "lfs.Extension.x.clean" "lfs.CustomTransfer.x.path"
               "lfs.extens\u0130on.x.clean" "lfs.cu\u017Ftomtran\u017Ffer.x.path" "x.lfs.CustomTransfer.y.path"
               "x.lfs.cu\u017Ftomtran\u017Ffer.y.path" "core.lfsxcustomtransferxagentxpath"]]
      (is (sut/judged? rules/rules dag/command-config-keys k) (pr-str k)))
    (doseq [k ["lfs.url" "lfs.concurrenttransfers" "lfs.customtransfer.x.concurrent" "lfs.extension.x.priority"]]
      (is (not (sut/judged? rules/rules dag/command-config-keys k)) k))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-an-approved-value-is-accepted-in-each-form
  (testing "given a credential helper's short name, the absolute path of its program, gh behind ! by name or path, an empty helper, git-lfs by name or path with its args, and gpg → each accepted"
    (let [base (layout!)
          c (ctx base "bin" "exec")
          at #(str base "/" %)]
      (try
        (doseq [[k v] [["credential.helper" "osxkeychain"]
                       ["credential.helper" "store"]
                       ["credential.https://github.com.helper" (at "exec/git-credential-osxkeychain")]
                       ["credential.https://github.com.helper" "!gh auth git-credential"]
                       ["credential.helper" (str "!" (at "bin/gh") " auth git-credential")]
                       ["credential.helper" ""]
                       ["filter.lfs.process" "git-lfs filter-process"]
                       ["filter.lfs.clean" "git-lfs clean -- %f"]
                       ["filter.lfs.smudge" (str (at "bin/git-lfs") " smudge -- %f")]
                       ["gpg.program" "gpg"]]]
          (is (nil? (sut/verdict c rules/rules k v)) (pr-str [k v])))
        (testing "given a program at one of an entry's :paths, off PATH → accepted"
          (let [r (with-manager-paths [(at "off/git-credential-manager")])]
            (is (nil? (sut/verdict c r "credential.helper" (at "off/git-credential-manager"))))))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 1} test-a-value-that-is-not-exactly-an-entry-is-refused
  (testing "given a space before, after or doubled, a tab, other args, a ! an entry lacks, a helper's full program name under a credential key, an entry's value under another key, a program at another path, and a key set without a value → not allowed"
    (let [base (layout!)
          c (ctx base "bin" "exec")]
      (try
        (doseq [[k v] [["credential.helper" " osxkeychain"] ["credential.helper" "osxkeychain "]
                       ["filter.lfs.process" "git-lfs  filter-process"] ["filter.lfs.process" "git-lfs\tfilter-process"]
                       ["filter.lfs.process" "git-lfs filter-process --x"] ["credential.helper" "cache --timeout=3600"]
                       ["filter.lfs.process" "!git-lfs filter-process"] ["credential.helper" "git-credential-osxkeychain"]
                       ["filter.x.clean" "git-lfs filter-process"] ["gpg.program" (str base "/repo/tools/gpg")]
                       ["credential.helper" nil] ["credential.helperx" ""]]]
          (is (= {:reason :not-allowed} (sut/verdict c rules/rules k v)) (pr-str [k v])))
        (testing "given a credential entry with no prefix whose program is not git-credential-<name> → only its absolute forms, not its bare name"
          (let [r (assoc rules/rules :fix-helpers/entries
                         [{:keys ["credential\\.(.*\\.)?helper"] :program "gh" :prefix "" :args []}])]
            (is (= {:reason :not-allowed} (sut/verdict c r "credential.helper" "gh")))
            (is (nil? (sut/verdict c r "credential.helper" (str base "/bin/gh"))))))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 1} test-a-value-whose-program-does-not-resolve-is-refused-as-such
  (testing "given an approved value whose program PATH or the exec path does not hold, whose PATH is unsafe, or whose :paths file is not executable or is in the worktree → program unresolved; given a short name whose shell would find a git outside the exec path → git not in the exec path"
    (let [base (layout!)
          at #(str base "/" %)]
      (try
        (doseq [[c k v] [[(ctx base "off" "exec") "filter.lfs.process" "git-lfs filter-process"]
                         [(ctx base "bin" "off") "credential.helper" "osxkeychain"]
                         [(ctx base "repo/tools" "exec") "gpg.program" "gpg"]]]
          (is (= {:reason :program-unresolved} (sut/verdict c rules/rules k v)) (pr-str [k v])))
        (doseq [p [(at "off/plain") (at "repo/tools/gpg") (at "off")]
                :let [r (with-manager-paths [p])]]
          (is (= {:reason :program-unresolved} (sut/verdict (ctx base "bin" "exec") r "credential.helper" p)) p))
        (is (= {:reason :git-not-in-exec-path} (sut/verdict (ctx base "bin" "nogit") rules/rules "credential.helper" "osxkeychain")))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 1} test-a-path-the-shell-would-not-read-as-written-is-refused
  (testing "given a program found in a PATH directory, or an entry's :paths file, whose path holds $( ), a space, a ; or a % → refused as a path the check does not accept, naming the path; the bare name still accepted"
    (let [base (layout!)]
      (try
        (doseq [dir ["bin$(x)" "bin x" "bin;x" "bin%fx"]
                :let [f (str (io/file base dir "git-lfs"))
                      m (str (io/file base dir "git-credential-manager"))
                      c (ctx base dir "exec")]]
          (doseq [x [f m]] (io/make-parents x) (spit x "") (.setExecutable (io/file x) true))
          (is (nil? (sut/verdict c rules/rules "filter.lfs.process" "git-lfs filter-process")) dir)
          (is (= {:reason :program-path-not-literal :path f}
                 (sut/verdict c rules/rules "filter.lfs.process" (str f " filter-process")))
              dir)
          (is (= {:reason :program-path-not-literal :path m}
                 (sut/verdict (ctx base "bin" "exec") (with-manager-paths [m]) "credential.helper" m))
              dir))
        (finally (fs/delete-tree base))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
