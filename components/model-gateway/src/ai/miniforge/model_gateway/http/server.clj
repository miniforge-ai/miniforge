;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester
;; Line: Founder, Miniforge.ai (project)
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;;
;; Licensed under the Apache License, Version 2.0 (the "License");
;; you may not use this file except in compliance with the License.
;; You may obtain a copy of the License at
;;
;;     http://www.apache.org/licenses/LICENSE-2.0
;;
;; Unless required by applicable law or agreed to in writing, software
;; distributed under the License is distributed on an "AS IS" BASIS,
;; WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
;; See the License for the specific language governing permissions and
;; limitations under the License.
(ns ai.miniforge.model-gateway.http.server
  "The gateway's listener and upstream client: http-kit on one port for
   the capsule, `java.net.http` to the upstream (N11-delta-2 §5.8.2,
   §5.8.6). Refusals and local routes are answered at once; an accepted
   request is relayed on its own thread."
  (:require
   [ai.miniforge.model-gateway.http.relay :as relay]
   [ai.miniforge.model-gateway.request :as request]
   [clojure.string :as str]
   [org.httpkit.server :as hk])
  (:import
   (java.net URI)
   (java.net.http HttpClient HttpClient$Redirect HttpRequest
                  HttpRequest$BodyPublishers HttpResponse HttpResponse$BodyHandlers)
   (java.time Duration)))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} http-client
  "An upstream client that verifies certificates against the JDK's system
   roots, as the JDK's default does, and follows no redirect."
  ^HttpClient []
  (-> (HttpClient/newBuilder)
      (.followRedirects HttpClient$Redirect/NEVER)
      (.connectTimeout (Duration/ofSeconds 30))
      (.build)))

(defn ^{:stratum 0} java-transport
  "A transport over `client`: sends a request map and returns the
   response's status, headers (HTTP/2 pseudo-headers left out) and body
   stream. Throws on any failure to get a response."
  [^HttpClient client]
  (fn [{:keys [method url headers body]}]
    (let [builder   (HttpRequest/newBuilder (URI. url))
          publisher (if body
                      (HttpRequest$BodyPublishers/ofByteArray body)
                      (HttpRequest$BodyPublishers/noBody))]
      (doseq [[k v] headers] (.header builder k v))
      (let [^HttpResponse resp (.send client (.build (.method builder method publisher))
                                      (HttpResponse$BodyHandlers/ofInputStream))]
        {:status  (.statusCode resp)
         :headers (into {}
                        (comp (remove #(str/starts-with? (key %) ":"))
                              (map (fn [[k v]] [k (vec v)])))
                        (.map (.headers resp)))
         :body    (.body resp)}))))

(defn- ^{:stratum 0} evidence-entry
  "One request's evidence line (§5.8.10): the route's evidence name, the
   status, the reason and the duration; no header, body, query, token or
   value."
  [routes req {:keys [status reason]} start-ns]
  {:route  (request/route-label routes req)
   :status status
   :reason (some-> reason name)
   :ms     (quot (- (System/nanoTime) start-ns) 1000000)})

(defn- ^{:stratum 0} relayed!
  "Relays `req` on channel `ch` and returns its evidence outcome. A relay
   that fails inside the gateway (§7.1 `gateway-error`) gets a `502` when
   nothing was sent yet; once a response is under way it gets the
   `:stream-interrupted` event and close, so an open stream never looks
   complete. The catch is plain `try` for the reason `relay` gives."
  [ctx ch req]
  (let [sent  (atom nil)
        send! (fn [data close?]
                (swap! sent #(or % (:status data)))
                (hk/send! ch data close?))]
    (try (relay/relay! ctx send! req)
         (catch Throwable _
           (let [status @sent]
             (hk/send! ch (if status (:interrupted-event ctx) (relay/gateway-response 502 :gateway-error)) true)
             {:status (or status 502) :reason :gateway-error})))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} handler
  "The http-kit handler for relay context `ctx`. `log!` receives each
   request's evidence entry. A declared `:local` route is answered at once
   (§5.8.5); an accepted request is relayed on its own thread."
  [{:keys [declaration token] :as ctx} log!]
  (fn [req]
    (let [start                   (System/nanoTime)
          done!                   #(log! (evidence-entry (:routes declaration) req % start))
          {:keys [refusal route]} (request/check declaration token req)]
      (cond
        refusal        (do (done! {:status 403 :reason refusal})
                           (relay/gateway-response 403 refusal))
        (:local route) (do (done! (:local route)) (:local route))
        :else          (hk/as-channel req {:on-open (fn [ch] (future (done! (relayed! ctx ch req))))})))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} start!
  "Starts the gateway on `port` at address `bind`: every interface under
   `:standard`, whose sidecar has only the gateway network, and the
   internal address under `:restricted` (§5.8.2). Returns a function that
   stops it."
  [ctx log! {:keys [port max-body]} bind]
  (hk/run-server (handler ctx log!)
                 {:ip bind :port port :max-body max-body :server-header nil}))
