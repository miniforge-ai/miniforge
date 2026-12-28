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
(ns ai.miniforge.publish-effect.interface
  "API surface class 1 (internal EDN). Writes that a pipeline's publish
   stage makes to a service which knows each write by a key, and can say
   later what became of it. A write is recorded before it is sent. So when
   its answer is lost, or its process dies, the next attempt asks the
   service first and does not write twice."
  (:require
   [ai.miniforge.publish-effect.authority :as authority]
   [ai.miniforge.publish-effect.operation :as operation]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} operation
  "The write of `payload` that `identity`, {:tenant-id :run-id :stage-id
   :target :target-revision}, names, with its :operation/key. The key
   depends on the identity alone, so it is the same in every attempt. A
   write that goes on with an earlier one, whose outcome is open, gives that
   one's `:key` in `identity`. The ids and the key are UUIDs. An
   `:invalid-input` anomaly when one is not, when the target or the revision
   is blank or cannot be encoded, or when the payload holds something that
   EDN cannot."
  [identity payload]
  (operation/operation identity payload))

(defn ^{:stratum 0} local-authority
  "The authority of whoever runs a pipeline on this machine, as the
   :authorize! and :current-grant of `deliver!`. It grants each write that a
   run plans, and keeps the grants in `directory`, a path without links."
  [directory]
  (authority/local-authority directory))

(comment
  (operation {:tenant-id (random-uuid) :run-id (random-uuid) :stage-id (random-uuid) :target "handbook/leave"}
             {:title "Leave"}))
