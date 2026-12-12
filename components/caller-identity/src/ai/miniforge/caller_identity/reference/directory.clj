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
(ns ai.miniforge.caller-identity.reference.directory
  "The reference adapter's static directory: callers to the principals they may act for,
   principals to their one tenant, and principals to the run actions they may take on
   their own runs and on any run in their tenant, for runs of the workflows their grants
   name. Not the production identity model."
  (:require
   [ai.miniforge.caller-identity.reference.request :as request]
   [ai.miniforge.caller-identity.refusal :as refusal]
   [ai.miniforge.caller-identity.schema :as schema]
   [ai.miniforge.tenancy.interface :as tenancy]
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [clojure.walk :as walk]
   [malli.core :as m]
   [malli.error :as me]
   [slingshot.slingshot :refer [throw+ try+]])
  (:import
   [java.io PushbackReader]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} Directory
  "CLOSED. Tenants and members are keyed by id, callers by caller id. A member's grants
   hold only on runs of the workflows `:member/workflows` names by id, every version.
   `:directory/signing-keys` holds each caller's request-signing key, no two alike, which
   only the signed-request adapter reads; the directory file is then a secret."
  [:map {:closed true}
   [:directory/tenants [:map-of :uuid tenancy/Tenant]]
   [:directory/members [:map-of :uuid [:map {:closed true}
                                       [:member/principal tenancy/Principal]
                                       [:member/own-runs [:set schema/Action]]
                                       [:member/tenant-runs [:set schema/Action]]
                                       [:member/workflows [:set schema/NonBlank]]]]]
   [:directory/callers [:map-of schema/NonBlank [:set :uuid]]]
   [:directory/signing-keys {:optional true} [:map-of schema/NonBlank request/SigningKey]]])

(defn- ^{:stratum 0} mismatched-ids [id-path entries]
  (vec (for [[k v] entries :when (not= k (get-in v id-path))] k)))

(defn- ^{:stratum 0} undefined [defined refs]
  (vec (distinct (remove (partial contains? defined) refs))))

(defn ^{:stratum 0} tenant-id-of [member]
  (get-in member [:member/principal :principal/tenant-id]))

(defn- ^{:stratum 0} shared-keys
  "The defined `callers` whose signing key, as HMAC uses it, another defined caller holds
   too, so either could sign as the other. Undefined holders are left out: their ids may
   be keys."
  [callers signing-keys]
  (vec (sort (for [[_ entries] (group-by (comp request/effective-key val) (select-keys signing-keys (keys callers)))
                   :when (next entries)
                   [id _] entries]
               id))))

(defn- ^{:stratum 0} redacted
  "`explained` naming entries only by schema field or UUID: malli names a failing or
   unexpected map entry by its key, which an operator's mistake can make a signing key.
   Any other key reads `:directory/entry`."
  [explained]
  (walk/postwalk #(if (map? %) (update-keys % (fn [k] (if (or (keyword? k) (uuid? k)) k :directory/entry))) %)
                 explained))

;; A local file only, never a URL. It holds exactly one EDN value: a second form, whole or
;; truncated, is refused, so an edit appended to the file is never silently ignored.
;; Whitespace and comments may follow. `Object` also matches ex-info under try+; an Error
;; propagates.
(defn ^{:stratum 0} read-edn [path]
  (let [unreadable (fn [data]
                     (refusal/refusal :invalid-input :anomalies.caller-identity/unreadable-directory
                                      (assoc data :path (str path))))]
    (try+
     (with-open [reader (PushbackReader. (io/reader (io/file path)))]
       (let [end (Object.)
             value (edn/read reader)]
         (if (identical? end (edn/read {:eof end} reader))
           value
           (unreadable {:problem :directory/more-than-one-form}))))
     (catch Error _ (throw+))
     ;; Not the reader's message: it can quote the text it stopped at, a signing key included.
     (catch Object _ (unreadable {})))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} reference-problems [{:directory/keys [tenants members callers signing-keys]}]
  (let [tenant-keys (mismatched-ids [:tenant/id] tenants)
        member-keys (mismatched-ids [:member/principal :principal/id] members)
        member-tenants (undefined tenants (map tenant-id-of (vals members)))
        delegated (undefined members (mapcat seq (vals callers)))
        keyed (undefined callers (keys signing-keys))]
    (cond-> (into {} (filter (comp seq val))
                  {:tenant/key-not-id tenant-keys
                   :member/key-not-id member-keys
                   :member/undefined-tenant member-tenants
                   :caller/undefined-principal delegated
                   :signing-key/shared (shared-keys callers signing-keys)
                   ;; HMAC's empty key, and the stand-in an unknown caller is checked against.
                   :signing-key/zero (vec (sort (for [[id k] (select-keys signing-keys (keys callers))
                                                      :when (= "" (request/effective-key k))]
                                                  id)))})
      ;; Counted, not named: a mistake can put a signing key where a caller id goes.
      (seq keyed) (assoc :signing-key/undefined-callers (count keyed)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} validate [candidate]
  (let [problems (or (some-> (m/explain Directory candidate) me/humanize redacted)
                     (not-empty (reference-problems candidate)))]
    (if problems
      (refusal/refusal :invalid-input :anomalies.caller-identity/invalid-directory
                       {:problems problems})
      candidate)))

(comment
  (validate {:directory/tenants {} :directory/members {} :directory/callers {}})
  (validate {:directory/tenants {} :directory/members {} :directory/callers {"app-a" #{(random-uuid)}}})
  (read-edn "directory.edn"))
