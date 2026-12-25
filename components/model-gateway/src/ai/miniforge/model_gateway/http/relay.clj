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
(ns ai.miniforge.model-gateway.http.relay
  "Relays one accepted request to the upstream and its response back to
   the capsule (N11-delta-2 §5.8.6, §5.8.7).

   This is the gateway's HTTP boundary. The upstream client and the
   streams it returns throw on I/O failure, and each catch here turns one
   into the gateway's own `502` or into the end of an interrupted stream.
   The catches are plain `try`: the gateway runs under babashka with no
   slingshot on its classpath (rule 211's first exemption)."
  (:require
   [ai.miniforge.model-gateway.messages :as messages]
   [ai.miniforge.model-gateway.redact :as redact]
   [ai.miniforge.model-gateway.request :as request]
   [ai.miniforge.model-gateway.response :as response]
   [clojure.string :as str])
  (:import
   (java.io ByteArrayInputStream ByteArrayOutputStream IOException InputStream)
   (java.util Arrays)
   (java.util.zip GZIPInputStream InflaterInputStream)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} bodyless-statuses
  "Statuses sent with no body and so no `Content-Length` (RFC 9110 §8.6,
   N11-delta-2 §5.8.7 item 7). http-kit omits the length only for a nil
   body; babashka 1.12's adds `Content-Length: 0` to an empty `204`."
  #{204 304})

(defn ^{:stratum 0} gateway-response
  "The gateway's own response for `reason`: `status`, the reason in
   `X-Miniforge-Egress-Refused`, and catalog text that quotes no upstream."
  [status reason]
  {:status  status
   :headers {"content-type"               "text/plain; charset=utf-8"
             "x-miniforge-egress-refused" (name reason)}
   :body    (messages/t :refused {:reason (name reason)})})

(defn ^{:stratum 0} upstream-request
  "The transport request for accepted `request`: its method, path, query
   and body, sent to the upstream with `request/upstream-headers`."
  [{:keys [declaration upstream value]} {:keys [request-method uri query-string headers body]}]
  {:method  (str/upper-case (name request-method))
   :url     (str upstream uri (when query-string (str "?" query-string)))
   :headers (request/upstream-headers declaration value headers)
   :body    (when body (.readAllBytes ^InputStream body))})

(defn- ^{:stratum 0} read-capped
  "All of `in`, or nil once it holds more than `limit` bytes. Throws on an
   I/O failure, a body cut short included."
  [^InputStream in limit]
  (let [buf (byte-array 16384)
        out (ByteArrayOutputStream.)]
    (loop []
      (let [n (.read in buf)]
        (cond
          (neg? n)                    (.toByteArray out)
          (> (+ (.size out) n) limit) nil
          :else                       (do (.write out buf 0 n) (recur)))))))

(defn- ^{:stratum 0} decoding-stream
  "A stream of `b` decoded from content coding `coding`."
  ^InputStream [coding ^bytes b]
  (let [in (ByteArrayInputStream. b)]
    (case coding
      :identity in
      :gzip     (GZIPInputStream. in)
      :deflate  (InflaterInputStream. in))))

(defn ^{:stratum 0} event-ends
  "The index just past each blank line in `s`, in order. A blank line,
   which ends a server-sent event, is two line ends, each CRLF, LF or a CR
   not followed by LF (WHATWG HTML §9.2.5). A CR at the end of `s` ends its
   line at once, as an SSE parser reads it: an LF that arrives next
   completes that CRLF, and as the first byte of the next text it starts
   no blank line that a parser would not also see."
  [^String s]
  (let [m (re-matcher #"(?:\r\n|\r(?!\n)|\n)(?:\r\n|\r(?!\n)|\n)" s)]
    (loop [ends []]
      (if (.find m) (recur (conj ends (.end m))) ends))))

(defn ^{:stratum 0} event-size
  "The characters of `s` from `from` to `to` that are not CR or LF: the
   size of the event they hold, which `max-event` bounds (N11-delta-2
   §5.8.7 item 4). `s` holds one byte per character, so this counts bytes.
   Without its line ends, an event's size does not depend on the line
   terminator the upstream uses or on where it split its reads."
  [^String s from to]
  (loop [i from n 0]
    (if (< i to)
      (let [c (.charAt s i)]
        (recur (inc i) (if (or (= c \return) (= c \newline)) n (inc n))))
      n)))

(defn ^{:stratum 0} bodyless
  "The response to send for a `bodyless-statuses` `resp`: its status and
   relayed headers, a `304`'s validators included, and a nil body, so
   http-kit writes no length. Its body is not read, and its content
   coding and media type do not matter: a `304` can name a coding it
   does not apply."
  [{:keys [redactor]} {:keys [status headers]}]
  {:status status :headers (response/relayed-headers redactor headers) :body nil})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} buffered
  "Reads `resp`'s body to its end, decodes it and redacts it. Returns
   `[response reason]`: the whole response to send, or a `502` and its
   reason when the body is cut short, too large or undecodable. Nothing
   of a refused body is sent."
  [{:keys [redactor max-body]} {:keys [status headers body]} coding]
  (let [raw   (try (read-capped body max-body) (catch IOException _ ::interrupted))
        plain (when (bytes? raw)
                (try (with-open [in (decoding-stream coding raw)] (read-capped in max-body))
                     (catch IOException _ ::undecodable)))]
    (cond
      (= ::interrupted raw)   [(gateway-response 502 :upstream-interrupted) :upstream-interrupted]
      (= ::undecodable plain) [(gateway-response 502 :response-undecodable) :response-undecodable]
      (nil? plain)            [(gateway-response 502 :response-too-large) :response-too-large]
      :else
      [{:status  status
        :headers (response/relayed-headers redactor headers)
        :body    (redact/latin1->bytes (redact/redact redactor (redact/bytes->latin1 plain)))}
       nil])))

(defn ^{:stratum 1} streamed!
  "Sends `resp` through `send!` in whole events, each redacted as it
   completes (N11-delta-2 §5.8.7 item 4). The current event's bytes are
   held until the blank line that ends it, up to `max-event` bytes.
   Returns nil when the body ends after a whole event, and
   `:upstream-interrupted` when the upstream fails first, an event
   outgrows the bound, or the body ends inside an event: a clean end with
   an unterminated event is not a whole stream. Events are measured in
   order, so the whole events before an oversized one are sent first. An
   interrupted stream drops its partial or oversized event and ends with
   `interrupted-event`. An event's size is `event-size`, its bytes without
   line ends, so one event has one outcome however it was split. Returns
   `:client-closed` when the capsule stops reading, from the response head
   on."
  [{:keys [redactor interrupted-event max-event]} send! {:keys [status headers ^InputStream body]}]
  (if-not (send! {:status status :headers (response/relayed-headers redactor headers)} false)
    :client-closed
    (let [buf        (byte-array 16384)
          send-text! (fn [t close?] (send! (redact/latin1->bytes (redact/redact redactor t)) close?))]
      (loop [pending ""]
        (let [n (try (.read body buf) (catch IOException _ -2))]
          (if (neg? n)
            (if (and (= -1 n) (re-matches #"[\r\n]*" (subs pending (or (last (event-ends pending)) 0))))
              (do (send-text! pending true) nil)
              (do (send! interrupted-event true) :upstream-interrupted))
            (let [text  (str pending (redact/bytes->latin1 (Arrays/copyOf buf (int n))))
                  ends  (event-ends text)
                  whole (take-while (fn [[start end]] (<= (event-size text start end) max-event))
                                    (map vector (cons 0 ends) ends))
                  end   (if (seq whole) (second (last whole)) 0)
                  over? (or (< (count whole) (count ends)) (> (event-size text end (count text)) max-event))]
              (cond
                (and (pos? end) (not (send-text! (subs text 0 end) false)))
                :client-closed

                over?
                (do (send! interrupted-event true) :upstream-interrupted)

                :else
                (recur (subs text end))))))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} relay!
  "Relays accepted `request` with `transport` and sends the response
   through `send!`, http-kit's `send!` on the request's channel. Returns
   `{:status s :reason r}` for the request's evidence line."
  [{:keys [transport] :as ctx} send! request]
  (if-let [resp (try (transport (upstream-request ctx request)) (catch Exception _ nil))]
    (with-open [^InputStream _body (:body resp)]
      (let [{:keys [refusal mode decoding]} (response/plan (:status resp) (:headers resp))]
        (cond
          (bodyless-statuses (:status resp))
          (do (send! (bodyless ctx resp) true)
              {:status (:status resp) :reason nil})

          refusal          (do (send! (gateway-response 502 refusal) true)
                               {:status 502 :reason refusal})
          (= :stream mode) {:status (:status resp) :reason (streamed! ctx send! resp)}
          :else            (let [[r reason] (buffered ctx resp decoding)]
                             (send! r true)
                             {:status (:status r) :reason reason}))))
    (do (send! (gateway-response 502 :upstream-unavailable) true)
        {:status 502 :reason :upstream-unavailable})))
