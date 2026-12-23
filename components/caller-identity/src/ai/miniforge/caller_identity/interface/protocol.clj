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
(ns ai.miniforge.caller-identity.interface.protocol
  "The two identity ports. Miniforge defines and consumes them; an identity adapter
   implements them and owns the identity model behind them. Methods return a value or
   an anomaly. Call them through `ai.miniforge.caller-identity.interface`, which checks
   inputs before the call and outputs after it.")

;------------------------------------------------------------------------------ Layer 0

(defprotocol ^{:stratum 0} Authenticator
  (authenticate [authenticator material]
    "`{:identity/caller id :identity/tenant t :identity/principal p}` when `material`
     proves the caller and the caller may act for the principal it asserts; else an
     anomaly. The tenant is the principal's own: a request never chooses it."))

(defprotocol ^{:stratum 0} Authorizer
  (authorize [authorizer acting action resource]
    "`{:decision/allowed? b :decision/reason kw :decision/policy-revision s}`: whether the
     `acting` context may take `action` on `resource`, and the revision of the acting
     tenant's policy that decided: visible ASCII, 1 to 256 characters."))
