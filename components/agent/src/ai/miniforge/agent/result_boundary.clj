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
(ns ai.miniforge.agent.result-boundary
  "Shared result-boundary helpers for agent roles that can receive structured
   outcomes through multiple channels."
  (:require
   [ai.miniforge.llm.interface :as llm]
   [ai.miniforge.response.interface :as response]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} normalize-llm-result
  "Fan in known result channels for an agent turn into one normalized map."
  [{:keys [role response worktree-artifacts artifact fallback-artifact
           parse-response derive-artifact content-fn]}]
  (let [extract-content (or content-fn llm/get-content)
        content (or (extract-content response) "")
        worktree-artifact (when role
                            (get worktree-artifacts role))
        artifact-with-fallback (when (and artifact
                                          fallback-artifact
                                          (map? artifact)
                                          (map? fallback-artifact)
                                          (contains? fallback-artifact :code/files)
                                          (not (contains? artifact :code/files)))
                                 (merge fallback-artifact artifact))
        artifact-source (cond
                          worktree-artifact :worktree-metadata
                          artifact-with-fallback :mcp-with-file-fallback
                          artifact :mcp
                          fallback-artifact :file-fallback
                          :else nil)
        structured-artifact (or worktree-artifact artifact-with-fallback
                                artifact fallback-artifact)
        parsed-content (when parse-response
                         (parse-response content))
        derived-artifact (when derive-artifact
                           (derive-artifact content))]
    {:response response
     :content content
     :response-success? (llm/success? response)
     :llm-error (llm/get-error response)
     :artifact-source artifact-source
     :structured-artifact structured-artifact
     :parsed-content parsed-content
     :derived-artifact derived-artifact
     :tokens (get response :tokens 0)
     ;; The LLM call ran but reported no usage, so :tokens 0 is not a
     ;; measured zero.
     :usage-unavailable? (true? (:usage-unavailable? response))
     :cost-usd (get response :cost-usd)
     ;; The cost covers only part of the call (an empty-stream retry whose
     ;; first or second invocation reported none).
     :cost-unavailable? (true? (:cost-unavailable? response))
     :stop-reason (:stop-reason response)
     :num-turns (:num-turns response)
     :tools-called (get response :tools-called [])
     :usable? (boolean
               (or structured-artifact
                   parsed-content
                   derived-artifact
                   (llm/success? response)))}))

(defn ^{:stratum 0} authoritative-payload
  "Return the canonical payload chosen by the normalized boundary."
  [{:keys [structured-artifact parsed-content derived-artifact]}]
  (or structured-artifact parsed-content derived-artifact))

;------------------------------------------------------------------------------ LLM-timeout classification (normalized boundary)
;;
;; `llm-client/timeout-result` packs an adaptive-timeout reason into the
;; LLM-error's `:timeout` field. The `:type` keyword inside that field is
;; the canonical taxonomy: `:stream-idle`, `:stagnation`, `:hard-limit`,
;; `:network-drop` (PR-B of network-resilience).
;;
;; The reviewer's existing `timeout-only-review?` reads from the PARSED
;; review map, which is nil whenever the LLM call itself errored (no
;; response to parse). The 2026-06-05 dogfood (workflow `adhoc-944448986`)
;; failed at exactly that path — reviewer-LLM stream-idle'd at 360s, no
;; parsed review, the framework's parse-failed branch promoted the
;; timeout text into `:review/blocking-issues` and synthesized a false
;; `:rejected`. These helpers detect the same condition at the BOUNDARY
;; level (the normalized result), so callers can branch on infra timeouts
;; even when the parser produced nothing.
(defn ^{:stratum 0} llm-timeout-type
  "Return the timeout-type keyword from a normalized boundary, or nil if
   the response carries no timeout envelope.

   The LLM-client's `streaming-error-response` packs the timeout reason
   produced by `stream-idle-timeout` / `stagnation-timeout` / etc. into
   the error's `:timeout` field; this helper just pulls the canonical
   `:type` keyword out of it.

   Reads `(:llm-error normalized)` (the map produced by `llm/get-error`)
   for `[:timeout :type]`. Returns nil for non-error responses, for
   error responses without a `:timeout` envelope, and for normalized
   maps where `:llm-error` is missing entirely."
  [normalized]
  (get-in normalized [:llm-error :timeout :type]))

(def ^{:stratum 0} ^:private adaptive-timeout-types
  "The adaptive-timeout `:type`s that mean the LLM call ended WITHOUT producing
   a usable verdict — the provider was reachable but the turn never completed.
   `:network-drop` is excluded: it is connectivity-loss with dedicated
   retry/resume handling (PR-C auto-resumer), not a no-verdict timeout."
  #{:stream-idle :stagnation :hard-limit})

;------------------------------------------------------------------------------ Phase-result-level timeout classification
;;
;; `stream-idle-error?` / `network-drop-error?` / `backend-timeout-error?` read
;; the NORMALIZED BOUNDARY (output of `normalize-llm-result`). The predicates
;; below read PHASE RESULT MAPS — the fully-assembled result returned by a role's
;; invoke-fn (e.g. what `timeout-only-error-result` and `build-review-result`
;; return). Phase-software-factory holds the phase result, not the intermediate
;; normalized map; it needs these predicates to branch on infra-timeout results
;; without reaching into role internals.
;;
;; Lesson from the 2026-06-05 dogfood shape mismatch: `timeout-only-review?`
;; read the PARSED review map, which was nil when the LLM call itself errored —
;; so it never fired on the most common stream-idle path. The same shape drift
;; is prevented here by reading the phase result's structured error paths, not
;; any parsed payload.
(defn- ^{:stratum 0} result-timeout-type
  "Extract the canonical timeout-type keyword from a phase result map using
   a three-path cascade (most-to-least specific):

   1. `[:error :data :timeout :type]` — primary path: `result-boundary/error-response`
      merges the LLM-client's llm-error (including its `:timeout` envelope) into
      `[:error :data]`; this is the standard production shape for any role that
      calls `error-response` / `timeout-only-error-result`.
   2. `[:timeout :type]` — secondary: direct on the result map for alternate error
      shapes that skip the `:error/:data` wrapper.
   3. Message-channel type marker: the same `:timeout/:type` paths as strings (from
      JSON/transit round-trips where keywords serialise to strings), followed by
      the top-level `:error :type` / `:type` field, each checked for known
      timeout-taxonomy substrings.

   Returns the canonical keyword (`:stream-idle`, `:network-drop`, `:stagnation`,
   `:hard-limit`) or nil when no marker is present."
  [result]
  (let [kw-if   (fn [v] (when (keyword? v) v))
        str->kw (fn [v]
                  (when (string? v)
                    (cond
                      (str/includes? v "stream-idle")  :stream-idle
                      (str/includes? v "network-drop") :network-drop
                      (str/includes? v "stagnation")   :stagnation
                      (str/includes? v "hard-limit")   :hard-limit)))
        path1 (get-in result [:error :data :timeout :type])
        path2 (get-in result [:timeout :type])]
    (or (kw-if path1)
        (kw-if path2)
        (str->kw path1)
        (str->kw path2)
        (str->kw (get-in result [:error :type]))
        (str->kw (get-in result [:type])))))

;------------------------------------------------------------------------------ Error / usability helpers
(defn ^{:stratum 0} error-response
  "Build a failure response that preserves the backend error shape plus
   common response metadata for post-mortem."
  ([normalized default-message]
   (error-response normalized default-message {}))
  ([{:keys [llm-error stop-reason num-turns tokens cost-usd usage-unavailable?
            cost-unavailable?]}
    default-message extra]
   (let [error-msg (or (:message llm-error) default-message)
         data (cond-> (merge (or llm-error {}) (:data extra))
                stop-reason (assoc :stop-reason stop-reason)
                num-turns   (assoc :num-turns num-turns))]
     (response/error error-msg
                     (cond-> extra
                       tokens   (assoc :tokens tokens)
                       cost-usd (update :metrics #(assoc (or % {}) :cost-usd cost-usd))
                       usage-unavailable? (update :metrics #(assoc (or % {}) :usage-unavailable? true))
                       cost-unavailable? (update :metrics #(assoc (or % {}) :cost-unavailable? true))
                       (seq data) (assoc :data data))))))

(defn ^{:stratum 0} usable-content?
  "True when the boundary has any structured or parseable outcome."
  [normalized]
  (boolean (:usable? normalized)))

(defn ^{:stratum 0} parse-failed?
  "True when non-blank content produced no structured or parseable payload."
  [{:keys [content structured-artifact parsed-content derived-artifact]}]
  (and (not (str/blank? content))
       (nil? structured-artifact)
       (nil? parsed-content)
       (nil? derived-artifact)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} stream-idle-error?
  "True when the normalized boundary carries an LLM-client adaptive
   timeout of `:type :stream-idle` — i.e. the provider connected but
   stopped producing stream output for the configured idle threshold.

   Distinct from `network-drop-error?` (TCP/TLS reachability lost) and
   from a real LLM rejection (parsed content with `:rejected` verdict).
   Callers should treat this as an INFRA failure — retry from the
   last persisted checkpoint, do not promote into the artifact's
   blocking-issues / repair-request channel."
  [normalized]
  (= :stream-idle (llm-timeout-type normalized)))

(defn ^{:stratum 1} network-drop-error?
  "True when the normalized boundary carries an LLM-client adaptive
   timeout of `:type :network-drop` — the connectivity-lost verdict
   emitted by PR-B's network-monitor after `failure-threshold`
   consecutive probe failures.

   Distinct from `stream-idle-error?` (provider connected, no tokens)
   and from a real LLM rejection. Callers should retry from the last
   persisted checkpoint once connectivity is restored."
  [normalized]
  (= :network-drop (llm-timeout-type normalized)))

(defn ^{:stratum 1} backend-timeout-error?
  "True when the normalized boundary carries ANY adaptive LLM timeout
   (`:stream-idle` / `:stagnation` / `:hard-limit`) — the call timed out before
   the model produced a verdict. Callers (e.g. the reviewer) must treat this as
   an INFRA failure (a backend-timeout verdict to retry / terminate), NOT as a
   parse failure that synthesizes a content `:rejected`. Broader than
   `stream-idle-error?`, which catches only one of the three types."
  [normalized]
  (boolean (adaptive-timeout-types (llm-timeout-type normalized))))

(defn ^{:stratum 1} stream-idle-in-result?
  "True when a phase result map (output of a role's invoke-fn, NOT a normalized
   boundary) carries a stream-idle indicator.

   Uses the three-path cascade in `result-timeout-type`:
   `[:error :data :timeout :type]` → `[:timeout :type]` → message-channel
   string marker containing 'stream-idle'.

   Distinct from `stream-idle-error?`, which reads the normalized boundary
   (result of `normalize-llm-result`). Use this predicate when the consumer
   holds the fully-assembled phase result — e.g. phase-software-factory
   inspecting a reviewer or implementer result for infra-timeout routing —
   not the intermediate normalized map.

   Symmetric twin of `network-drop-in-result?`. Both predicates use the same
   three-path cascade to prevent the shape drift that caused the 2026-06-05
   `timeout-only-review?` mis-classification."
  [result]
  (= :stream-idle (result-timeout-type result)))

(defn ^{:stratum 1} network-drop-in-result?
  "True when a phase result map carries a network-drop indicator.

   Symmetric twin of `stream-idle-in-result?` — same three-path cascade,
   checks for `:network-drop` type. Callers should route to the auto-resumer
   (PR-C) rather than the backend-timeout retry path."
  [result]
  (= :network-drop (result-timeout-type result)))
