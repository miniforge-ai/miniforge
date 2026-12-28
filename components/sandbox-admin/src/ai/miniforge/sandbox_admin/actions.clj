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
(ns ai.miniforge.sandbox-admin.actions
  "Turning a submitted form into the one v1 request it stands for."
  (:require
   [ai.miniforge.sandbox-admin.client :as client]
   [ai.miniforge.sandbox-admin.request :as request]
   [ai.miniforge.sandbox-admin.schema :as schema]
   [ai.miniforge.sandbox-admin.settings :as settings]
   [ai.miniforge.sandbox-admin.text :refer [t]]
   [malli.util :as mu]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} RequestKey [:re #"\A[A-Za-z0-9_-]{1,128}\z"])

(def ^{:private true :stratum 0} Lease [:map [:leaseId schema/Reference] [:leaseGeneration pos-int?]])

(defn- ^{:stratum 0} invalid [] {:problem :problem/invalid})

(def ^{:stratum 0} verbs
  "Each environment verb: whether it needs the lease, the extra form fields it
   takes, and the v1 arguments those become."
  {"reset" {:fenced? true :fields [:map] :arguments (constantly {:confirm true})}
   "clone" {:fenced? true :fields [:map [:destinationProject schema/Reference]]
            :arguments #(select-keys % [:destinationProject])}
   "preview" {:fenced? true :fields [:map [:lifetimeMinutes [:int {:min 1}]]]
              :arguments (fn [{:keys [lifetimeMinutes]}] {:lifetimeSeconds (* 60 lifetimeMinutes)})}
   "revoke-preview" {:fenced? false :fields [:map [:previewId schema/Reference]]
                     :arguments #(select-keys % [:previewId])}
   "destroy" {:fenced? false :fields [:map [:confirmName :string]] :arguments (constantly {:confirm true})}})

(defn ^{:stratum 0} input-error
  "Why the person's own input stops `verb` before anything is sent, or nil.
   A preview is held to the limit its page showed, so that a request sent before
   the limit changed can be repeated. An edited form can name another limit: the
   request goes out with the caller's own rights, and the service bounds it."
  [verb form]
  (case verb
    "destroy" (when (or (nil? (:reviewedName form)) (not= (:reviewedName form) (:confirmName form))) (t :confirm/name-mismatch))
    "preview" (let [{:keys [maxMinutes]} (request/accepted [:map [:maxMinutes settings/Minutes]] form)]
                (cond
                  (nil? maxMinutes) (t :problem-help/invalid)
                  (nil? (request/accepted [:map [:lifetimeMinutes [:int {:min 1 :max maxMinutes}]]] form)) (t :confirm/invalid-minutes {:max maxMinutes})))
    nil))

;------------------------------------------------------------------------------ Layer 1

(def ^{:private true :stratum 1} Key [:map [:key RequestKey]])

(defn ^{:stratum 1} reviewed
  "The hidden fields a confirmation carries for `verb`: the revision it shows,
   the lease when the verb is fenced, the name a release must repeat, and the
   longest preview it offers."
  [verb env key max-minutes]
  (cond-> {:key key :expectedRevision (:revision env)}
    (get-in verbs [verb :fenced?]) (merge (select-keys env [:leaseId :leaseGeneration]))
    (= "destroy" verb) (assoc :reviewedName (:name env))
    (= "preview" verb) (assoc :maxMinutes max-minutes)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} plan! [session form]
  (if-let [{:keys [key] :as f} (request/accepted (mu/merge Key [:map [:createKey RequestKey] [:project schema/Reference] [:definition [:string {:min 1}]]
                                                                [:definitionVersion [:string {:min 1}]]]) form)]
    (client/plan! session key (dissoc f :key :createKey))
    (invalid)))

(defn ^{:stratum 2} create! [session form]
  (if-let [{:keys [key] :as f} (request/accepted (mu/merge Key [:map [:planRef schema/Reference] [:planDigest schema/Digest]]) form)]
    (client/create! session key (dissoc f :key))
    (invalid)))

(defn ^{:stratum 2} cancel! [session id form]
  (if-let [{:keys [key operationRevision]} (request/accepted (mu/merge Key [:map [:operationRevision nat-int?]]) form)]
    (client/cancel! session key id operationRevision)
    (invalid)))

(defn ^{:stratum 2} act! [session id verb form]
  (let [{:keys [fenced? fields arguments]} (get verbs verb)
        fence (cond-> [:map [:expectedRevision nat-int?]] fenced? (mu/merge Lease))]
    (if-let [f (request/accepted (reduce mu/merge [Key fence fields]) form)]
      (client/act! session (:key f) id verb (select-keys f [:expectedRevision :leaseId :leaseGeneration]) (arguments f))
      (invalid))))
