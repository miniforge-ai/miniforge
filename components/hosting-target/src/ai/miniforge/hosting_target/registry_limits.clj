;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.registry-limits
  "How long the client of an image registry waits, and how much it takes,
   and how long the gateways under test wait, from
   config/hosting-target/registry.edn. Every key is required: the file is
   the only place a limit is set."
  (:require
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} Limits
  "Each limit is a positive whole number."
  [:map
   [:registry-client/deadline-ms pos-int?]
   [:registry-client/answer-bytes pos-int?]
   [:registry/answer-timeout-ms pos-int?]])

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} checked
  "`limits`, a parsed registry.edn. Throws, with the key in the error's
   data, for one that is missing or no positive whole number."
  [limits]
  (m/coerce Limits limits))

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} limits
  "The limits in the shipped file. A bad one stops this namespace loading."
  (checked (edn/read-string (slurp (io/resource "config/hosting-target/registry.edn")))))

;------------------------------------------------------------------------------ Rich Comment
(comment (checked {:registry-client/deadline-ms 0}))
