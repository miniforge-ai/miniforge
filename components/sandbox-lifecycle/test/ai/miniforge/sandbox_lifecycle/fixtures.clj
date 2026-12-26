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
(ns ai.miniforge.sandbox-lifecycle.fixtures)

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} instant "2026-01-01T00:00:00Z")

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} base
  {"version" "1.0" "eventId" (str (random-uuid)) "tenantId" (str (random-uuid))
   "operationId" (str (random-uuid)) "occurredAt" instant "recordedAt" instant
   "position" 1 "producer" "controller"})

(def ^{:stratum 1} payloads
  {"sandbox.requested" {"action" "create" "requestRef" "request" "intentDigest" (apply str (repeat 64 "a"))
                        "policyRevision" "policy-1"}
   "sandbox.decided" {"decision" "deny" "reasonCode" "policy" "decisionRef" "decision"}
   "sandbox.transition" {"from" "queued" "to" "failed" "revision" 0 "attemptRef" "attempt"}
   "sandbox.verified" {"verifierRef" "observer" "checkId" "check" "status" "failed" "evidenceRef" "packet"}
   "sandbox.access" {"capability" "execute" "grantRef" "grant" "change" "withdraw" "result" "applied"}
   "sandbox.cleanup" {"resourceRef" "resource" "status" "pending" "observationRef" "observation"}
   "sandbox.usage" {"accountingRef" "usage" "start" instant "end" "2026-01-01T00:00:01Z" "status" "unknown"}})

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} sample [type]
  (assoc base "type" type "payload" (payloads type)))
