;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.agent.usage
  "What an agent's LLM calls spent, added up for the metrics its result
   reports. A call that left its tokens or cost unreported marks the sum,
   so a lower bound never reads as a measurement.")

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} cost-unreported?
  "True when a call's cost is unknown or only part of it is known: it is
   marked so, or the call ran (it used tokens, or its usage is unknown)
   and reported no cost. A backend can report exact usage with no cost, as
   the HTTP backend does when its cost table cannot price the call
   (`cost-estimate/known-estimate`). A call that spent nothing, a refused
   one, is not."
  [{:keys [tokens cost-usd usage-unavailable? cost-unavailable?]}]
  (boolean (or cost-unavailable?
               (and (or usage-unavailable? (and (number? tokens) (pos? tokens)))
                    (not (number? cost-usd))))))

(defn ^{:stratum 0} with-spend
  "`metrics` with the tokens, cost and markers of `spent`, a [[total]].
   An unknown cost and an unset marker are left out."
  [metrics {:keys [tokens cost-usd usage-unavailable? cost-unavailable?]}]
  (cond-> (assoc metrics :tokens tokens)
    cost-usd (assoc :cost-usd cost-usd)
    usage-unavailable? (assoc :usage-unavailable? true)
    cost-unavailable? (assoc :cost-unavailable? true)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} total
  "What `calls`, normalized LLM results, spent together. A nil call never
   ran. `:cost-usd` is nil when no call reported one."
  [calls]
  (let [costs (seq (keep :cost-usd calls))]
    {:tokens (reduce + 0 (keep :tokens calls))
     :cost-usd (when costs (reduce + 0M costs))
     :usage-unavailable? (boolean (some :usage-unavailable? calls))
     :cost-unavailable? (boolean (some cost-unreported? calls))}))

(comment
  (with-spend {} (total [{:tokens 5 :cost-usd 0.1M} {:tokens 3}])))
