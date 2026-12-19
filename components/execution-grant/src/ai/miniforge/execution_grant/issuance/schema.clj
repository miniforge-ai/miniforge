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
(ns ai.miniforge.execution-grant.issuance.schema
  "Closed runtime inputs for irreversible-effect grant issuance."
  (:require
   [ai.miniforge.execution-grant.issuance.selection :as selection]
   [ai.miniforge.execution-grant.opsv-scope-schema :as opsv]
   [clojure.string :as str]
   [malli.util :as mu]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} NonBlankString
  "A scope binding that cannot silently collapse to an empty value."
  [:and :string [:fn (complement str/blank?)]])

(def ^{:stratum 0} GitObjectId
  "A full SHA-1 or SHA-256 commit id; abbreviated ids can match many commits."
  [:re #"\A(?:[0-9a-f]{40}|[0-9a-f]{64})\z"])

(def ^{:stratum 0 :private true} OpsvWorkflowStatus
  "Stopped trials may need compensation; unstarted and completed runs cannot issue."
  [:enum :running :paused :blocked :failed :cancelled])

(defn- ^{:stratum 0} running-or-recovery? [request]
  (or (= :running (:workflow-run/status request))
      (contains? opsv/recovery-operations (get-in request [:opsv/experiment :opsv/operation]))))

(defn- ^{:stratum 0} request-schema
  [class-schema preflight-type target-fields]
  (into [:map {:closed true}
         [:workflow-run/id :uuid]
         [:workflow-run/status [:= :running]]
         [:effect/id :uuid]
         [:effect/class class-schema]
         [:effect/preflight
          [:map {:closed true}
           [:preflight/type [:= preflight-type]]
           [:preflight/result [:enum :allow :deny]]]]]
        target-fields))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} MergeRequest
  "Closed request for one exact pull-request merge at one head commit."
  (request-schema
   [:= :effect/merge]
   :preflight/merge-readiness
   [[:pr/repo NonBlankString]
    [:pr/number pos-int?]
    [:pr/head-sha GitObjectId]]))

(def ^{:stratum 1} PrCreateRequest
  "Closed request binding one PR's target, revision and serialized payload."
  (request-schema
   [:= :effect/pr-create]
   :preflight/pr-create-readiness
   [[:pr/repo NonBlankString]
    [:pr/base NonBlankString]
    [:pr/branch NonBlankString]
    [:pr/head-sha GitObjectId]
    [:pr/payload-hash [:re #"\A[0-9a-f]{64}\z"]]
    [:pr/governance-hash [:re #"\A[0-9a-f]{64}\z"]]]))

(def ^{:stratum 1} PushRequest
  "Closed request for one push of one commit to one branch of one remote.
   The remote is its push URL, not a name a later config change could
   repoint."
  (request-schema
   [:= :effect/push]
   :preflight/push-readiness
   [[:git/remote-url NonBlankString]
    [:git/branch NonBlankString]
    [:git/sha GitObjectId]
    [:git/force? :boolean]]))

(def ^{:stratum 1} CommentRequest
  "Closed request for one write to a pull request's conversation: a
   comment, a reply, a resolved thread, a review, an approval or a change
   request, bound to the hash of exactly what is written."
  (request-schema
   [:= :effect/comment]
   :preflight/comment-readiness
   [[:pr/repo NonBlankString]
    [:pr/number pos-int?]
    [:github/action [:enum :comment :reply :resolve-thread :review
                     :approve :request-changes]]
    [:github/payload-hash [:re #"\A[0-9a-f]{64}\z"]]]))

(def ^{:stratum 1} ProvisionRequest
  "Closed request for one `pulumi up` of one saved plan on one stack."
  (request-schema
   [:= :effect/provision]
   :preflight/provision-plan
   [[:pulumi/stack NonBlankString]
    [:pulumi/stack-dir NonBlankString]
    [:pulumi/plan-hash [:re #"\A[0-9a-f]{64}\z"]]]))

(def ^{:stratum 1} PublishRequest
  "Closed request for one write by one publish stage of a pipeline run. The
   key is the one that the service knows the write by, and the hash is of
   exactly what is written. `:publish/target-revision` is the revision that
   the target must still have, or nil for a write that expects none."
  (request-schema
   [:= :effect/publish]
   :preflight/publish-readiness
   [[:publish/tenant-id :uuid]
    [:publish/stage-id :uuid]
    [:publish/operation-key :uuid]
    [:publish/target NonBlankString]
    [:publish/target-revision [:maybe NonBlankString]]
    [:publish/payload-hash [:re #"\A[0-9a-f]{64}\z"]]]))

(def ^{:stratum 1} DeployRequest
  "Closed request for one exact Kubernetes deployment.

   `:context` may be nil only because the issuer replaces it with the
   required configured default before constructing grant scope."
  (request-schema
   [:= :effect/deploy]
   :preflight/deploy-policy-and-dry-run
   [[:kustomize-dir NonBlankString]
    [:context [:maybe NonBlankString]]
    [:default-context NonBlankString]
    [:namespace NonBlankString]
    [:deployment-name NonBlankString]]))

(def ^{:stratum 1} OpsvExperimentRequest
  [:and
   (mu/assoc (request-schema
              [:enum :effect/deploy :effect/load-test]
              :preflight/opsv-staging-experiment
              [[:opsv/experiment opsv/Binding]])
             :workflow-run/status OpsvWorkflowStatus)
   [:fn running-or-recovery?]])

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} Arguments
  "Canonical effect request plus the runtime-owned issuance instant."
  [:tuple
   [:multi {:dispatch selection/profile-key}
    [:opsv/experiment OpsvExperimentRequest]
    [:effect/merge MergeRequest]
    [:effect/pr-create PrCreateRequest]
    [:effect/push PushRequest]
    [:effect/comment CommentRequest]
    [:effect/provision ProvisionRequest]
    [:effect/publish PublishRequest]
    [:effect/deploy DeployRequest]]
   inst?])

(comment ::closed-runtime-inputs-select-explicit-policy-profiles)
