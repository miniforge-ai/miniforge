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
   [malli.error :as me]
   [slingshot.slingshot :refer [try+]])
  (:import
   [java.net URI URISyntaxException]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} registry-root?
  "Whether `url` is an HTTP(S) URL of a host, with any port a number a port
   can be, and nothing else. The gateway serves `/v2/` at its own root, so a
   registry under a path would hand clients addresses it does not serve. A
   login belongs in `:registry/authorization`."
  [url]
  (try+
   (let [uri (URI. url)
         port (.getPort uri)]
     (and (contains? #{"http" "https"} (.getScheme uri)) (some? (.getHost uri)) (or (= -1 port) (< 0 port 65536))
          (contains? #{"" "/"} (.getRawPath uri)) (every? nil? [(.getRawQuery uri) (.getRawFragment uri) (.getRawUserInfo uri)])))
   (catch URISyntaxException _ false)))

(def ^{:private true :stratum 0} header-value
  "What the JDK's HTTP client sends as a header's value: tabs, spaces,
   visible ASCII and the bytes past it, and no line break. Anchored at both
   ends, as `$` also matches before a last line break."
  #"\A[\t\x20-\x7E\x80-\xFF]*\z")

(def ^{:private true :stratum 0} defaults
  "The timeouts and the request limit a gateway uses unless its options
   give others. The answer timeout counts the upload of a request's body,
   and apart from it the download of an answer's, so it allows for a large
   layer."
  (delay (edn/read-string (slurp (io/resource "config/registry-gateway/gateway.edn")))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} Options
  "A gateway's options. The registry's address is the URL of its root. The
   host is what clients put before a path: a host, with any port."
  [:map
   [:registry/url [:and :string [:fn {:error/message "must be an http(s) URL of a registry's host, and nothing more"} registry-root?]]]
   [:registry/authorization {:optional true} [:re {:error/message "must be a header value: tabs and visible characters, no line break"} header-value]]
   [:registry/connect-timeout-ms pos-int?]
   [:registry/answer-timeout-ms pos-int?]
   [:gateway/max-requests [:int {:min 1 :max Integer/MAX_VALUE}]]
   [:gateway/head-timeout-ms pos-int?]
   [:gateway/address {:optional true} [:string {:min 1}]]
   [:gateway/port {:optional true} [:int {:min 0 :max 65535}]]
   [:gateway/host {:optional true} [:fn {:error/message "must be a host, with any port, and nothing more"}
                                    #(and (string? %) (not (str/ends-with? % "/")) (registry-root? (str "http://" %)))]]])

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
