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
(ns ai.miniforge.worker-model.schema
  "Closed values for the first, text-only model invocation, and the readiness
   probe's settings."
  (:require
   [ai.miniforge.agent-environment.interface :as environment]
   [ai.miniforge.agent-worker.interface :as worker]
   [ai.miniforge.tenancy.interface :as tenancy]
   [clojure.string :as str])
  (:import [java.nio.charset StandardCharsets]
           [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} nonblank [:and :string [:fn (complement str/blank?)]])

(def ^{:stratum 0} current-lease
  [:map {:closed true}
   [:model/lease environment/Lease]
   [:model/expires-at [:fn #(instance? Instant %)]]])

(def ^{:stratum 0} authenticated
  [:map {:closed true}
   [:model/audience [:= :worker/codex-model]]
   [:model/acting tenancy/ActingContext]
   [:model/invocation-grant-id :uuid]
   [:model/context-sha256 {:optional true} [:re #"\A[0-9a-f]{64}\z"]]
   [:model/binding worker/Binding]])

(defn ^{:stratum 0} utf8-text? [x]
  (and (string? x) (.canEncode (.newEncoder StandardCharsets/UTF_8) ^String x)))

(def ^{:stratum 0} ports
  [:map {:closed true}
   [:effect-directory :string]
   [:authenticate! fn?]
   [:admit! {:optional true} fn?]
   [:current-lease! fn?]
   [:current-grant! fn?]
   [:authorize! fn?]
   [:generate! fn?]
   [:clock fn?]])

(def ^{:stratum 0} request
  [:map {:closed true} [:model/effect-id :uuid] [:model/input :string]])

(def ^{:stratum 0} readiness-wait-ms
  "How long a caller may wait for the readiness probe. It blocks that long when
   a ledger does not answer, so at most a minute."
  [:int {:min 1 :max 60000}])

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} readiness-settings
  "`config/worker-model/readiness.edn`."
  [:map {:closed true}
   [:readiness/wait-ms readiness-wait-ms]
   [:readiness/retry-budget-ms pos-int?]
   [:readiness/retry-pause-ms pos-int?]])

(def ^{:stratum 1} profile
  [:map {:closed true}
   [:model/profile [:enum :native-codex :native-codex-responses]]
   [:model/destination [:= :openai/responses]]
   [:model/id nonblank]
   [:model/policy-revision nonblank]
   [:model/max-input-chars pos-int?]])

(def ^{:stratum 1} provider-id [:and nonblank [:fn utf8-text?]])

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} result
  [:map {:closed true}
   [:model/provider-id provider-id]
   [:model/output [:fn utf8-text?]]])

(comment ::native-codex-text-invocation)
