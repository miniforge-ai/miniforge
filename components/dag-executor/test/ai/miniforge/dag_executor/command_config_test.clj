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
(ns ai.miniforge.dag-executor.command-config-test
  "The registry of git config keys that run a program: the shipped file
   loads and lists the keys git-lfs runs, and a file that does not fit
   `KeyPatterns` throws."
  (:require
   [ai.miniforge.dag-executor.command-config :as sut]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-the-key-file-is-checked-against-its-schema
  (testing "given the shipped file → its regexes load; given no list, an empty one, an empty or whitespace-only regex, a regex Java cannot compile or another key → each throws"
    (is (some #{"alias\\..*"} sut/key-patterns))
    (doseq [bad ["{}" "{:command-config/keys []}" "{:command-config/keys [\"\"]}" "{:command-config/keys [\" \"]}"
                 "{:command-config/keys [\"alias\\\\..*\" \"[\"]}" "{:command-config/keys [\"core\\\\.(pager\"]}"
                 "{:command-config/keys [\"a\"] :command-config/other 1}"]]
      (is (thrown? Exception (sut/checked-keys bad)) bad))))

(deftest ^{:stratum 0} test-the-registry-lists-the-keys-git-lfs-runs
  (let [listed? (fn [k] (boolean (some #(re-matches (re-pattern %) k) sut/key-patterns)))]
    (testing "given a git-lfs extension or custom transfer key, its words in either case → listed"
      (doseq [k ["lfs.extension.x.clean" "lfs.Extension.X.smudge" "lfs.EXTENSION.x.clean"
                 "lfs.customtransfer.x.path" "lfs.customTransfer.myAdapter.args" "lfs.CUSTOMTRANSFER.x.path"]]
        (is (listed? k) k)))
    (testing "given a word with a letter Go's case folding or lowercasing turns into an ASCII one → listed"
      (doseq [k ["lfs.cu\u017Ftomtransfer.x.path" "lfs.customtran\u017Ffer.x.args" "lfs.extens\u0130on.x.clean"]]
        (is (listed? k) k)))
    (testing "given a custom transfer path that git-lfs before 3.8.1 finds anywhere in a key → listed"
      (doseq [k ["x.lfs.customtransfer.n.path" "url.lfs.customtransfer.n.path.insteadof" "lfs.customtransfer.n.pathx"
                 "a.LFSxcustomtransferxnxPATH.b" "lfs.cu\u017Ftomtransfer.n.pathx"]]
        (is (listed? k) k)))
    (testing "given a git-lfs key that names no program, or a key with lfs and path in it that git writes → not listed"
      (doseq [k ["lfs.extension.x.priority" "lfs.customtransfer.x.concurrent" "lfs.customtransfer.x.direction"
                 "lfs.standalonetransferagent" "lfs.path" "lfs.x.pathx"
                 "branch.fix/lfs-xpath.remote" "lfs.https://h.invalid/x/path/.access"]]
        (is (not (listed? k)) k)))
    (testing "given the registry's first and last entries → no bracket class, which git would lowercase there"
      (is (not-any? #(re-find #"\[" %) [(first sut/key-patterns) (last sut/key-patterns)])))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
