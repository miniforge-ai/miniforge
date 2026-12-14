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
(ns ai.miniforge.agent.reviewer.combine
  "Combine split reviewer sessions into one result: their parsed reviews
   into one review, and their normalized LLM results into one result."
  (:require
   [ai.miniforge.agent.artifact-session :as artifact-session]
   [ai.miniforge.agent.reviewer.decision :as decision]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} aggregate-cost-usd
  [normalized-results]
  (when-let [costs (seq (keep :cost-usd normalized-results))]
    (reduce + 0M costs)))

(defn- ^{:stratum 0} cost-unreported?
  "True when a split's cost is unknown or only part of it is known: it is
   marked so, or the split ran (it used tokens, or its usage is unknown)
   and reported no cost, the rule `implementer/cost-known?` applies to
   its turns. A backend can report exact usage with no cost, as the HTTP
   backend does when its cost table cannot price the call
   (`cost-estimate/known-estimate`). A split that spent nothing, a
   refused one, is not."
  [{:keys [tokens cost-usd usage-unavailable? cost-unavailable?]}]
  (boolean (or cost-unavailable?
               (and (or usage-unavailable? (and (number? tokens) (pos? tokens)))
                    (not (number? cost-usd))))))

(defn- ^{:stratum 0} combined-review-content
  [review]
  (str "```clojure\n" (pr-str review) "\n```"))

(defn- ^{:stratum 0} normalized-response
  "Return the failed session response when it is a map; otherwise return an empty map."
  [failed]
  (let [response (get failed :response)]
    (if (map? response) response {})))

(defn- ^{:stratum 0} combine-parsed-reviews
  [reviews]
  (let [multiple? (> (count reviews) 1)
        summaries (seq (keep :review/summary reviews))]
    (cond-> {:review/decision (decision/strongest-review-decision reviews)
             :review/issues (vec (mapcat #(get % :review/issues []) reviews))
             :review/out-of-scope-observations
             (vec (mapcat #(get % :review/out-of-scope-observations []) reviews))
             :review/strengths (vec (mapcat #(get % :review/strengths []) reviews))
             :review/summary (if multiple?
                               (if summaries
                                 (str "Split reviewer sessions:\n"
                                      (str/join "\n"
                                                (map-indexed
                                                 (fn [idx summary]
                                                   (str "- Session " (inc idx) ": " summary))
                                                 summaries)))
                                 "Split reviewer sessions completed.")
                               (or (first summaries) "Review completed."))}
      (not multiple?) (assoc :review/summary (or (first summaries)
                                                 "Review completed.")))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} combine-normalized-review-results
  "Combine split reviewer calls into one normalized result. Any split session
   that fails to parse or times out keeps the combined result failed; only an
   all-parseable set is merged into a ReviewArtifact. A failed result is
   marked `:usage-unavailable?` when any split is, and `:cost-unavailable?`
   when any split's cost is unreported (`cost-unreported?`), whichever
   split it names."
  [normalized-results]
  (let [tokens (reduce + 0 (map #(or (:tokens %) 0) normalized-results))
        cost-usd (aggregate-cost-usd normalized-results)
        joined-content (str/join "\n\n--- split reviewer session ---\n\n"
                                 (map :content normalized-results))
        ;; A refused Cursor split wins, so no enumeration retry runs Cursor.
        failed (or (first (filter (comp artifact-session/allowlist-refused? :response)
                                  normalized-results))
                   (first (remove :parsed-content normalized-results)))]
    (if failed
      (assoc failed
             :content joined-content
             :tokens tokens
             :cost-usd cost-usd
             :usage-unavailable? (boolean (some :usage-unavailable? normalized-results))
             :cost-unavailable? (boolean (some cost-unreported? normalized-results))
             :response (cond-> (assoc (normalized-response failed)
                                      :tokens tokens)
                         cost-usd (assoc :cost-usd cost-usd)))
      (let [review (combine-parsed-reviews (mapv :parsed-content normalized-results))
            content (combined-review-content review)
            response (cond-> {:success true
                              :success? true
                              :content content
                              :tokens tokens}
                       cost-usd (assoc :cost-usd cost-usd))]
        {:response response
         :content content
         :response-success? true
         :llm-error nil
         :parsed-content review
         :tokens tokens
         :cost-usd cost-usd
         :usable? true}))))
