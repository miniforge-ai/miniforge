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
(ns ai.miniforge.job-store.limits
  "Bounds on what a caller names: a scope's depth and the length of its
   elements and of an idempotency key, read from `config/job-store/limits.edn`
   and checked when it loads. Scope elements and keys are visible ASCII, so
   no element is empty, blank or joined to another by a separator."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-contract.interface :as contract]
   [ai.miniforge.job-run.interface :as job-run]
   [ai.miniforge.job-store.refusal :as refusal]
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [malli.core :as m]
   [malli.error :as me]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} resource "config/job-store/limits.edn")

(def ^{:stratum 0} Limits
  "The limits' shape, with outer bounds: a scope at most 16 deep, and a
   scope element or an idempotency key at most 1024 characters. A bound
   past these is refused here, so the patterns built from them always
   compile."
  [:map {:closed true}
   [:scope/max-depth [:int {:min 1 :max 16}]]
   [:scope/max-element-chars [:int {:min 1 :max 1024}]]
   [:submission/max-idempotency-key-chars [:int {:min 1 :max 1024}]]])

(defn ^{:stratum 0} visible-ascii
  "A string of 1 to `max-chars` visible ASCII characters. The bound is
   joined with `str`, not `format`, whose digits follow the default locale."
  [max-chars]
  [:re (re-pattern (str "\\A[\\x21-\\x7E]{1," max-chars "}\\z"))])

(defn ^{:stratum 0} read-limits
  "The limits `source` holds, or an `unreadable-limits` fault when it is
   missing or not EDN. `source` is anything `slurp` reads."
  [source]
  ;; Plain try (rule 211, exemption 1): job-store has no slingshot
  ;; dependency, and this is its only catch.
  (try
    (:job-store/limits (edn/read-string (slurp source)))
    (catch Exception e
      (refusal/refusal :fault :anomalies.job-store/unreadable-limits {:source (str source) :cause (ex-message e)}))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} checked
  "`limits`, or a :fault anomaly when they do not match `Limits`."
  [limits]
  (if (m/validate Limits limits)
    limits
    (refusal/refusal :fault :anomalies.job-store/invalid-limits {:explain (me/humanize (m/explain Limits limits))})))

(defn ^{:stratum 1} shapes
  "The `:scope` and `:submission` schemas under `limits`."
  [{:scope/keys [max-depth max-element-chars] :submission/keys [max-idempotency-key-chars]}]
  (let [scope [:vector {:min 1 :max max-depth} (visible-ascii max-element-chars)]
        idempotency-key (visible-ascii max-idempotency-key-chars)
        submission [:map {:closed true}
                    [:submission/scope scope]
                    [:submission/idempotency-key idempotency-key]
                    [:submission/request-digest contract/Sha256Hex]
                    [:submission/admission job-run/Admission]]]
    {:scope scope
     :idempotency-key idempotency-key
     :submission submission}))

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} loaded
  "The shipped limits, or their load fault."
  (anomaly/let-ok [found (read-limits (io/resource resource))] (checked found)))

(def ^{:stratum 2} shipped
  "`shapes` under the shipped limits, or their load fault."
  (anomaly/let-ok [found (read-limits (io/resource resource))
                   limits (checked found)]
    (shapes limits)))
