;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.config
  "The shapes of the settings that miniforge's own adapters take."
  (:require [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} NonBlank
  [:and :string [:fn (complement str/blank?)]])

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} Receivers
  [:map-of NonBlank
   [:map {:closed true}
    [:receiver/host NonBlank]
    [:receiver/port [:int {:min 1 :max 65535}]]]])

(def ^{:stratum 1} Registry
  [:map {:closed true}
   [:registry/url NonBlank]
   [:registry/login-file {:optional true} NonBlank]])

;; A principal the owner does not trust: credentials only, so its calls
;; still go to the server the provider's settings pin.
(def ^{:stratum 1} Principals
  [:map-of NonBlank
   [:map {:closed true}
    [:kubernetes/kubeconfig {:optional true} NonBlank]
    [:kubernetes/context NonBlank]]])

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} Cluster
  [:map {:closed true}
   [:cluster/server NonBlank]
   [:cluster/settings :map]
   [:cluster/other-class {:optional true} NonBlank]
   [:cluster/other-principals {:optional true} Principals]
   [:cluster/allowed {:optional true} Receivers]
   [:cluster/refused {:optional true} Receivers]
   [:cluster/egress-check-answer-ms {:optional true} pos-int?]])

(comment
  Cluster)
