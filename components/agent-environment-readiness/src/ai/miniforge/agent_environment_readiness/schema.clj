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
(ns ai.miniforge.agent-environment-readiness.schema
  "Value schemas the readiness declaration, observed state and verdict share.")

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} max-dns-name-length "The most characters an RFC 1123 subdomain may have." 253)

(def ^{:stratum 0} max-dns-label-length "The most characters an RFC 1035 or RFC 1123 label may have." 63)

(def ^{:stratum 0} dns-label-pattern
  "Regex source for an RFC 1123 label: lowercase letters, digits and inner hyphens, at most 63 characters."
  "[a-z0-9](?:[-a-z0-9]{0,61}[a-z0-9])?")

(def ^{:stratum 0} NonBlank [:re #"\S"])

(def ^{:stratum 0} DnsLabel
  "An RFC 1035 label, as a Service name is. It has no dots, so it can only
   name a Service in the environment's own namespace."
  [:re #"\A[a-z]([-a-z0-9]{0,61}[a-z0-9])?\z"])

(def ^{:stratum 0} NamespaceName "An RFC 1123 label." [:re #"\A[a-z0-9]([-a-z0-9]{0,61}[a-z0-9])?\z"])

(def ^{:stratum 0} service-dns-label
  "The label Kubernetes puts between a Service's namespace and the cluster domain in its DNS name."
  "svc")

(def ^{:stratum 0} Architecture "A platform architecture such as `amd64` or `arm64`." [:re #"\A[a-z0-9]+\z"])

(def ^{:stratum 0} ImageDigest [:re #"\Asha256:[0-9a-f]{64}\z"])

(def ^{:stratum 0} image-path-component
  "Regex source for one repository path component, in the OCI distribution-spec grammar."
  "[a-z0-9]+(?:(?:[._]|__|-+)[a-z0-9]+)*")

(def ^{:stratum 0} Port [:int {:min 1 :max 65535}])

(def ^{:stratum 0} HttpStatus "A status code HTTP defines, 100 through 599." [:int {:min 100 :max 599}])

(def ^{:stratum 0} ExitCode "A process exit status, 0 through 255." [:int {:min 0 :max 255}])

(def ^{:stratum 0} HttpPath
  "An absolute request path. A leading `//` would name a host."
  [:re #"\A/(?!/)[-A-Za-z0-9._~%!$&'()*+,;=:@/?]*\z"])

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} DnsSubdomain
  "An RFC 1123 subdomain as Kubernetes checks object names: at most 253 characters, labels not capped one by one."
  [:and [:string {:max max-dns-name-length}]
   [:re #"\A[a-z0-9]([-a-z0-9]*[a-z0-9])?(\.[a-z0-9]([-a-z0-9]*[a-z0-9])?)*\z"]])

(def ^{:stratum 1} ClusterDns
  "A Service's name in the cluster: `<service>.<namespace>.svc.<cluster domain>`."
  [:and [:string {:max max-dns-name-length}]
   [:re (re-pattern (str "\\A[a-z]([-a-z0-9]{0,61}[a-z0-9])?\\.[a-z0-9]([-a-z0-9]{0,61}[a-z0-9])?\\."
                         (java.util.regex.Pattern/quote service-dns-label)
                         "(?:\\." dns-label-pattern ")+\\z"))]])

(def ^{:stratum 1} ClusterDomain
  "A cluster domain: labels of at most 63 characters, at most 121 in all, so
   `<service>.<namespace>.svc.<domain>` is a DNS name of at most 253."
  [:and [:string {:max (- max-dns-name-length (* 2 max-dns-label-length) (count service-dns-label) (count "..."))}]
   [:re (re-pattern (str "\\A" dns-label-pattern "(?:\\." dns-label-pattern ")*\\z"))]])

(def ^{:stratum 1} PinnedImage
  "A registry-qualified reference pinned to a sha256 digest, a tag optional before it. Each
   registry host label is an RFC 1123 label, and each repository path component is nonempty,
   in the OCI distribution grammar."
  [:re (re-pattern (str "\\A(?:" dns-label-pattern "(?:\\." dns-label-pattern ")+(?::[0-9]+)?"
                        "|" dns-label-pattern ":[0-9]+|localhost)"
                        "/" image-path-component "(?:/" image-path-component ")*"
                        "(?::[A-Za-z0-9_][A-Za-z0-9_.-]{0,127})?@sha256:[0-9a-f]{64}\\z"))])

(def ^{:stratum 1} Argv "The executable, then its arguments." [:and vector? [:cat NonBlank [:* :string]]])

;------------------------------------------------------------------------------ Rich Comment
(comment
  (require '[malli.core :as m])
  (m/validate ClusterDns "api.mf-env-1.svc.cluster.local")
  :rcf)
