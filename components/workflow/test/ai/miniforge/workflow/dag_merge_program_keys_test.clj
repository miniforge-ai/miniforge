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
(ns ai.miniforge.workflow.dag-merge-program-keys-test
  "Which registry keys, set in the repository's own config, stop a merge
   step, and that every registry entry is decided."
  (:require
   [ai.miniforge.config.interface :as config]
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.workflow.dag-merge-program-keys :as program-keys]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private refused
  "One key, as `git config --list` gives it, for each kind of program the
   merge refuses."
  ["hook.x.command" "include.path" "includeif.gitdir:/r/.git/worktrees/**.path"
   "filter.Mark.clean" "filter.x.smudge" "filter.x.process" "lfs.extension.x.clean" "lfs.extension.x.path"
   "lfs.customtransfer.x.path" "merge.x.driver" "diff.external" "diff.x.command" "diff.x.textconv"
   "gpg.program" "gpg.ssh.program" "gpg.ssh.defaultkeycommand" "core.sshcommand" "core.askpass"
   "core.gitproxy" "core.alternaterefscommand" "credential.helper" "credential.https://h.helper"
   "remote.origin.uploadpack" "remote.origin.receivepack" "remote.origin.vcs"
   "alias.lfs.customtransfer.x.path" "pager.lfs.customtransfer.x.path"])

(def ^{:stratum 0} ^:private exempt
  "One key for each registry entry the merge leaves."
  ["core.hookspath" "core.fsmonitor" "core.pager" "pager.log" "core.editor" "sequence.editor" "alias.co"
   "gc.recentobjectshook" "uploadpack.packobjectshook" "interactive.difffilter" "trailer.x.command"
   "tar.tgz.command" "difftool.x.cmd" "mergetool.x.path" "man.viewer" "man.x.cmd" "browser.x.path"
   "web.browser" "help.browser" "instaweb.browser" "instaweb.httpd" "guitool.x.cmd" "imap.tunnel"
   "sendemail.smtpserver" "sendemail.x.tocmd"])

(def ^{:stratum 0} ^:private good-config
  "A merge-program-keys.edn that fits, against the registry [\"b\"]."
  {:merge/exempt-program-keys ["a"] :merge/unexempt-program-keys ["b"]})

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-the-exempt-file-fits-its-schema
  (testing "given a missing key, an empty list, a blank entry, an unexempt
            entry outside the registry or another key → it throws"
    (doseq [bad [{} (dissoc good-config :merge/unexempt-program-keys)
                 (assoc good-config :merge/exempt-program-keys [])
                 (assoc good-config :merge/exempt-program-keys [""])
                 (assoc good-config :merge/unexempt-program-keys ["c"])
                 (assoc good-config :extra 1)]]
      (is (thrown? Exception (program-keys/key-patterns bad ["b"])))))
  (testing "given a file that fits → it is kept"
    (is (= good-config (program-keys/key-patterns good-config ["b"]))))
  (testing "given an entry Java cannot compile → it throws"
    (is (thrown? Exception (program-keys/whole-key-pattern ["("])))))

(deftest ^{:stratum 1} test-the-merge-refuses-registry-programs-it-does-not-exempt
  (doseq [k refused]
    (testing (str "given " k " → refused")
      (is (program-keys/refused-key? k))))
  (doseq [k exempt]
    (testing (str "given " k " → left")
      (is (not (program-keys/refused-key? k)))))
  (testing "given a key outside the registry → left"
    (is (not (program-keys/refused-key? "user.name")))))

(deftest ^{:stratum 1} test-every-registry-entry-is-refused-or-exempt
  (doseq [entry dag/command-config-key-patterns]
    (testing (str "given registry entry " entry " → a sample key, refused or exempt, matches it")
      (is (some #(re-matches (re-pattern (str "(?s)" entry)) %) (concat refused exempt)))))
  (doseq [entry (:merge/exempt-program-keys (config/load-config-resource program-keys/config-path))]
    (testing (str "given exempt entry " entry " → it matches a sample key the registry matches")
      (is (some #(and (re-matches (re-pattern (str "(?s)" entry)) %)
                      (re-matches program-keys/registry-pattern %))
                exempt)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.workflow.dag-merge-program-keys-test)
  :leave-this-here)
