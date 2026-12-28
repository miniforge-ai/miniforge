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
(ns ai.miniforge.release-executor.sandbox.gh
  "Where release's gh commands run in the sandbox. An executor whose
   workspace untrusted code writes says so in the environment metadata
   (:gh/outside-workspace?), with the :repository it recorded at acquire.
   There each gh command runs in a fresh directory (`temp-dir`) and names
   its repository with -R. Elsewhere gh runs with the opts it is given."
  (:require
   [ai.miniforge.release-executor.messages :as msg]
   [ai.miniforge.release-executor.result :as result]
   [ai.miniforge.release-executor.sandbox.temp-dir :as temp-dir]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} repository-name
  "REPOSITORY when it is a `host/owner/repo` name, made only of letters,
   digits, . _ - and the two /, else nil: the names the acquire records
   (`capsule-git/remote-repository`). The owner starts with a letter or
   digit; the repository is not . or .., which name none. It is spliced
   into a shell command, and on a resume it may come from a checkpoint."
  [repository]
  (when-let [[_ repo] (and (string? repository)
                           (re-matches #"[A-Za-z0-9.-]+/[A-Za-z0-9][A-Za-z0-9-]*/([A-Za-z0-9._-]+)" repository))]
    (when-not (#{"." ".."} repo)
      repository)))

(defn ^{:stratum 0} with-repository
  "COMMAND, a shell string or an argv vector, with `-R REPOSITORY` added."
  [command repository]
  (if (vector? command)
    (into command ["-R" repository])
    (str command " -R " repository)))

(defn ^{:stratum 0} workspace-opts
  "EXEC-OPTS without the gh keys."
  [exec-opts]
  (dissoc exec-opts :gh/outside-workspace? :gh/repository))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} run-in-temp-dir
  "Run gh COMMAND through EXEC!, a (fn [command opts]) giving a shell
   result, with EXEC-OPTS: outside the workspace (:gh/outside-workspace?)
   in a fresh directory (`temp-dir/run-in-fresh-dir`), else as given."
  [exec! command exec-opts]
  (if (:gh/outside-workspace? exec-opts)
    (temp-dir/run-in-fresh-dir exec! command (workspace-opts exec-opts))
    (exec! command (workspace-opts exec-opts))))

(defn ^{:stratum 1} run-against-repository
  "`run-in-temp-dir` for a gh command about one repository. Outside the
   workspace it names :gh/repository with -R, and with none, or one that
   is not a `repository-name`, the call fails before any command runs."
  [exec! command exec-opts]
  (let [repository (repository-name (:gh/repository exec-opts))]
    (cond
      (not (:gh/outside-workspace? exec-opts))
      (exec! command (workspace-opts exec-opts))

      repository
      (temp-dir/run-in-fresh-dir exec! (with-repository command repository) (workspace-opts exec-opts))

      :else
      (result/shell-failure (msg/t :gh/repository-unknown) {:type :gh-repository-unknown}))))

(comment
  (run-against-repository (fn [command opts] (prn command opts) (result/shell-success {:output ""}))
                          "gh pr edit 7" {:gh/outside-workspace? true :gh/repository "github.com/o/r"}))
