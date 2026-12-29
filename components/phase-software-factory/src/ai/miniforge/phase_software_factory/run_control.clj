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
(ns ai.miniforge.phase-software-factory.run-control
  "The run's operator control state, and its deadline, as the
   software-factory phases read them."
  (:require
   [ai.miniforge.clock.interface :as clock]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} run-stopped?
  "True when the run's control state, carried in `ctx`'s execution opts,
   is stopped. The runner records the stop when the phase returns."
  [ctx]
  (boolean (some-> (get-in ctx [:execution/opts :control-state]) deref :stopped)))

(defn ^{:stratum 0} run-deadline-ms
  "The epoch millisecond `ctx`'s run must end by: its
   `:execution/time-limit` deadline, which a governed run and the DAG
   tasks it starts carry (N11 §2.2). Nil when the run has none."
  [ctx]
  (get-in ctx [:execution/time-limit :deadline-ms]))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} time-left-ms
  "Milliseconds left before `ctx`'s run deadline, at most 0 once it has
   passed; nil when the run has no deadline."
  [ctx]
  (some-> (run-deadline-ms ctx) (- (clock/now-ms))))
