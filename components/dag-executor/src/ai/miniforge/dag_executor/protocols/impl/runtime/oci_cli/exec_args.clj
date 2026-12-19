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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.exec-args
  "The runtime CLI arguments that run a command in a container: one
   builder for the executor's own `execute!` and for `exec-argv`, which
   hands them to a caller that runs the process itself."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.environment-deadline :as env-deadline]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} exec-args
  "The arguments after the runtime executable that run `command` in
   `container-id` under the in-container supervisor with `timeout-ms`:
   `exec`, `-i` when `timeout-ms` sets a deadline, `-w` with
   `(:workdir opts)`, `env-args`, the container, then the supervised
   command. Without a deadline the command runs unsupervised."
  [container-id command opts timeout-ms env-args]
  (concat ["exec"]
          (env-deadline/stdin-args timeout-ms)
          (when (:workdir opts) ["-w" (:workdir opts)])
          env-args
          [container-id]
          (env-deadline/supervised-argv timeout-ms (env-deadline/command-argv command))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (exec-args "task-1" ["claude" "-p"] {:workdir "/workspace"} 60000 [])
  :leave-this-here)
