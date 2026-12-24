;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.registry-gateway.options
  "What a gateway starts with: the caller's options over the shipped
   defaults, checked before anything is allocated."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.registry-gateway.messages :as msg]
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [malli.core :as m]
   [malli.error :as me]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} Options
  "A gateway's options. The registry's address is an absolute HTTP(S) URL."
  [:map
   [:registry/url [:re #"^https?://[^/?#]+(/[^?#]*)?$"]]
   [:registry/authorization {:optional true} :string]
   [:registry/connect-timeout-ms pos-int?]
   [:registry/answer-timeout-ms pos-int?]
   [:gateway/address {:optional true} :string]
   [:gateway/port {:optional true} [:int {:min 0 :max 65535}]]
   [:gateway/host {:optional true} :string]])

(def ^{:private true :stratum 0} defaults
  "The timeouts a gateway uses unless its options give others. The answer
   timeout counts the upload of a request's body, so it allows for a large
   layer."
  (delay (edn/read-string (slurp (io/resource "config/registry-gateway/gateway.edn")))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} resolved
  "`options` over the defaults, the registry's URL without a slash at its
   end, or an `:invalid-input` anomaly that says what is wrong."
  [options]
  (let [merged (merge @defaults options)]
    (if-let [problems (some-> (m/explain Options merged) me/humanize)]
      (anomaly/anomaly :invalid-input (msg/t :gateway/invalid-options {:problems (pr-str problems)}) {:problems problems})
      (update merged :registry/url str/replace #"/+$" ""))))
