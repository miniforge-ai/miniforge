;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.registry-admission.query
  "A URL's query as pairs of decoded text, and back."
  (:require
   [clojure.string :as str])
  (:import
   [java.net URLDecoder URLEncoder]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} decoded
  "`text` with its percent-encoding undone, or nil when it is malformed."
  [text]
  (try
    (URLDecoder/decode ^String text "UTF-8")
    (catch IllegalArgumentException _ nil)))

(defn ^{:stratum 0} text
  "`pairs` as a query with its `?`, or nothing when there are none."
  [pairs]
  (when (seq pairs)
    (str "?" (str/join "&" (map (fn [[k v]] (str k "=" (URLEncoder/encode ^String v "UTF-8"))) pairs)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} pairs
  "`raw-query`'s parameters as decoded pairs, or nil when one is malformed."
  [raw-query]
  (let [found (for [part (remove str/blank? (str/split (or raw-query "") #"&"))
                    :let [[k v] (str/split part #"=" 2)]]
                [(decoded k) (decoded (or v ""))])]
    (when (every? (partial every? some?) found)
      found)))
