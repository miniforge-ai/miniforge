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
(ns ai.miniforge.dag-executor.worktree-without-files-integration-test
  "Integration test (real git and filesystem): a task worktree can be made in
   a repository whose commit has no files."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.worktree.provision :as provision]
   [ai.miniforge.dag-executor.result :as result]
   [ai.miniforge.workflow.isolation-support :as isolation]
   [babashka.fs :as fs]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} git! [dir & args]
  (str/trim (:out (apply isolation/git! (isolation/launch-env) dir args))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} init-repo-without-files!
  "A repository at `dir` with one commit, which has no files. Its ids are in
   `object-format`."
  [dir object-format]
  (fs/create-dirs dir)
  (git! dir "init" "--quiet" "--template=" "-b" isolation/host-branch (str "--object-format=" object-format))
  (doseq [entry isolation/host-config]
    (apply git! dir (isolation/config-args dir entry)))
  (git! dir "commit" "--quiet" "--no-verify" "--allow-empty" "-m" "seed")
  (str dir))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} a-repository-with-no-files-gets-a-task-worktree-test
  (doseq [object-format ["sha1" "sha256"]]
    (testing (str "given a " object-format " repository whose commit has no files → its task worktree is ready, on the task branch")
      (fs/with-temp-dir [root {:prefix "mf-no-files-"}]
        (let [repo (init-repo-without-files! (fs/path root "repo") object-format)
              made (provision/create-worktree (str (fs/path root "worktrees")) repo "task-abc" isolation/host-branch)
              path (get-in made [:data :worktree-path])]
          (is (result/ok? made) (pr-str (:error made)))
          (is (= "task-abc" (git! path "rev-parse" "--abbrev-ref" "HEAD")))
          (is (= (git! repo "rev-parse" "HEAD") (get-in made [:data :base-sha]) (git! path "rev-parse" "HEAD"))))))))
