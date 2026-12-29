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
(ns ai.miniforge.model-gateway.http.relay-test
  (:require
   [ai.miniforge.model-gateway.http.relay :as relay]
   [ai.miniforge.model-gateway.redact :as redact]
   [ai.miniforge.model-gateway.request-test :as fixture]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]])
  (:import
   (java.io ByteArrayOutputStream IOException InputStream)
   (java.util Arrays)
   (java.util.zip DeflaterOutputStream GZIPOutputStream)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} value "sk-ant-api03-FAKE-TEST-VALUE-notarealkey0notarealkey0notarealkey0")

(def ^{:stratum 0} redactor-for
  "`redact/redactor`, memoized: the split tests relay hundreds of times
   with the same value and token."
  (memoize redact/redactor))

(def ^{:stratum 0} interrupted (.getBytes "\n\nevent: error\ndata: {\"type\":\"error\"}\n\n" "UTF-8"))

(defn- ^{:stratum 0} chunks-stream
  "A body that yields `chunks` (strings) one read at a time, then ends, or
   throws as a cut connection does when `cut?`."
  [chunks cut?]
  (let [left (atom (map #(.getBytes ^String % "ISO-8859-1") chunks))]
    (proxy [InputStream] []
      (read
        ([] (throw (UnsupportedOperationException.)))
        ([^bytes buf] (if-let [c (first @left)]
                        (do (swap! left rest)
                            (System/arraycopy c 0 buf 0 (alength ^bytes c))
                            (alength ^bytes c))
                        (if cut? (throw (IOException. "closed")) -1)))
        ([^bytes buf off len] (.read ^InputStream this buf)))
      (close [] nil))))

(defn- ^{:stratum 0} relay
  "Relays a POST through the context `c`; returns `[outcome sends]`."
  [c]
  (let [sends (atom [])
        out   (relay/relay! c
                            (fn [data close?] (swap! sends conj [data close?]) true)
                            {:request-method :post :uri "/v1/messages" :headers fixture/bearer})]
    [out @sends]))

(defn- ^{:stratum 0} text [data] (if (bytes? data) (String. ^bytes data "ISO-8859-1") data))

(defn- ^{:stratum 0} encoded
  "`s` in HTTP content coding `coding`, as ISO-8859-1 text for
   `chunks-stream`. `deflate` is the zlib format (RFC 9110 §8.4.1.2)."
  [coding ^String s]
  (let [b (ByteArrayOutputStream.)]
    (with-open [z (case coding "gzip" (GZIPOutputStream. b) "deflate" (DeflaterOutputStream. b))]
      (.write z (.getBytes s "ISO-8859-1")))
    (String. (.toByteArray b) "ISO-8859-1")))

(def ^{:stratum 0} sse {"content-type" ["text/event-stream"]})

(defn- ^{:stratum 0} events
  "The events of server-sent events text `s`, as the text between blank
   lines with each line end read as LF, trimmed, empty ones left out."
  [s]
  (->> (str/split (str/replace s #"\r\n|\r" "\n") #"\n\n")
       (map str/trim)
       (remove str/blank?)))

(defn ^{:stratum 0} split-points
  "Split positions in `whole` for a form of length `n` at offset `off`: each
   of the form's first and last four bytes, and every seventh between.
   Public for the split sweep in projects/miniforge/test."
  [whole off n]
  (distinct (concat (range 1 (+ off 5))
                    (range off (+ off n) 7)
                    (range (+ off n -4) (count whole)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} streamed-text
  "Relays an event stream of `chunks`, cut after them when `cut?`, through
   the context `make-ctx` builds for the response. Returns the outcome, the
   body text the capsule receives, and the last send."
  [make-ctx chunks cut?]
  (let [[out sends] (relay (make-ctx {:status 200 :headers sse :body (chunks-stream chunks cut?)}))]
    [out (str/join (map (comp text first) (rest sends))) (last sends)]))

(defn ^{:stratum 1} ctx
  "A relay context whose transport answers with `resp`. Public, with
   `streamed-text`, for the split sweep in projects/miniforge/test."
  [resp]
  {:declaration       fixture/declaration
   :upstream          "https://upstream.invalid"
   :value             value
   :max-body          4096
   :max-event         1024
   :redactor          (redactor-for value fixture/token)
   :interrupted-event interrupted
   :transport         (if (fn? resp) resp (constantly resp))})

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-complete-event-stream-passes-byte-for-byte-apart-from-redaction
  (let [events      ["event: a\ndata: {\"x\":1}\n\n" (str "data: " (subs value 0 20))
                     (str (subs value 20) "\n\n") "data: \u00e9\u00ff\n\n"]
        [out sends] (relay (ctx {:status 200 :headers sse :body (chunks-stream events false)}))]
    (is (= {:status 200 :reason nil} out))
    (is (= {:status 200 :headers {"content-type" ["text/event-stream"]}} (ffirst sends)))
    (is (= (redact/redact (redactor-for value fixture/token) (str/join events))
           (str/join (map (comp text first) (rest sends)))))
    (is (= [true] (map second (filter second sends))))))

(deftest ^{:stratum 2} test-a-cut-stream-is-whole-events-ending-with-the-interrupted-event
  (doseq [chunks [["data: one\n\nda" "ta: tw"] ["data: one\r\rda" "ta: tw"] ["data: one\r\n\r" "\nda"]]]
    (let [[out body [last-data close?]] (streamed-text ctx chunks true)]
      (is (= :upstream-interrupted (:reason out)) (pr-str chunks))
      (is (= [interrupted true] [last-data close?]) (pr-str chunks))
      (is (= ["data: one" "event: error\ndata: {\"type\":\"error\"}"] (events body)) (pr-str chunks)))))

(deftest ^{:stratum 2} test-an-event-past-the-bound-ends-the-stream
  (let [big (str "data: " (apply str (repeat 2000 "x")))]
    (doseq [chunks [["data: one\n\n" big]
                    [(str "data: one\n\n" big)]
                    [(str "data: one\n\n" big "\n\ndata: three\n\n")]]]
      (let [[out body] (streamed-text ctx chunks false)]
        (is (= :upstream-interrupted (:reason out)) (str (count (first chunks))))
        (is (= ["data: one" "event: error\ndata: {\"type\":\"error\"}"] (events body))
            "the whole events before it are sent, and nothing of it or after it")))))

(deftest ^{:stratum 2} test-an-unterminated-event-past-the-bound-stops-the-reads
  ;; The held bytes stay within the bound: an event with no end is cut
  ;; once it passes it, not read on until the body ends.
  (let [reads (atom 0)
        body  (proxy [InputStream] []
                (read
                  ([] (int \x))
                  ([b] (.read ^InputStream this b 0 (alength ^bytes b)))
                  ([b off len]
                   (if (< (swap! reads inc) 10000)
                     (let [n (min len 100)] (Arrays/fill ^bytes b (int off) (int (+ off n)) (byte 120)) n)
                     -1)))
                (close [] nil))
        [out] (relay (ctx {:status 200 :headers sse :body body}))]
    (is (= :upstream-interrupted (:reason out)))
    (is (<= @reads 12) "1024 bytes at 100 a read")))

(deftest ^{:stratum 2} test-a-closed-capsule-ends-the-relay-before-any-read
  (let [reads (atom 0)
        body  (proxy [InputStream] []
                (read ([] (swap! reads inc) -1) ([_] (swap! reads inc) -1) ([_ _ _] (swap! reads inc) -1))
                (close [] nil))
        out   (relay/relay! (ctx {:status 200 :headers sse :body body}) (fn [_ _] false)
                            {:request-method :post :uri "/v1/messages" :headers fixture/bearer})]
    (is (= {:status 200 :reason :client-closed} out))
    (is (zero? @reads))))

(deftest ^{:stratum 2} test-a-clean-end-inside-an-event-is-an-interruption
  (let [[out body [last-data close?]] (streamed-text ctx ["data: one\n\n" "data: tw"] false)]
    (is (= :upstream-interrupted (:reason out)))
    (is (= [interrupted true] [last-data close?]))
    (is (= ["data: one" "event: error\ndata: {\"type\":\"error\"}"] (events body))))
  (testing "a trailing line end after the last event is no event"
    (let [[out body] (streamed-text ctx ["data: one\n\n\n"] false)]
      (is (nil? (:reason out)))
      (is (= "data: one\n\n\n" body)))))

(deftest ^{:stratum 2} test-each-line-ending-ends-an-event
  (doseq [chunks [["data: a\r\n\r\n" "data: b\r\n\r\n"]
                  ["data: a\r\r" "data: b\r\r"]
                  ["data: a\r\n\r" "\ndata: b\n\n"]]]
    (let [[out body] (streamed-text ctx chunks false)]
      (is (nil? (:reason out)) (pr-str chunks))
      (is (= (str/join chunks) body) (pr-str chunks)))))

(deftest ^{:stratum 2} test-an-lf-completing-a-sent-cr-is-not-counted-against-the-next-event
  (let [small #(assoc (ctx %) :max-event 7)]
    (doseq [chunks [["data:a\r\r\ndata:bb\r\r"] ["data:a\r\r" "\ndata:bb\r\r"] ["data:a\r\r" "\nda" "ta:bb\r\r"]]]
      (let [[out body] (streamed-text small chunks false)]
        (is (nil? (:reason out)) (pr-str chunks))
        (is (= (str/join chunks) body) (pr-str chunks))))
    (testing "the bound still holds for the event after it"
      (is (= :upstream-interrupted
             (:reason (first (streamed-text small ["data:a\r\r" "\ndata:bbb\r\r"] false))))))))

(deftest ^{:stratum 2} test-blank-lines-between-events-are-not-counted-against-the-next-event
  (let [small #(assoc (ctx %) :max-event 7)]
    (doseq [chunks [["data:a\n\n\n" "data:bb\n\n"]
                    ["data:a\n\n\n\ndata:bb\n\n"]
                    ["data:\r\n\r\n\r\n" "\r\ndata:bb\n\n"]
                    ["\n\ndata:bb\n\n"]
                    ["data:\r\n\r\n\r\n" "data:bb\n" "\n"]]]
      (let [[out body] (streamed-text small chunks false)]
        (is (nil? (:reason out)) (pr-str chunks))
        (is (= (str/join chunks) body) (pr-str chunks))))
    (testing "the bound still holds for the event after them"
      (is (= :upstream-interrupted
             (:reason (first (streamed-text small ["data:a\n\n\n" "data:bbb\n\n"] false))))))))

(deftest ^{:stratum 2} test-one-event-has-one-outcome-wherever-it-is-split
  ;; The bound counts an event's bytes without its line ends (N11-delta-2
  ;; §5.8.7 item 4): 12 here, so `event:a` and `data:` (12) fit and
  ;; `event:a` and `data:x` (13) do not, with any terminator, in two reads
  ;; split at every point.
  (let [small #(assoc (ctx %) :max-event 12)]
    (doseq [eol                  ["\n" "\r\n" "\r"]
            [lines reason]       [[["event:a" "data:"] nil] [["event:a" "data:x"] :upstream-interrupted]]
            :let [whole (str "data:0" eol eol (str/join eol lines) eol eol)]
            cut                  (range 1 (count whole))]
      (let [[out body] (streamed-text small [(subs whole 0 cut) (subs whole cut)] false)]
        (is (= reason (:reason out)) (pr-str whole cut))
        (when-not reason (is (= whole body) (pr-str whole cut)))))))

(deftest ^{:stratum 2} test-a-blank-line-split-across-a-later-read-ends-its-event-once
  ;; Each read is scanned with the 3 bytes before it, and the unfinished
  ;; event's size is carried from read to read (`sse/split-events`).
  ;; `event:a` and `data:x` (13) fit a 13-byte bound and `event:a` and
  ;; `data:xy` (14) do not, wherever the CRLFCRLF after them falls.
  (let [small #(assoc (ctx %) :max-event 13)
        blank "\r\n\r\n"]
    (doseq [[data reason] [["data:x" nil] ["data:xy" :upstream-interrupted]]
            k             (range (inc (count blank)))
            :let [chunks ["event:a\r\nda" (str (subs data 2) (subs blank 0 k)) (str (subs blank k) "data:y\r\n\r\n")]]]
      (testing (str "given " (pr-str chunks) " → " (or reason "relayed whole"))
        (let [[out body] (streamed-text small chunks false)]
          (is (= reason (:reason out)))
          (when-not reason (is (= (str/join chunks) body))))))))

(deftest ^{:stratum 2} test-each-form-split-before-its-last-byte-reaches-the-client-as-the-token
  ;; One split per form, after all of it but its last byte: a relay that
  ;; sent a read before its event ended would send all of the form but one
  ;; byte, where no form matches. The sweep over every split point, a few
  ;; hundred relays, is relay-split-integration-test in projects/miniforge/test.
  (doseq [[k v] (map-indexed vector (remove nil? (redact/forms (.getBytes ^String value "UTF-8"))))
          :let [whole (str "data: x" v "y\n\n")
                i     (+ 7 (count v) -1)]]
    (testing (str "given form " k " of the value split before its last byte → the client gets the token's form")
      (let [[_ body] (streamed-text ctx [(subs whole 0 i) (subs whole i)] false)]
        (is (= (redact/redact (redactor-for value fixture/token) whole) body))
        (is (not (str/includes? body v)))))))

(deftest ^{:stratum 2} test-an-event-reaches-the-client-before-the-next-is-read
  (doseq [[first-event next-event] [["data: one\n\n" "data: two\n\n"]
                                    ["data: one\r\r" "data: two\r\r"]
                                    ["data: one\r\n\r" "\ndata: two\r\n\r\n"]]]
    (let [sends    (atom [])
          seen     (atom nil)
          left     (atom [first-event next-event])
          body     (proxy [InputStream] []
                     (read
                       ([] (throw (UnsupportedOperationException.)))
                       ([^bytes buf]
                        (when (= 1 (count @left)) (reset! seen (mapv (comp text first) @sends)))
                        (if-let [c (first @left)]
                          (let [b (.getBytes ^String c "ISO-8859-1")]
                            (swap! left rest)
                            (System/arraycopy b 0 buf 0 (alength b))
                            (alength b))
                          -1))
                       ([^bytes buf _off _len] (.read ^InputStream this buf)))
                     (close [] nil))]
      (relay/relay! (ctx {:status 200 :headers sse :body body})
                    (fn [data close?] (swap! sends conj [data close?]) true)
                    {:request-method :post :uri "/v1/messages" :headers fixture/bearer})
      (is (= first-event (last @seen)) (pr-str first-event)))))

(deftest ^{:stratum 2} test-a-buffered-body-cut-short-gets-502-and-none-of-the-body
  (doseq [framing [{"content-length" ["100"]} {"transfer-encoding" ["chunked"]}]]
    (let [[out sends] (relay (ctx {:status 200 :headers (assoc framing "content-type" ["application/json"])
                                   :body (chunks-stream ["{\"partial\":" "true"] true)}))]
      (is (= {:status 502 :reason :upstream-interrupted} out))
      (is (= 1 (count sends)))
      (is (not (str/includes? (str (:body (ffirst sends))) "partial"))))))

(deftest ^{:stratum 2} test-buffered-bodies-are-sent-whole-or-refused
  (testing "an error body arrives whole, redacted, with no framing headers"
    (let [[out [[r close?]]] (relay (ctx {:status 401 :headers {"content-length" ["40"]}
                                          :body (chunks-stream [(str "{\"bad\":\"" value "\"}")] false)}))]
      (is (= {:status 401 :reason nil} out))
      (is (= [401 {} (str "{\"bad\":\"" fixture/token "\"}") true]
             [(:status r) (:headers r) (text (:body r)) close?]))))
  (testing "a body over the limit"
    (is (= :response-too-large
           (:reason (first (relay (ctx {:status 200 :headers {}
                                        :body (chunks-stream [(apply str (repeat 5000 "x"))] false)}))))))))

(deftest ^{:stratum 2} test-each-content-coding-is-decoded-and-redacted-or-refused
  (doseq [coding ["gzip" "deflate"]]
    (let [sent  #(relay (ctx {:status 200 :headers {"content-encoding" [coding]} :body (chunks-stream [%] false)}))
          whole (encoded coding (str "{\"echo\":\"" value "\"}"))]
      (testing (str "given a " coding " body that echoes the value → decoded, the value redacted")
        (let [[out [[r close?] :as sends]] (sent whole)]
          (is (= {:status 200 :reason nil} out))
          (is (= [(str "{\"echo\":\"" fixture/token "\"}") true 1] [(text (:body r)) close? (count sends)]))))
      (testing (str "given a " coding " body cut short → 502 response-undecodable, none of it sent")
        (let [[out [[r] :as sends]] (sent (subs whole 0 (quot (count whole) 2)))]
          (is (= {:status 502 :reason :response-undecodable} out))
          (is (= [502 1] [(:status r) (count sends)]))))
      (testing (str "given a body that is not " coding " → 502 response-undecodable")
        (is (= {:status 502 :reason :response-undecodable} (first (sent "not compressed")))))
      (testing (str "given a " coding " body under the cap that decodes past it → 502 response-too-large")
        (let [small (encoded coding (apply str (repeat 5000 "x")))]
          (is (< (count small) 4096))
          (is (= {:status 502 :reason :response-too-large} (first (sent small)))))))))

(deftest ^{:stratum 2} test-a-decoded-body-closes-its-decoder
  (doseq [[label max-body reason] [["read whole" 4096 nil] ["over the cap" 2 :response-too-large]]]
    (let [closed  (atom false)
          decoder (fn [_coding _b]
                    (let [in (java.io.ByteArrayInputStream. (.getBytes "decoded"))]
                      (proxy [InputStream] []
                        (read
                          ([] (.read in))
                          ([^bytes buf] (.read in buf))
                          ([^bytes buf off len] (.read in buf off len)))
                        (close [] (reset! closed true)))))]
      (with-redefs-fn {#'relay/decoding-stream decoder}
        #(let [[out] (relay (assoc (ctx {:status 200 :headers {"content-encoding" ["gzip"]}
                                         :body (chunks-stream ["x"] false)})
                                   :max-body max-body))]
           (is (= reason (:reason out)) label)))
      (is @closed label))))

(deftest ^{:stratum 2} test-a-bodyless-status-is-sent-in-one-closing-send-with-no-body
  (doseq [[status headers] [[204 {"content-length" ["0"]}]
                            [304 {"etag" ["\"v1\""] "cache-control" ["max-age=60"] "content-length" ["12"]}]
                            [304 {"etag" ["\"v2\""] "content-encoding" ["gzip"]}]
                            [304 {"etag" ["\"v3\""] "content-encoding" ["br"]}]
                            [304 {"etag" ["\"v4\""] "content-type" ["text/event-stream"]}]
                            [205 {"content-type" ["text/event-stream"]}]
                            [205 {"content-length" ["0"]}]]]
    (testing (pr-str status headers)
      (let [[out [[r close?] :as sends]] (relay (ctx {:status status :headers headers :body (chunks-stream [] true)}))]
        (is (= {:status status :reason nil} out) "neither decoded, refused for its coding, streamed nor read")
        (is (= [status nil true 1] [(:status r) (:body r) close? (count sends)])
            "one closing send with a nil body, so http-kit writes no length, or 0 for a 205")
        (is (= (dissoc headers "content-length" "content-encoding") (:headers r))
            "the validators stay and the framing and coding go")))))

(deftest ^{:stratum 2} test-upstream-failures-get-the-gateways-own-502
  (is (= {:status 502 :reason :upstream-unavailable}
         (first (relay (ctx (fn [_] (throw (IOException. "upstream text that must not be quoted"))))))))
  (let [[out [[r]]] (relay (ctx {:status 206 :headers {} :body (chunks-stream [] false)}))]
    (is (= {:status 502 :reason :response-partial} out))
    (is (= "response-partial" (get-in r [:headers "x-miniforge-egress-refused"])))))

(deftest ^{:stratum 2} test-the-upstream-request-carries-the-capsules-path-query-and-body
  (let [seen (atom nil)]
    (relay/relay! (ctx (fn [r] (reset! seen r) {:status 204 :headers {} :body (chunks-stream [] false)}))
                  (constantly true)
                  {:request-method :post :uri "/v1/messages" :query-string "beta=true"
                   :headers fixture/bearer
                   :body (java.io.ByteArrayInputStream. (.getBytes "{}"))})
    (is (= {:method "POST" :url "https://upstream.invalid/v1/messages?beta=true"
            :headers {"x-api-key" value} :body "{}"}
           (update @seen :body #(String. ^bytes %)))))
  (testing "a query, even one holding the token, goes upstream unchanged"
    ;; Claude Code 2.1.332 sends `POST /v1/messages?beta=true` (measured).
    ;; The query is the capsule's to send; only evidence must not show it.
    (let [seen  (atom nil)
          query (str "beta=true&t=" fixture/token)]
      (relay/relay! (ctx (fn [r] (reset! seen r) {:status 204 :headers {} :body (chunks-stream [] false)}))
                    (constantly true)
                    {:request-method :post :uri "/v1/messages" :query-string query :headers fixture/bearer})
      (is (= (str "https://upstream.invalid/v1/messages?" query) (:url @seen))))))
