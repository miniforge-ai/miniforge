;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.audit-sink.conformance.checks
  "What the audit sink checks append, how they tamper, and how they judge
   what they read back. Pure, apart from the tampering hooks a target
   supplies."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} records
  "What each check appends: three, so the chain has a middle and a last."
  [{:conformance/n 1} {:conformance/n 2} {:conformance/n 3}])

(def ^{:stratum 0} later-record
  "What the roundtrip appends after the first restart."
  {:conformance/n 4})

(def ^{:stratum 0} forged-record
  "What a rewritten entry holds instead of its record."
  {:conformance/forged true})

(def ^{:stratum 0} middle-sequence
  "The sequence number of the entry with entries on both sides."
  2)

(def ^{:stratum 0} first-sequence
  "The sequence number of the first entry."
  1)

(def ^{:stratum 0} refused
  "What a tampering hook returns when the target's storage refused the
   change, as a retention lock does. Any other return means it was made."
  :tamper/refused)

(defn ^{:stratum 0} result
  [id passed? detail]
  {:check/id id
   :check/outcome (if passed? :check/passed :check/failed)
   :check/detail detail})

(defn ^{:stratum 0} unrun
  [id]
  {:check/id id
   :check/outcome :check/unrun
   :check/detail {}})

(defn ^{:stratum 0} summary
  "What a check's detail records of `x`: an anomaly's subtype or type, or
   how many entries were read."
  [x]
  (if (anomaly/anomaly? x)
    (or (anomaly/subtype x) (:anomaly/type x))
    (count x)))

(defn ^{:stratum 0} chain-broken?
  "True when `read` is the anomaly `read-range` promises for a chain that
   does not verify: one `anomaly/anomaly?` accepts, of that subtype. Its
   `:chain/fault` is optional detail."
  [read]
  (and (anomaly/anomaly? read)
       (= :anomalies.audit-sink/chain-broken (anomaly/subtype read))))

(defn ^{:stratum 0} read-back?
  "True when `entries` carry `receipts`' numbers and digests, and
   `expected`'s records, in order."
  [receipts expected entries]
  (let [numbering #(select-keys % [:audit/sequence :audit/digest])]
    (and (vector? entries)
         (= (mapv numbering receipts) (mapv numbering entries))
         (= expected (mapv :audit/record entries)))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} last-sequence
  "The sequence number of the newest entry a check appends."
  (count records))

(defn ^{:stratum 1} numbered?
  "True when `receipts` number their records from the first, one apart,
   each with a digest of its own."
  [receipts]
  (let [digests (map :audit/digest receipts)]
    (and (= (range first-sequence (+ first-sequence (count receipts)))
            (map :audit/sequence receipts))
         (every? (every-pred string? seq) digests)
         (apply distinct? digests))))

(defn ^{:stratum 1} before-middle
  "The items of `xs` for the entries before the middle one: what a range
   ending at the middle entry gives back."
  [xs]
  (subvec (vec xs) 0 (dec middle-sequence)))

(defn ^{:stratum 1} rewrite-middle! [rewrite!] (rewrite! middle-sequence forged-record))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} rewrite-last! [rewrite!] (rewrite! last-sequence forged-record))

(defn ^{:stratum 2} delete-newest!
  "Delete every entry after the first, newest first: `refused` when the
   target refused every deletion. A deletion refused and another made
   leave the chain to detect."
  [delete!]
  (let [answers (mapv delete! (range last-sequence first-sequence -1))]
    (when (every? #{refused} answers) refused)))

(comment
  (numbered? [{:audit/sequence 1 :audit/digest "a"} {:audit/sequence 2 :audit/digest "b"}]))
