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
(ns ai.miniforge.cli.workflow-runner.sandbox-clone-target
  "Which repository and branch a sandbox container should check out.
   Resolves the clone target from the work spec, then the enriched spec's
   context, then the git remote of the spec's source directory, or the
   current working directory's when the spec has none. Split out of
   `ai.miniforge.cli.workflow-runner.sandbox` (rule 210: the parent
   namespace measured 4 real layers, max 3)."
  (:require
   [ai.miniforge.cli.messages :as messages]
   [ai.miniforge.response.interface :as response]
   [clojure.string :as str]
   [babashka.process :as p]))

;------------------------------------------------------------------------------ Layer 0

;; No in-namespace dependencies.
(defn- ^{:stratum 0} git-remote-url
  "Get git remote origin URL from a directory. Returns nil on failure."
  [dir]
  (try
    (let [result (p/shell {:out :string :err :string :continue true :dir dir}
                          "git" "remote" "get-url" "origin")]
      (when (zero? (:exit result))
        (str/trim (:out result))))
    (catch Exception _ nil)))

(defn ^{:stratum 0} infer-branch [spec enriched-spec]
  (or (:spec/branch spec)
      (get-in enriched-spec [:spec/context :git-branch])
      "main"))

(defn ^{:stratum 0} missing-repo-url-message
  "Why a container has no repository to clone for `spec`, and what to set."
  [spec]
  (messages/t :workflow-runner/missing-repo-url
              {:dir (get spec :spec/source-dir (System/getProperty "user.dir"))}))

;------------------------------------------------------------------------------ Layer 1

;; Composes Layer 0.
(defn ^{:stratum 1} infer-repo-url
  "URL of the repository a container clones for `spec`: the one the spec or
   its context names, else the `origin` of the repository holding the spec
   file (:spec/source-dir, set by the run command), else, for a spec with no
   source directory, the working directory's. nil when that repository has
   no `origin`: the working directory's is not used in its place, since the
   run would then work on another repository's code."
  [spec enriched-spec]
  (or (:spec/repo-url spec)
      (get-in enriched-spec [:spec/context :repo-url])
      (git-remote-url (get spec :spec/source-dir "."))))

(defn ^{:stratum 1} refuse-missing-repo-url-when-governed!
  "Throw when a run in `mode` is governed and `repo-url` is nil: its capsule
   clones that URL, and without one would start empty. A local run works in
   a worktree of the spec's repository and needs no URL."
  [mode spec repo-url]
  (when (and (= :governed mode) (nil? repo-url))
    (response/throw-anomaly! :anomalies/incorrect
                             (missing-repo-url-message spec)
                             {:source-dir (:spec/source-dir spec)})))
