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
(ns ai.miniforge.dag-executor.host-git-guard-lfs-integration-test
  "The host git guard on git-lfs keys added to a real repository's own
   config: git matches them against the guard's joined pattern, and
   `git config --get-regexp` lowercases part of a pattern, so only real git
   shows that the registry's entry still matches, a subsection outside
   ASCII included. The guard keeps a key as git's bytes, so the test reads
   it as `encoding/readable` shows it. A project test: it runs real git and
   takes over 100 ms."
  (:require
   [ai.miniforge.dag-executor.host-git-fixtures :as fixtures]
   [ai.miniforge.dag-executor.host-git-guard :as sut]
   [ai.miniforge.dag-executor.host-git-guard.encoding :as encoding]
   [ai.miniforge.dag-executor.result :as result]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.io File]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} lfs-config
  "Two git-lfs groups whose subsections keep mixed case, each with two keys
   that run a program and one that does not, and a custom transfer agent
   spelled with `ſ` (U+017F), which git-lfs's `(?i)` reads as `s`."
  (str "[lfs \"customTransfer.myAdapter\"]\n\tpath = /bin/x\n\targs = -y\n\tconcurrent = false\n"
       "[lfs \"Extension.Mine\"]\n\tclean = c %f\n\tsmudge = s %f\n\tpriority = 0\n"
       "[lfs \"cu\u017Ftomtransfer.long\"]\n\tpath = /bin/z\n"))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-git-lfs-keys-added-mid-run-are-drift
  (testing "given git-lfs keys appended mid-run to a repository's own config → drift on the five that run a program, as git prints them"
    (let [repo (fixtures/temp-dir!)]
      (try
        (fixtures/git! repo "init" "--quiet")
        (let [before (result/unwrap-or (sut/snapshot repo) nil)
              _      (spit (File. (str repo) ".git/config") lfs-config :append true)
              report (sut/drift before (result/unwrap-or (sut/snapshot repo) nil))]
          (is (some? before))
          (is (false? (:clean? report)))
          (is (= #{"lfs.customTransfer.myAdapter.path" "lfs.customTransfer.myAdapter.args"
                   "lfs.Extension.Mine.clean" "lfs.Extension.Mine.smudge" "lfs.cu\u017Ftomtransfer.long.path"}
                 (set (map :config-key (:command-drift (encoding/readable-report report)))))))
        (finally (fixtures/delete-tree! repo))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.dag-executor.host-git-guard-lfs-integration-test)
  :leave-this-here)
