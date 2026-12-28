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
(ns ai.miniforge.gate.no-secrets-failed-read-integration-test
  "The secrets check over a real repository, with each of its git reads
   failed in turn through the executor: the gate as registered denies as
   unfinished, and `gate/outgoing-secrets`, which runs the check directly
   before a commit or push, finds the worktree uninspectable. Neither
   passes. A failed removal of the scratch index changes neither."
  (:require [ai.miniforge.gate.git-fixtures :refer [capsule-ctx head-of temp-git-repo]]
            [ai.miniforge.gate.interface :as gate]
            [babashka.fs :as fs]
            [clojure.java.shell :as shell]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} reads
  "Text that each read's command line holds: the base search, the
   snapshot's git dir, index path, index copy, add and tree, the commit
   listing, the change listings, the blob read and the blob diff."
  ["'--verify'" "'--absolute-git-dir'" "'--git-path'" "'cp'" "'add'" "'write-tree'" "'rev-list'" "'diff-tree'"
   "'cat-file'" "'-U0'"])

(defn- ^{:stratum 0} failing
  "CTX with its executor answering exit 128 to a command holding TEXT."
  [ctx text]
  (update ctx :execution/execute-fn
          (fn [real]
            (fn [executor env-id cmd opts]
              (if (str/includes? cmd text)
                {:ok? true :data {:exit-code 128 :stdout ""}}
                (real executor env-id cmd opts))))))

(defn- ^{:stratum 0} types
  "[the registered gate's error types, outgoing-secrets' error types] on CTX."
  [ctx]
  [(mapv :type (:errors (gate/check-gate :no-secrets {} ctx)))
   (mapv :type (:errors (gate/outgoing-secrets ctx)))])

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-each-failed-read-denies-on-both-paths
  (let [dir  (temp-git-repo {"a.py" "x = 1\n"})
        base (head-of dir)]
    (try
      (spit (str dir "/a.py") "x = 2\n")
      (shell/sh "git" "-C" dir "commit" "-qam" "change")
      (spit (str dir "/a.py") "x = 3\n")
      (let [ctx (assoc (capsule-ctx dir) :execution/task-base-refs [base])]
        (testing "given every read done, or the scratch index's removal exiting 128 → both pass"
          (is (= [[] []] (types ctx)))
          (is (= [[] []] (types (failing ctx "'rm'")))))
        (doseq [text reads]
          (testing (str "given the read holding " text " exiting 128 → the gate denies as unfinished, outgoing-secrets as uninspectable")
            (is (= [[:no-secrets-git-unfinished] [:worktree-uninspectable]] (types (failing ctx text))) text))))
      (finally (fs/delete-tree dir)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
