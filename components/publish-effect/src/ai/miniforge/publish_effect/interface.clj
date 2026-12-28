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
   [ai.miniforge.publish-effect.delivery :as delivery]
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
   EDN cannot, or a map key that holds a collection other than a vector."
  [identity payload]
  (operation/operation identity payload))

(defn ^{:stratum 0} local-authority
  "The authority of whoever runs a pipeline on this machine, as the
   :authorize! and :current-grant of `deliver!`. It grants each write that a
   run plans, and keeps the grants in `directory`, a path without links."
  [directory]
  (authority/local-authority directory))

(defn ^{:stratum 0} deliver!
  "Have a service apply `operation` once. Returns {:operation/key
   :operation/status :operation/error}. The status is:

     :applied   the service has applied it, now or in an earlier attempt
     :refused   the service has not: it refused it, or a check stopped it
     :conflict  the key was used for another tenant, target, revision or
                payload; this write was not sent
     :unknown   nobody can say; it is not sent again until the service does.
                Also when another delivery of the key is under way, since
                only one runs at a time on a machine, and when the record
                of one of its attempts is damaged, or is gone while that
                of a later one is kept

   `effects` says how writes are recorded and allowed:

     :directory      where the record of each attempt is kept, the same one
                     for all that may deliver the write
     :authorize!     (fn [effect-id proposal now]) grants one write and
                     returns {:grant-id :envelope}, or an anomaly
     :current-grant  (fn [grant-id]) the grant as it is now
     :clock          (fn []) the time, an Instant
     :owner?         (fn []) whether this process still owns the run's
                     attempt that the write belongs to

   `service` says how to reach what the sink writes to:

     :write!          (fn [operation]) makes the write and returns
                      {:operation/status :applied} or {:operation/status
                      :refused :operation/error e}, the latter also when it
                      holds the key for another payload; anything else
                      leaves the outcome unknown
     :find-operation  (fn [key]) what became of the write with that key:
                      {:operation/status :applied :operation/payload-hash h}
                      or {:operation/status :absent}, or an anomaly. A
                      service that may still be working on the write says
                      so with an anomaly, since an absent one is sent again
     :revision        (fn [target]) the target's revision, nil when there is
                      no such target, or an anomaly. It is read before the
                      grant is checked for the last time, so a service that
                      can should check :operation/target-revision itself as
                      it writes

   The service must apply a key at most once. Its answers may have the
   target's new :operation/target-revision, which the record keeps."
  [effects service operation]
  (delivery/deliver! effects service operation))

(comment
  (operation {:tenant-id (random-uuid) :run-id (random-uuid) :stage-id (random-uuid) :target "handbook/leave"}
             {:title "Leave"}))
