;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.registry-gateway.core
  "The registry port (hosting-target contract, need 2) over a registry that
   only this gateway can reach. The gateway issues the credentials and checks
   each request itself, so a revoked one is refused from the next request."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.registry-admission.interface :as admission]
   [ai.miniforge.registry-gateway.forward :as forward]
   [ai.miniforge.registry-gateway.messages :as msg]
   [ai.miniforge.registry-gateway.options :as options]
   [ai.miniforge.registry-gateway.server :as server]
   [ai.miniforge.registry-scope.interface.protocol :as protocol]
   [clojure.string :as str]
   [slingshot.slingshot :refer [try+]])
  (:import
   [java.io IOException InputStream]
   [java.net HttpURLConnection]
   [java.net.http HttpClient HttpRequest$BodyPublishers]
   [java.util.concurrent ExecutorService]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} unreachable [host]
  (anomaly/anomaly :unavailable (msg/t :registry/unreachable) {:registry/host host}))

(defn- ^{:stratum 0} version-request
  [registry]
  (forward/request-to registry "GET" admission/version-path (HttpRequest$BodyPublishers/noBody) []))

(defn- ^{:stratum 0} stop-all!
  [stop-server! ^HttpClient client ^ExecutorService timer]
  (stop-server!)
  (.shutdownNow client)
  (.shutdownNow timer))

(defn ^{:stratum 0} advertised
  "How a client names `address` and `port`: an IPv6 address in brackets."
  [address port]
  (str (cond->> address (and (str/includes? address ":") (not (str/starts-with? address "["))) (format "[%s]")) ":" port))

(defn ^{:stratum 0} stop!
  "Stop serving, which ends every credential: they are held nowhere else."
  [{:keys [serving? stop-server!]}]
  (reset! serving? false)
  (stop-server!)
  nil)

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} registry-ready?
  "True when the registry answers the gateway as one that takes its requests."
  [client registry]
  (when-let [answer (forward/ask! client (version-request registry))]
    (.close ^InputStream (.body answer))
    (= HttpURLConnection/HTTP_OK (.statusCode answer))))

(defrecord ^{:stratum 1} Gateway [host clock issued serving? ready? stop-server!]
  protocol/RegistryScope
  (issue! [_ scope]
    (if @serving?
      (admission/issue! issued host scope (clock))
      (unreachable host)))
  (revoke! [_ credential-id]
    (admission/revoke! issued credential-id)
    {:revocation/status (if @serving? :applied :uncertain)})
  (probe [_]
    (if (and @serving? (ready?)) {:registry/host host} (unreachable host))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} start!
  "Serve the registry that `options` names, and return the gateway, or an
   anomaly when the options are not valid or its address cannot be served.
   Nothing is allocated for options that are not valid. `clock` returns the
   time, an Instant."
  [options clock]
  (let [resolved (options/resolved options)
        {:gateway/keys [address port host]} resolved]
    (if (anomaly/anomaly? resolved)
      resolved
      (let [issued (atom {})
            client (forward/client resolved)
            timer (forward/timer)
            registry (select-keys resolved [:registry/url :registry/authorization :registry/answer-timeout-ms])
            context {:issued issued :clock clock :client client :registry registry :timer timer}]
        (try+
          (let [{:server/keys [port stop!]} (server/listen! address port resolved context)
                ready? (partial registry-ready? client registry)]
            (->Gateway (or host (advertised address port)) clock issued (atom true) ready? (partial stop-all! stop! client timer)))
          (catch IOException _
            (.shutdownNow ^HttpClient client)
            (.shutdownNow timer)
            (anomaly/anomaly :unavailable (msg/t :gateway/not-served) {:gateway/address address :gateway/port port})))))))
