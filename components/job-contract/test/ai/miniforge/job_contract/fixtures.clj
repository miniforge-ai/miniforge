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
(ns ai.miniforge.job-contract.fixtures
  "Request bodies as a client sends them: wire data with string keys,
   turned into JSON text. Tenants and workflows are fictional."
  (:require
   [cheshire.core :as json]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} digest (apply str (repeat 64 "b")))

(def ^{:stratum 0} forged-authority-fields
  "Fields a caller might send to claim authority or entitlement that the
   service's ports resolve themselves."
  ["tenant_id" "tenant" "principal_id" "role" "roles" "scopes" "grant" "grants" "entitlements"
   "repositories" "tools" "action" "actions" "approval" "approved" "accepted" "acceptance"])

(defn ^{:stratum 0} submit-body
  "A valid submit body with `overrides` merged in."
  [& {:as overrides}]
  (merge {"api_version" "1.0"
          "workflow"    {"id" "widget-fix" "version" "1.2.0"}
          "inputs"      {"prompt" "Add a health check" "options" {"strict" true "retries" [1 2.5 nil]}}
          "resources"   {"cpu_millicores" 500 "memory_mib" 512}}
         overrides))

(defn ^{:stratum 0} ->json
  [body]
  (json/generate-string body))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} control-body
  "A valid control body of `kind` (a wire string), with `overrides` merged in."
  [kind & {:as overrides}]
  (let [payloads {"cancel"              {"reason" "No longer needed"}
                  "input"               {"value" {"answer" 42}}
                  "approval_decision"   {"decision" "approve"}
                  "acceptance_decision" {"decision" "reject" "reason" "Fails review"}}]
    (merge {"api_version" "1.0"
            "control_id" "1b4e28ba-2fa1-11d2-883f-0016d3cca427"
            "kind"       kind
            "expected"   {"job_revision"    3
                          "approval_id"     "6fa459ea-ee8a-3ca4-894e-db77e160355e"
                          "candidate_hash"  digest
                          "policy_revision" digest}
            "payload"    (get payloads kind)}
           overrides)))
