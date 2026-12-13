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
(ns ai.miniforge.caller-identity.reference.adapter
  "The reference identity adapter: both ports over a static directory, for local use and
   tests. It is not the production identity model."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.caller-identity.interface.protocol :as protocol]
   [ai.miniforge.caller-identity.reference.directory :as directory]
   [ai.miniforge.caller-identity.reference.revision :as revision]
   [ai.miniforge.caller-identity.refusal :as refusal]
   [ai.miniforge.caller-identity.schema :as schema]
   [clojure.set :as set]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} Material
  "CLOSED. The caller id is trusted as given: this adapter proves nothing about the caller."
  [:map {:closed true}
   [:material/caller-id schema/NonBlank]
   [:material/principal-id :uuid]])

;; A principal the caller may not act for is refused alike whether or not it exists.
(defn- ^{:stratum 0} delegated [directory {:material/keys [caller-id principal-id]}]
  (let [principals (get-in directory [:directory/callers caller-id])
        member (get-in directory [:directory/members principal-id])]
    (cond
      (nil? principals)
      (refusal/refusal :unauthorized :anomalies.caller-identity/unknown-caller {:caller/id caller-id})

      (not (contains? principals principal-id))
      (refusal/refusal :unauthorized :anomalies.caller-identity/not-delegated
                       {:caller/id caller-id :principal/id principal-id})

      :else {:identity/caller caller-id
             :identity/tenant (get-in directory [:directory/tenants (directory/tenant-id-of member)])
             :identity/principal (:member/principal member)})))

;; The acting context may predate a reload that moved or removed the principal.
(defn- ^{:stratum 0} current-member [directory acting]
  (let [member (get-in directory [:directory/members (:acting/principal-id acting)])]
    (when (= (:acting/tenant-id acting) (directory/tenant-id-of member)) member)))

(defn- ^{:stratum 0} decision
  "On the actor's own run, its own-run and tenant-run grants apply; on another's run in
   its tenant, only its tenant-run grants. Either holds only on a run of a workflow its
   grants name."
  [member acting action resource]
  (let [own? (= (:acting/principal-id acting) (:resource/owner-id resource))
        same-tenant? (= (:acting/tenant-id acting) (:resource/tenant-id resource))
        workflow? (contains? (:member/workflows member) (get-in resource [:resource/workflow :workflow/id]))
        granted (cond-> (:member/tenant-runs member) own? (set/union (:member/own-runs member)))]
    (cond
      (nil? member) {:decision/allowed? false :decision/reason :denied/not-member}
      (not same-tenant?) {:decision/allowed? false :decision/reason :denied/cross-tenant}
      (not workflow?) {:decision/allowed? false :decision/reason :denied/workflow-not-granted}
      (not (contains? granted action)) {:decision/allowed? false :decision/reason :denied/not-granted}
      own? {:decision/allowed? true :decision/reason :granted/own-run}
      :else {:decision/allowed? true :decision/reason :granted/tenant-run})))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} authenticate-in [directory material]
  (if (m/validate Material material)
    (delegated directory material)
    (refusal/refusal :invalid-input :anomalies.caller-identity/invalid-input {})))

(defn- ^{:stratum 1} authorize-in [directory acting action resource]
  (anomaly/let-ok [revision (revision/policy-revision directory (:acting/tenant-id acting))]
    (let [member (current-member directory acting)]
      (assoc (decision member acting action resource) :decision/policy-revision revision))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} reference-adapter [candidate]
  (anomaly/let-ok [directory (directory/validate candidate)]
    (reify
      protocol/Authenticator
      (authenticate [_ material] (authenticate-in directory material))

      protocol/Authorizer
      (authorize [_ acting action resource] (authorize-in directory acting action resource)))))

(comment
  (m/validate Material {:material/caller-id "app-a" :material/principal-id (random-uuid)})
  (reference-adapter {:directory/tenants {} :directory/members {} :directory/callers {}}))
