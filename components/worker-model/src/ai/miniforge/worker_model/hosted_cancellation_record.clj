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
(ns ai.miniforge.worker-model.hosted-cancellation-record
  "The immutable cancellation fence on the leaf of a supervised placement chain."
  (:require
   [ai.miniforge.content-hash.interface :as hash]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} key-for [id]
  [:worker-model/placement-stop id])

(defn ^{:stratum 0} marker [root root-id handoff]
  {:stop/root root :stop/root-id root-id
   :stop/placement-id (:placement/id handoff) :stop/worker-attempt (:placement/attempt handoff)
   :stop/target-digest (hash/content-hash
                       (select-keys handoff [:placement/id :placement/acting :placement/request
                                             :placement/lease :placement/binding]))})

(comment (key-for "fixture"))
