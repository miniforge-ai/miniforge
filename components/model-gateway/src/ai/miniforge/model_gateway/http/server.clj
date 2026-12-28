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
   request is relayed on its own thread.

   API surface class 2 (first-party cross-language).
   Wire: the provider's own JSON and SSE protocol, relayed, not defined
   here. A declared `:local` route is answered `204` with no body, and a
   refusal with the gateway's own status and text (§5.8.1, §5.8.5).
   Consumers: the agent CLI in the capsule, which reaches the listener
   through its base-URL variable (§5.8.3).
   Compatibility: it follows the provider's API for the routes the
   backend's declaration lists (§5.8.1).
   Authentication: the run-scoped gateway token, in the declared client
   header (§5.8.3, §5.8.5)."
  (:require
   [ai.miniforge.model-gateway.http.relay :as relay]
   [ai.miniforge.model-gateway.messages :as messages]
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

(def ^{:stratum 0} default-response-timeout-ms
  "How long the upstream has to send a response's headers when the
   configuration gives no `:response-timeout-ms`: ten minutes, since a
   response that is not streamed sends its headers only once the whole
   completion is done."
  600000)

(defn ^{:stratum 0} drain!
  "Waits up to `drain-ms` until every request `tally` saw start has had
   its evidence line written, then writes the drained line with the count
   of request lines written (N11-delta-2 §5.8.10) and returns true. Writes
   nothing and returns false when a request is still in flight at the
   deadline, so release finds no drained line. Each check reads the clock
   before the tally, so a request that ends after the deadline, during
   the last wait, still leaves no drained line."
  [tally log! drain-ms]
  (let [deadline (+ (System/nanoTime) (* drain-ms 1000000))]
    (loop []
      (let [expired?                  (>= (System/nanoTime) deadline)
            {:keys [started written]} @tally]
        (cond
          expired?            false
          (= started written) (do (log! {:model-gateway/drained true :model-gateway/requests written})
                                  true)
          :else               (do (Thread/sleep 10) (recur)))))))

(defn ^{:stratum 0} request-count
  "One request's share of the count `drain!` waits for: a function that
   adds one to `tally`'s `:written` the first time it is called and does
   nothing after. The request counts once, whether its line was written,
   its write failed, or the line was never built."
  [tally]
  (let [counted? (atom false)]
    (fn []
      (when (compare-and-set! counted? false true)
        (swap! tally update :written inc))
      nil)))

(defn ^{:stratum 0} counted
  "`log!` for one request, calling `count!` once the line it tries to
   write is written or its write has failed. A write that throws an
   `Exception` returns nil, so the handler still answers the capsule. The
   drained count then exceeds the lines release reads, which release
   reports as `:count-mismatch`. An `Error` is thrown uncounted: the catch
   that ends it, in `start!` or on the relay thread, writes its
   `listener-logger` line and then counts. The catch is plain `try` for
   the reason `relay` gives."
  [log! count!]
  (fn [entry]
    (try (log! entry)
         (catch Exception _ nil))
    (count!)))

(defn ^{:stratum 0} listener-logger
  "An http-kit `:error-logger` or `:warn-logger` that writes one line on
   stderr, system message `k` naming only the exception's class. http-kit's
   own message names the request's method and path, where a capsule can put
   the token (§5.8.10), so neither it nor the exception's message is
   written."
  [k]
  (fn [_message ex]
    (binding [*out* *err*]
      (println (messages/system k {:class (if ex (.getName (class ex)) "none")})))))

(defn ^{:stratum 0} upstream-http-request
  "The `HttpRequest` for transport request map `r`. Its timeout bounds the
   wait for the response's headers (`timeout-ms`); its expiry throws, which
   the relay answers as `upstream-unavailable`."
  ^HttpRequest [timeout-ms {:keys [method url headers body]}]
  (let [builder (HttpRequest/newBuilder (URI. url))]
    (doseq [[k v] headers] (.header builder k v))
    (-> builder
        (.timeout (Duration/ofMillis timeout-ms))
        (.method method (if body
                          (HttpRequest$BodyPublishers/ofByteArray body)
                          (HttpRequest$BodyPublishers/noBody)))
        (.build))))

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
   complete. A response is under way once http-kit accepts a send. A first
   send that throws while http-kit encodes its head, or that http-kit
   rejects, has written nothing, so a failure after it still gets the
   `502`, never a body-only answer that http-kit would send as a `200`. Every
   send goes through one wrapper, the failure's included, so `state`
   records each close the gateway itself makes (:done?) before http-kit's
   `:on-close` runs. A send http-kit rejects before the gateway
   has closed the response marks the request `:client-closed?`: http-kit
   rejects a send on a channel the client closed, and runs `:on-close`
   only after releasing its lock, so that callback can come after the
   gateway's own close and find :done? set. A failure answer that throws
   too closes the channel, so `relayed!` returns an outcome and the
   request still gets its evidence line; when that close throws as well,
   `relayed!` throws, and `handler` writes the line. The catches are plain
   `try` for the reason `relay` gives."
  [ctx ch req state]
  (let [sent  (atom nil)
        send! (fn [data close?]
                (let [[before] (swap-vals! state #(cond-> % close? (assoc :done? true)))
                      ok?      (hk/send! ch data close?)]
                  (when ok? (swap! sent #(or % (:status data))))
                  (when-not (or ok? (:done? before)) (swap! state assoc :client-closed? true))
                  ok?))]
    (try (relay/relay! ctx send! req)
         (catch Throwable _
           (let [status @sent]
             (try (send! (if status (:interrupted-event ctx) (relay/gateway-response 502 :gateway-error)) true)
                  (catch Throwable _
                    (swap! state assoc :done? true)
                    (hk/close ch)))
             {:status (or status 502) :reason :gateway-error})))))

(defn- ^{:stratum 0} closed-by-client!
  "The channel's `:on-close`: when the capsule closed it before the gateway
   did, marks the request `:client-closed?` and interrupts its relay thread,
   which ends a wait for the upstream's headers or body bytes."
  [state]
  (let [{:keys [done? thread]} (swap! state #(if (:done? %) % (assoc % :client-closed? true)))]
    (when (and thread (not done?)) (.interrupt ^Thread thread))))

(defn- ^{:stratum 0} start-relay!
  "Runs `relay-fn` on its own daemon thread, recorded in `state` so that a
   capsule disconnect can interrupt it. A thread of its own, not a pooled
   one, so a cancelled relay still runs to its evidence line and a late
   interrupt reaches no other request. A close that came before the thread
   was recorded interrupts it once it has started."
  [state relay-fn]
  (let [t (doto (Thread. ^Runnable relay-fn "model-gateway-relay") (.setDaemon true))]
    (swap! state assoc :thread t)
    (.start t)
    (when (:client-closed? @state) (.interrupt t))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} java-transport
  "A transport over `client`: sends a request map and returns the
   response's status, headers (HTTP/2 pseudo-headers left out) and body
   stream. Throws on any failure to get a response, the upstream sending
   no headers within `timeout-ms` included. An interrupt, as when the
   capsule disconnects, ends the wait for headers or for body bytes."
  [^HttpClient client timeout-ms]
  (fn [r]
    (let [^HttpResponse resp (.send client (upstream-http-request timeout-ms r)
                                    (HttpResponse$BodyHandlers/ofInputStream))]
      {:status  (.statusCode resp)
       :headers (into {}
                      (comp (remove #(str/starts-with? (key %) ":"))
                            (map (fn [[k v]] [k (vec v)])))
                      (.map (.headers resp)))
       :body    (.body resp)})))

(defn ^{:stratum 1} handler
  "The http-kit handler for relay context `ctx`. `log!` receives each
   request's evidence entry, exactly one. A declared `:local` route is
   answered at once (§5.8.5); an accepted request is relayed on its own
   thread, which a capsule disconnect interrupts and records as
   `client-closed`. A relay thread that cannot start gets a `502` and its
   line, `gateway-error`, so `drain!` never waits for a request that has
   no relay to write it. When the relay ends, on its own thread where no
   caller catches, or cannot start, a line that cannot be built or written
   gives only the `listener-logger` line, and then `count!`, so the line is
   out before `drain!` can count the request. A relay whose failure
   handling throws in turn, as when closing the channel fails, still gets
   its `gateway-error` line: nothing else catches on the relay's thread,
   where the line would be lost and the thread's stack trace printed."
  [{:keys [declaration token] :as ctx} log! count!]
  (fn [req]
    (let [start                   (System/nanoTime)
          done!                   #(log! (evidence-entry (:routes declaration) req % start))
          finish!                 #(try (done! %)
                                        (catch Throwable t
                                          (try ((listener-logger :listener-error) nil t)
                                               (finally (count!)))))
          {:keys [refusal route]} (request/check declaration token req)]
      (cond
        refusal        (do (done! {:status 403 :reason refusal})
                           (relay/gateway-response 403 refusal))
        (:local route) (do (done! (:local route)) (:local route))
        :else
        (let [state (atom {})]
          (hk/as-channel req {:on-open  (fn [ch]
                                          (try
                                            (start-relay! state
                                                          (fn []
                                                            (let [out (try (relayed! ctx ch req state)
                                                                           (catch Throwable _ ::thrown))]
                                                              (Thread/interrupted)
                                                              (finish! (cond
                                                                         (= ::thrown out)
                                                                         {:status 502 :reason :gateway-error}

                                                                         (:client-closed? @state)
                                                                         (assoc out :reason :client-closed)

                                                                         :else out)))))
                                            (catch Throwable _
                                              (finish! {:status 502 :reason :gateway-error})
                                              (swap! state assoc :done? true)
                                              (hk/send! ch (relay/gateway-response 502 :gateway-error) true))))
                              :on-close (fn [_ch _status] (closed-by-client! state))}))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} start!
  "Starts the gateway on `port` at address `bind`: every interface under
   `:standard`, whose sidecar has only the gateway network, and the
   internal address under `:restricted` (§5.8.2). Counts in `tally` each
   request that starts and, once per request, its evidence line, for
   `drain!`. Whatever a request throws, an `Error` included, ends at this
   boundary as a `500` `gateway-error` with no request detail: its
   `listener-logger` line is written and then the request is counted, with
   no evidence line, so the drained count exceeds the lines release reads
   (`:count-mismatch`). Nothing reaches http-kit, whose loggers would name
   the request's method and path (§5.8.10); its error and warning loggers
   are `listener-logger`s all the same. Returns a function that stops it."
  [ctx log! tally {:keys [port max-body]} bind]
  (let [report! (listener-logger :listener-error)]
    (hk/run-server (fn [req]
                     (swap! tally update :started inc)
                     (let [count! (request-count tally)]
                       (try ((handler ctx (counted log! count!) count!) req)
                            (catch Throwable t
                              (try (report! nil t) (finally (count!)))
                              (relay/gateway-response 500 :gateway-error)))))
                   {:ip bind :port port :max-body max-body :server-header nil
                    :error-logger report! :warn-logger (listener-logger :listener-warning)})))
