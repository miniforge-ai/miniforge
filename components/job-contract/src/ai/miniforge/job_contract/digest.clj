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
(ns ai.miniforge.job-contract.digest
  "Request hashes. A hash covers a request's decoded EDN value, so key
   order, whitespace and other JSON spelling leave it unchanged and array
   order does not. Each kind of request is tagged, so a submit and a
   control never share a hash."
  (:require
   [ai.miniforge.content-hash.interface :as content-hash]
   [clojure.walk :as walk]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} request-tags
  "Tag per request kind. A tag changes only when the hashed form does, so
   a stored hash stays comparable with a retry after an upgrade."
  {:submit  "job-contract/submit-request/v1"
   :control "job-contract/control-request/v1"})

(defn- ^{:stratum 0} exact-number
  "`n`, an integer or a decimal, in the one form its value has however
   JSON spells it. The wire reads 2 as a long but 2.0 and 2e0 as
   BigDecimals, and keeps a decimal's scale. An integral value becomes a
   long when it fits, else a BigInt, the type the wire reads a larger
   integer as; any other decimal loses its trailing zeros."
  [n]
  (let [d (.stripTrailingZeros ^BigDecimal (bigdec n))]
    (if (pos? (.scale d))
      d
      (let [i (.toBigIntegerExact d)]
        (if (< (.bitLength i) 64) (.longValue i) (bigint i))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} spelling-free
  "`request` with every number in its exact form, so a number's JSON
   spelling never moves the hash."
  [request]
  (walk/postwalk #(if (or (integer? %) (decimal? %)) (exact-number %) %) request))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} request-hash
  "Lowercase SHA-256 hex of `request`, a request of `kind`."
  [kind request]
  (if-let [tag (get request-tags kind)]
    (content-hash/content-hash [tag (spelling-free request)])
    (throw (IllegalArgumentException. (str "Unknown request kind: " kind)))))
