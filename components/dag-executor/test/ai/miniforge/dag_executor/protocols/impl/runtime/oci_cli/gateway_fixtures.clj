;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-management platform
;; Author: Christopher Lester
;; Line: christopher@miniforge.ai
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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.gateway-fixtures
  "What the model gateway acquisition's tests share: the Claude backend's
   declaration, a governed launch whose env carries a fake value, live
   facts the registry qualifies, and the check that something printed holds
   that value."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.registry :as registry]
   [ai.miniforge.llm.interface :as llm]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} backends
  "`llm/backends` with the Claude backend's `:gateway` map as backends.edn
   declares it, less what the acquisition does not read."
  (assoc-in llm/backends [:claude :gateway]
            {:credential-env "ANTHROPIC_API_KEY"
             :token-env      "ANTHROPIC_AUTH_TOKEN"
             :base-url-env   "ANTHROPIC_BASE_URL"
             :upstream       "https://api.anthropic.com"
             :provider-env   ["CLAUDE_CODE_USE_BEDROCK" "CLAUDE_CODE_USE_VERTEX"]}))

(def ^{:stratum 0} governed
  "A trusted governed launch of Claude whose env carries a fake value,
   with a time limit of 10 minutes, so its gateway has a lifetime."
  {:model-gateway/backend :claude
   :agent-backend         :claude
   :trust-level           :trusted
   :time-limit-ms         600000
   :env                   {"ANTHROPIC_API_KEY" "sk-ant-api03-FAKE-TEST-VALUE-notarealkey0notarealkey0" "KEEP" "kept"}})

(def ^{:stratum 0} qualified-facts
  "Live facts Podman's `:isolated-network-qualified` entry accepts: a
   measured value of each field and the least version (N11-delta-2 §8.1)."
  (let [{:keys [fields accepted min-version]} (registry/flag :podman :isolated-network-qualified)]
    (zipmap fields (map #(if (= :version %) min-version (first (sort (get accepted %)))) fields))))

(defn ^{:stratum 0} code [r] (get-in r [:error :code]))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} holds-value?
  "Whether `x`, printed, holds the fake value anywhere."
  [x]
  (str/includes? (pr-str x) (get-in governed [:env "ANTHROPIC_API_KEY"])))
