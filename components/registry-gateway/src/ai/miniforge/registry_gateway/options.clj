;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.registry-gateway.options
  "What a gateway starts with: the caller's options over the shipped
   defaults, checked before anything is allocated."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.registry-gateway.address :as address]
   [ai.miniforge.registry-gateway.messages :as msg]
   [ai.miniforge.registry-gateway.server :as server]
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [malli.core :as m]
   [malli.error :as me]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} header-value
  "What the JDK's HTTP client sends as a header's value: tabs, spaces,
   visible ASCII and the bytes past it, and no line break. Anchored at both
   ends, as `$` also matches before a last line break."
  #"\A[\t\x20-\x7E\x80-\xFF]*\z")

(def ^{:private true :stratum 0} defaults
  "The timeouts, the request limit and the address to listen on that a
   gateway uses unless its options give others. The answer timeout counts
   the upload of a request's body, and apart from it the download of an
   answer's, so it allows for a large layer."
  (delay (edn/read-string (slurp (io/resource "config/registry-gateway/gateway.edn")))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} Options
  "A gateway's options. The registry's address is the URL of its root. The
   host is what clients put before a path: a host, with any port."
  [:map
   [:registry/url [:and :string [:fn {:error/message "must be an http(s) URL of a registry's host, and nothing more"} address/registry-root?]]]
   [:registry/authorization {:optional true} [:re {:error/message "must be a header value: tabs and visible characters, no line break"} header-value]]
   [:registry/connect-timeout-ms pos-int?]
   [:registry/answer-timeout-ms pos-int?]
   [:gateway/max-requests [:int {:min 1 :max server/most-connections}]]
   [:gateway/head-timeout-ms pos-int?]
   [:gateway/own-answer-timeout-ms pos-int?]
   [:gateway/address [:string {:min 1}]]
   [:gateway/port [:int {:min 0 :max address/highest-port}]]
   [:gateway/host {:optional true} [:fn {:error/message "must be a host, with any port, and nothing more"} address/client-host?]]])

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} resolved
  "`options` over the defaults, the registry's URL without a slash at its
   end, or an `:invalid-input` anomaly that says what is wrong. Options
   that are not a map are left for the schema to refuse."
  [options]
  (let [merged (if (map? options) (merge @defaults options) options)]
    (if-let [problems (some-> (m/explain Options merged) me/humanize)]
      (anomaly/anomaly :invalid-input (msg/t :gateway/invalid-options {:problems (pr-str problems)}) {:problems problems})
      (update merged :registry/url str/replace #"/+$" ""))))
