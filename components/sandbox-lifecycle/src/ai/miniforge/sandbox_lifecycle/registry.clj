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
(ns ai.miniforge.sandbox-lifecycle.registry
  "Closed N3 Sandbox resource registry for version 1.0."
  (:require
   [malli.core :as m]
   [slingshot.slingshot :refer [try+]])
  (:import (java.time DateTimeException OffsetDateTime)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} Ref [:and :string [:re #"\A[A-Za-z0-9_-]{1,256}\z"]])

(def ^{:private true :stratum 0} Id
  [:and :string [:re #"\A[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}\z"]])

(def ^{:private true :stratum 0} Ordinal [:int {:min 1 :max 9007199254740991}])

(defn ^{:stratum 0} utc [value]
  (when (string? value)
    (when-let [[_ date fraction] (re-matches #"([0-9]{4}-..-..T..:..:..)(?:\.([0-9]+))?Z" value)]
      (try+
        [(.toEpochSecond (OffsetDateTime/parse (str date "Z"))) (bigdec (str "0." (or fraction "0")))]
        (catch DateTimeException _ nil)))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} envelope?
  (m/validator
   [:map {:closed true}
    ["version" [:= "1.0"]] ["type" :string] ["eventId" Id] ["tenantId" Id] ["operationId" Id]
    ["occurredAt" [:fn utc]] ["recordedAt" [:fn utc]] ["producer" Ref] ["position" Ordinal]
    ["environmentId" {:optional true} Ref] ["sourceEnvironmentId" {:optional true} Ref]
    ["leaseGeneration" {:optional true} Ordinal] ["payload" :map]]))

(def ^{:private true :stratum 1} registry
  {"sandbox.requested" [:map {:closed true} ["action" Ref] ["requestRef" Ref]
                        ["intentDigest" [:and :string [:re #"\A[0-9a-f]{64}\z"]]] ["policyRevision" Ref]]
   "sandbox.decided" [:map {:closed true} ["decision" [:enum "allow" "deny" "indeterminate"]]
                      ["reasonCode" Ref] ["decisionRef" Ref]]
   "sandbox.transition" [:map {:closed true} ["from" Ref] ["to" Ref]
                         ["revision" [:int {:min 0 :max 9007199254740991}]] ["attemptRef" Ref]]
   "sandbox.verified" [:map {:closed true} ["verifierRef" Ref] ["checkId" Ref]
                       ["status" [:enum "passed" "failed" "unrun"]] ["evidenceRef" Ref]]
   "sandbox.access" [:map {:closed true} ["capability" Ref] ["grantRef" Ref]
                     ["change" [:enum "activate" "withdraw"]] ["result" [:enum "applied" "refused" "unknown"]]]
   "sandbox.cleanup" [:map {:closed true} ["resourceRef" Ref] ["status" [:enum "confirmed" "pending" "unknown"]]
                      ["observationRef" Ref]]
   "sandbox.usage" [:map {:closed true} ["accountingRef" Ref] ["start" [:fn utc]] ["end" [:fn utc]]
                    ["status" [:enum "reported" "estimated" "unknown"]]]})

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} validators (update-vals registry m/validator))
