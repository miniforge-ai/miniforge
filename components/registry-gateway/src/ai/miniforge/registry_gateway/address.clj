;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.registry-gateway.address
  "What a gateway takes as an address: of its registry, and of itself as
   clients name it."
  (:require
   [clojure.string :as str]
   [slingshot.slingshot :refer [try+]])
  (:import
   [java.net URI URISyntaxException]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} highest-port
  "The highest port TCP has: a port is 16 bits."
  65535)

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} registry-root?
  "Whether `url` is an HTTP(S) URL of a host, with any port a number a port
   can be, and nothing else. The gateway serves `/v2/` at its own root, so a
   registry under a path would hand clients addresses it does not serve. A
   login belongs in `:registry/authorization`."
  [url]
  (try+
    (let [uri (URI. url)
          port (.getPort uri)]
      (and (contains? #{"http" "https"} (.getScheme uri)) (some? (.getHost uri)) (or (= -1 port) (<= 1 port highest-port))
           (contains? #{"" "/"} (.getRawPath uri)) (every? nil? [(.getRawQuery uri) (.getRawFragment uri) (.getRawUserInfo uri)])))
    (catch URISyntaxException _ false)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} client-host?
  "Whether `host` is what a client can put before a path: a host, with any
   port, and nothing more."
  [host]
  (and (string? host) (not (str/ends-with? host "/")) (registry-root? (str "http://" host))))
