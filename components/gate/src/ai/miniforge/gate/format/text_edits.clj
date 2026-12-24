;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0
(ns ai.miniforge.gate.format.text-edits
  "LSP text edits (`{:range {:start :end} :newText}`, keys as keywords or
   strings) resolved to character spans of a file's content, for the format
   gate. Split out of `gate.format` (rule 210 layer budget)."
  (:require [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} field
  [m k]
  (or (get m k) (get m (name k))))

(defn ^{:stratum 0} line-start-offsets
  [content]
  (loop [idx 0
         starts [0]]
    (if-let [newline-idx (str/index-of content "\n" idx)]
      (recur (inc newline-idx) (conj starts (inc newline-idx)))
      starts)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} position->offset
  [line-starts content position]
  (let [line (long (or (field position :line) 0))
        character (long (or (field position :character) 0))
        line-start (get line-starts line (count content))]
    (min (count content) (+ line-start character))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} text-edit->span
  [line-starts content edit]
  (let [range (field edit :range)]
    {:start (position->offset line-starts content (field range :start))
     :end (position->offset line-starts content (field range :end))
     :text (or (field edit :newText) "")}))

;------------------------------------------------------------------------------ Rich Comment
(comment
  :leave-this-here)
