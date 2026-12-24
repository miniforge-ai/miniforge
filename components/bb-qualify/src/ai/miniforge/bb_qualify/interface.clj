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
(ns ai.miniforge.bb-qualify.interface
  "`bb qualify <gate-id> <arguments>`: run one qualification gate's scenario from the
   gate registry and pass on its exit code."
  (:refer-clojure :exclude [run!])
  (:require
   [ai.miniforge.bb-qualify.core :as core]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} launch-plan
  "{:argv :env} for the gate `args` names in `registry`, or an anomaly. See
   `core/launch-plan`."
  [registry args env]
  (core/launch-plan registry args env))

(defn ^{:stratum 0} run!
  "Run the gate `args` names, from the registry file at `registry-path`, in
   `root`; returns the gate's exit code, or 2 when it cannot be launched."
  [registry-path root args]
  (core/run! registry-path root args))
