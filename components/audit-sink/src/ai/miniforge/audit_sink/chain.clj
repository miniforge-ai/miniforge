;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.audit-sink.chain
  "An audit chain: each entry names the digest of the one before, so an
   entry rewritten, missing or moved breaks the next link. Deleted newest
   entries and a rewritten last entry break no link, so `walk` checks the
   chain against a checkpoint kept elsewhere. Pure."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.audit-sink.entry :as entry]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} link-fault
  "Why `text`, read at `sequence`, is not the entry that follows the one
   with digest `previous`; nil when it is."
  [sequence previous text]
  (let [m (some-> text entry/decode)]
    (cond
      (nil? text) :chain/missing
      (nil? m) :chain/unreadable
      (not= sequence (:audit/sequence m)) :chain/misplaced
      (not= previous (:audit/previous m)) :chain/unlinked)))

(defn ^{:stratum 0} checked-entry
  [text]
  (let [m (entry/decode text)]
    (assoc (entry/receipt m) :audit/record (:audit/record m))))

(defn ^{:stratum 0} checkpoint-end
  "A walk's result once it reaches the last entry: the `entries`, when the
   digest of the last, `previous`, is `checkpoint`'s."
  [checkpoint previous entries]
  (if (= previous (:audit/digest checkpoint))
    {:chain/entries entries}
    {:chain/broken-at (get checkpoint :audit/sequence 0) :chain/fault :chain/checkpoint-mismatch}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} walk
  "Entries from the first through `checkpoint`'s sequence (nil: none),
   each linked to the one before and the last matching the checkpoint's
   digest: `{:chain/entries [{:audit/sequence :audit/digest :audit/record}]}`.
   Otherwise `{:chain/broken-at n :chain/fault kw}`, or the anomaly
   `text-at`, a function of a sequence number, returned."
  [text-at checkpoint]
  (let [last-sequence (get checkpoint :audit/sequence 0)]
    (loop [n entry/first-sequence previous nil entries []]
      (if (> n last-sequence)
        (checkpoint-end checkpoint previous entries)
        (let [text (text-at n)
              failed? (anomaly/anomaly? text)
              fault (when-not failed? (link-fault n previous text))
              checked (when-not (or failed? fault) (checked-entry text))]
          (cond
            failed? text
            fault {:chain/broken-at n :chain/fault fault}
            :else (recur (inc n) (:audit/digest checked) (conj entries checked))))))))

(comment
  (walk {1 (entry/encode 1 nil {:event :start})}
        (entry/text-receipt (entry/encode 1 nil {:event :start}))))
