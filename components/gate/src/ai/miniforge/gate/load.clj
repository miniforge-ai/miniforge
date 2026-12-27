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
(ns ai.miniforge.gate.load
  "Load gate: requires the Clojure namespaces a change wrote, in a JVM on
   the worktree's classpath, and fails when one does not load. The reader,
   the formatter and clj-kondo without an analysis cache all pass a call to
   a var the required namespace does not define; loading finds it.

   Loaded: each written .clj/.cljc file with an (ns ...) form under a
   directory of the classpath `clojure -Spath` gives for the aliases in
   config/gate/load.edn. A written file off it gets a warning; a worktree
   without deps.edn is not checked, with a warning. Namespaces that
   require a written one are not loaded; verify's tests reach them."
  (:require
   [ai.miniforge.gate.load.execution :as execution]
   [ai.miniforge.gate.messages :as messages]
   [ai.miniforge.gate.registry :as registry]))

;------------------------------------------------------------------------------ Layer 0

(defmethod ^{:stratum 0} registry/get-gate :load
  [_]
  {:name        :load
   :description (messages/t :load/description)
   :check       execution/check-load
   :repair      nil})

;; Gate registration
(registry/register-gate! :load)
