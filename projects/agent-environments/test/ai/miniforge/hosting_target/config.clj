;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.config
  "EDN configuration accepted by the cluster qualification command."
  (:require [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} NonBlank
  [:and :string [:fn (complement str/blank?)]])

;------------------------------------------------------------------------------ Layer 1

(def ^{:private true :stratum 1} Receiver
  [:map {:closed true}
   [:receiver/host NonBlank]
   [:receiver/port [:int {:min 1 :max 65535}]]])

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} Config
  [:map {:closed true}
   [:target/name [:re #"[A-Za-z0-9][A-Za-z0-9._-]*"]]
   [:target/origin [:enum :target/local :target/owner]]
   [:cluster/server NonBlank]
   [:cluster/settings :map]
   [:cluster/other-class {:optional true} NonBlank]
   [:cluster/allowed {:optional true} [:map-of NonBlank Receiver]]
   [:cluster/refused {:optional true} [:map-of NonBlank Receiver]]
   [:cluster/egress-check-answer-ms {:optional true} pos-int?]])

(comment
  Config)
