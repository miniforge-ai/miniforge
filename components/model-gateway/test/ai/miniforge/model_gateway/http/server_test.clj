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
(ns ai.miniforge.model-gateway.http.server-test
  (:require
   [ai.miniforge.model-gateway.http.relay :as relay]
   [ai.miniforge.model-gateway.http.server :as server]
   [ai.miniforge.model-gateway.main :as main]
   [ai.miniforge.model-gateway.request-test :as fixture]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [org.httpkit.client :as http]
   [org.httpkit.server :as hk])
  (:import
   (java.io ByteArrayInputStream)
   (java.net ServerSocket)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} interrupted (.getBytes "\n\nevent: error\ndata: {}\n\n" "UTF-8"))

(defn- ^{:stratum 0} handle
  "Runs the handler on `req`; returns `[response logged]`."
  [req]
  (let [logged (atom [])
        resp   ((server/handler {:declaration fixture/declaration :token fixture/token}
                                #(swap! logged conj %) (constantly nil))
                req)]
    [resp @logged]))

(deftest ^{:stratum 0} test-an-upstream-that-sends-no-headers-in-time-fails-the-transport
  ;; A listener that accepts and never answers; the wait for headers ends
  ;; at the timeout, which the relay answers as `upstream-unavailable`. On
  ;; a loaded JVM the connect itself can outlast 30 ms, and the JDK then
  ;; throws the subclass HttpConnectTimeoutException.
  (with-open [listener (java.net.ServerSocket. 0 1 (java.net.InetAddress/getLoopbackAddress))]
    (let [send!  (server/java-transport (server/http-client) 30)
          thrown (try (send! {:method "POST" :url (str "http://127.0.0.1:" (.getLocalPort listener) "/v1/messages")
                              :headers {} :body (.getBytes "{}" "UTF-8")})
                      nil
                      (catch Exception e e))]
      (is (instance? java.net.http.HttpTimeoutException thrown) (pr-str (some-> thrown class .getName))))))

(defn- ^{:stratum 0} block-until-interrupted
  "Blocks the calling thread until it is interrupted, then throws
   `InterruptedException`, as a wait on an upstream that never answers does."
  []
  (.await (java.util.concurrent.CountDownLatch. 1)))

(defn- ^{:stratum 0} accepted
  "Runs the handler on an accepted request whose relay is `relay-fn`, with
   the channel's callbacks driven by `drive` (given on-open and on-close).
   A closing send and a close call on-close, as http-kit's do. Returns the
   evidence entries logged once the handler has returned and its relay
   thread has ended, each thread waited on for up to a second, with
   metadata `:closes`, the number of closing sends and closes. A
   `start-relay!` the caller redefines still runs."
  [relay-fn drive]
  (let [logged    (atom [])
        callbacks (atom nil)
        closes    (atom 0)
        threads   (atom [])
        start     @#'server/start-relay!]
    (with-redefs [hk/as-channel       (fn [_req cbs] (reset! callbacks cbs) (drive cbs) {:status 200})
                  hk/send!            (fn [ch _data close?]
                                        (when close? (swap! closes inc) ((:on-close @callbacks) ch :server-close))
                                        true)
                  hk/close            (fn [ch] (swap! closes inc) ((:on-close @callbacks) ch :server-close) true)
                  relay/relay!        relay-fn
                  server/start-relay! (fn [state f] (start state f) (swap! threads conj (:thread @state)))]
      ((server/handler {:declaration fixture/declaration :token fixture/token}
                       #(swap! logged conj %) (constantly nil))
       {:request-method :post :uri "/v1/messages" :headers fixture/bearer})
      ;; Every entry is written by the handler or its relay thread, so none
      ;; can come after the thread ends.
      (doseq [^Thread t @threads] (.join t 1000))
      (with-meta @logged {:closes @closes}))))

(deftest ^{:stratum 0} test-an-accepted-request-is-relayed-with-its-query-and-logged-without-it
  ;; Claude Code 2.1.332 sends `POST /v1/messages?beta=true`; a capsule can
  ;; put the token in the query, and the evidence line must not show it.
  (let [logged (promise)
        seen   (atom nil)
        query  (str "beta=true&t=" fixture/token)]
    (with-redefs [hk/as-channel (fn [_req {:keys [on-open]}] (on-open ::channel) {:status 200})
                  relay/relay!  (fn [_ctx _send! req] (reset! seen req) {:status 200 :reason nil})]
      ((server/handler {:declaration fixture/declaration :token fixture/token} #(deliver logged %) (constantly nil))
       {:request-method :post :uri "/v1/messages" :query-string query :headers fixture/bearer})
      (let [entry (deref logged 5000 nil)]
        (is (= {:route "POST /v1/messages" :status 200 :reason nil} (dissoc entry :ms)))
        (is (not (str/includes? (pr-str entry) (subs fixture/token 0 8))))
        (is (= query (:query-string @seen)))))))

(deftest ^{:stratum 0} test-a-send-the-capsule-closed-first-is-a-disconnect
  ;; http-kit rejects a send on a channel the client closed and runs the
  ;; close callback after releasing its lock, so the callback can arrive
  ;; after the gateway's own closing send.
  (doseq [[label results reason] [["the closing send rejected" [false] "client-closed"]
                                  ["a send after the gateway's own close" [true false] nil]]]
    (let [logged    (promise)
          callbacks (atom nil)
          left      (atom results)]
      (with-redefs [hk/as-channel (fn [_req cbs] (reset! callbacks cbs) ((:on-open cbs) ::channel) {:status 200})
                    hk/send!      (fn [_ch _data _close?] (let [r (first @left)] (swap! left rest) r))
                    relay/relay!  (fn [_ctx send! _req]
                                    (doseq [_ results] (send! {:status 200 :body "x"} true))
                                    ((:on-close @callbacks) ::channel :client-close)
                                    {:status 200 :reason nil})]
        ((server/handler {:declaration fixture/declaration :token fixture/token} #(deliver logged %) (constantly nil))
         {:request-method :post :uri "/v1/messages" :headers fixture/bearer})
        (is (= reason (:reason (deref logged 1000 nil))) label)))))

(deftest ^{:stratum 0} test-drain-writes-the-count-once-every-request-has-its-line
  (testing "nothing in flight: the drained line at once"
    (let [logged (atom [])]
      (is (true? (server/drain! (atom {:started 2 :written 2}) #(swap! logged conj %) 1000)))
      (is (= [{:model-gateway/drained true :model-gateway/requests 2}] @logged))))
  (testing "given a request whose line is written during the first wait → the drained line counts it"
    ;; The tally is unequal on its first read and equal after it.
    (let [logged (atom [])
          reads  (atom 0)
          tally  (reify clojure.lang.IDeref
                   (deref [_] {:started 1 :written (if (= 1 (swap! reads inc)) 0 1)}))]
      (is (true? (server/drain! tally #(swap! logged conj %) 1000)))
      (is (= [{:model-gateway/drained true :model-gateway/requests 1}] @logged))))
  (testing "a request still in flight at the deadline: no drained line"
    (let [logged (atom [])]
      (is (false? (server/drain! (atom {:started 1 :written 0}) #(swap! logged conj %) 1)))
      (is (empty? @logged))))
  (testing "given a request that ends during the last wait, after the deadline → false, no drained line"
    ;; The tally is unequal on its first read and equal after it; the
    ;; second read comes after `drain!`'s own 10 ms wait, past a 1 ms deadline.
    (let [logged (atom [])
          reads  (atom 0)
          tally  (reify clojure.lang.IDeref
                   (deref [_] {:started 1 :written (if (= 1 (swap! reads inc)) 0 1)}))]
      (is (false? (server/drain! tally #(swap! logged conj %) 1)))
      (is (empty? @logged)))))

(deftest ^{:stratum 0} test-a-request-counts-once
  (testing "given a request's count called three times → one line counted"
    (let [tally  (atom {:written 0})
          count! (server/request-count tally)]
      (dotimes [_ 3] (count!))
      (is (= {:written 1} @tally)))))

(deftest ^{:stratum 0} test-counted-counts-each-write-and-swallows-only-an-exception
  (testing "given a write that succeeds → the line counted"
    (let [tally (atom {:written 0})]
      ((server/counted (fn [_] :written) (server/request-count tally)) {})
      (is (= {:written 1} @tally))))
  (testing "given a write that throws an Exception → nil, and the line counted"
    (let [tally (atom {:written 0})]
      (is (nil? ((server/counted (fn [_] (throw (ex-info "FAKE write failure" {}))) (server/request-count tally)) {})))
      (is (= {:written 1} @tally))))
  (testing "given a write that throws an Error → thrown and not counted, for the catch that ends it to count"
    (let [tally (atom {:written 0})]
      (is (thrown? AssertionError
                   ((server/counted (fn [_] (throw (AssertionError. "FAKE error"))) (server/request-count tally)) {})))
      (is (= {:written 0} @tally)))))

(defn- ^{:stratum 0} stderr-of
  "Runs `f` with stderr captured: `System/err`, where http-kit's default
   logger writes, and `*err*`, where `listener-logger` writes, both its root
   for threads with no binding and its binding on this thread. `f` gets the
   writer behind `*err*`, so a callback can read what is written so far.
   Returns `[result text]`."
  [f]
  (let [bytes (java.io.ByteArrayOutputStream.)
        sw    (java.io.StringWriter.)
        pw    (java.io.PrintWriter. sw true)
        old   System/err]
    (System/setErr (java.io.PrintStream. bytes true "UTF-8"))
    (try
      (let [r (with-redefs [*err* pw] (binding [*err* pw] (f sw)))]
        [r (str (.toString bytes "UTF-8") sw)])
      (finally (System/setErr old)))))

(deftest ^{:stratum 0} test-start-counts-each-request-and-each-line-it-tried-to-write
  ;; A line whose write throws is counted, so the drained count exceeds
  ;; the lines release reads (`:count-mismatch`, N11-delta-2 §5.8.10).
  (let [port   (with-open [s (ServerSocket. 0)] (.getLocalPort s))
        url    (str "http://127.0.0.1:" port)
        tally  (atom {:started 0 :written 0})
        logged (atom [])
        stop   (server/start! {:declaration fixture/declaration :token fixture/token}
                              #(if (= 403 (:status %))
                                 (throw (ex-info "FAKE write failure" {}))
                                 (swap! logged conj %))
                              tally {:port port :max-body 1024} "127.0.0.1")]
    (try
      (is (= 204 (:status @(http/request {:method :head :url (str url "/api/hello")}))))
      @(http/request {:method :post :url (str url "/v1/messages")})
      (is (= {:started 2 :written 2} @tally))
      (is (= ["HEAD /api/hello"] (mapv :route @logged)))
      (finally (stop)))))

(deftest ^{:stratum 0} test-a-line-whose-write-throws-still-answers-the-capsule
  (let [port  (with-open [s (ServerSocket. 0)] (.getLocalPort s))
        url   (str "http://127.0.0.1:" port "/")
        tally (atom {:started 0 :written 0})
        stop  (server/start! {:declaration fixture/declaration :token fixture/token}
                             (fn [_] (throw (ex-info "FAKE write failure" {})))
                             tally {:port port :max-body 1024} "127.0.0.1")]
    (try
      (testing "given an evidence write that throws and a refused request → 403, the line counted"
        (is (= 403 (:status @(http/request {:method :post :url (str url "v1/messages")}))))
        (is (= {:started 1 :written 1} @tally)))
      (testing "given an evidence write that throws and a local route → 204"
        (is (= 204 (:status @(http/request {:method :head :url (str url "api/hello")})))))
      (testing "given an evidence write that throws and a relay thread that cannot start → 502"
        (with-redefs-fn {#'server/start-relay! (fn [_state _f] (throw (Error. "FAKE thread failure")))}
          #(is (= 502 (:status @(http/request {:method :post :url (str url "v1/messages")
                                               :headers fixture/bearer :body "{}"}))))))
      (is (= {:started 3 :written 3} @tally))
      (finally (stop)))))

(deftest ^{:stratum 0} test-a-relay-whose-failure-answer-and-close-throw-is-still-counted-once
  ;; Nothing catches on the relay's thread, so without the handler's catch
  ;; around `relayed!` the request would get no line and no count, and
  ;; `drain!` would wait out `:drain-ms`.
  (testing "given a relay, its failure answer and the channel's close that all throw → one gateway-error line, counted once"
    (let [logged (atom [])
          counts (atom 0)
          ended  (promise)]
      (with-redefs-fn {#'hk/as-channel (fn [_req {:keys [on-open]}] (on-open ::channel) {:status 200})
                       #'hk/send!      (fn [_ch _data _close?] (throw (ex-info "FAKE send failure" {})))
                       #'hk/close      (fn [_ch] (throw (ex-info "FAKE close failure" {})))
                       #'relay/relay!  (fn [_ctx _send! _req] (throw (ex-info "FAKE relay failure" {})))}
        (fn []
          ((server/handler {:declaration fixture/declaration :token fixture/token}
                           (server/counted #(swap! logged conj %)
                                           (fn [] (swap! counts inc) (deliver ended true)))
                           (fn [] (swap! counts inc) (deliver ended true)))
           {:request-method :post :uri "/v1/messages" :headers fixture/bearer})
          (deref ended 2000 nil)))
      (is (= 1 @counts))
      (is (= [{:route "POST /v1/messages" :status 502 :reason "gateway-error"}] (map #(dissoc % :ms) @logged))))))

(deftest ^{:stratum 0} test-an-upstream-205-is-sent-whole-with-no-body
  ;; The http-kit in the gateway image, as on the JVM, ends a 205 after its
  ;; head, so a 205 relayed as a stream would be logged as `client-closed`.
  (testing "given an upstream 205 typed as an event stream → 205, Content-Length 0, no body, and a line with no reason"
    (let [port   (with-open [s (ServerSocket. 0)] (.getLocalPort s))
          tally  (atom {:started 0 :written 0})
          logged (atom [])
          ctx    (main/context {:declaration fixture/declaration :upstream "http://127.0.0.1:9"
                                :max-body 1024 :max-event 1024}
                               {:token fixture/token :value "FAKEvalueFAKEvalueFAKEvalue"}
                               (fn [_] {:status  205
                                        :headers {"content-type" ["text/event-stream"]}
                                        :body    (ByteArrayInputStream. (.getBytes "data: x\n\n" "UTF-8"))}))
          stop   (server/start! ctx #(swap! logged conj %) tally {:port port :max-body 1024} "127.0.0.1")]
      (try
        (let [resp @(http/request {:method :post :url (str "http://127.0.0.1:" port "/v1/messages")
                                   :headers fixture/bearer :body "{}"})]
          (is (true? (server/drain! tally (constantly nil) 2000)) "the request has its line")
          (is (= [205 "0"] [(:status resp) (get-in resp [:headers :content-length])]))
          (is (empty? (:body resp)) "the upstream's event is not sent")
          (is (= [{:route "POST /v1/messages" :status 205 :reason nil}] (map #(dissoc % :ms) @logged))))
        (finally (stop))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-request-in-flight-at-stop-writes-its-line-before-the-drained-line
  ;; Stopping http-kit closes a pending channel without waiting for it; its
  ;; `:on-close` interrupts the relay, which still writes its line.
  (let [port    (with-open [s (ServerSocket. 0)] (.getLocalPort s))
        tally   (atom {:started 0 :written 0})
        logged  (atom [])
        log!    #(swap! logged conj %)
        waiting (promise)
        ctx     {:declaration fixture/declaration :token fixture/token :upstream "http://127.0.0.1:9"
                 :value "FAKEvalueFAKEvalueFAKEvalue"
                 :transport (fn [_] (deliver waiting true) (block-until-interrupted) (throw (ex-info "FAKE" {})))}
        stop    (server/start! ctx log! tally {:port port :max-body 1024} "127.0.0.1")]
    (try
      (http/request {:method :post :url (str "http://127.0.0.1:" port "/v1/messages")
                     :headers fixture/bearer :body "{}"})
      (is (deref waiting 2000 false) "the request is in flight")
      (stop)
      (is (true? (server/drain! tally log! 2000)))
      (is (= [{:route "POST /v1/messages" :status 502 :reason "client-closed"}
              {:model-gateway/drained true :model-gateway/requests 1}]
             (map #(dissoc % :ms) @logged)))
      (finally (stop)))))

(defn- ^{:stratum 1} refused-at-boundary
  "Starts the gateway with `log!`, sends a refused request whose path holds
   the fake token, and stops it. Returns `[status tally stderr
   stderr-when-counted]`, the last being what `*err*` held when the request
   was counted."
  [log!]
  (let [port     (with-open [s (ServerSocket. 0)] (.getLocalPort s))
        tally    (atom {:started 0 :written 0})
        at-count (promise)
        [status text]
        (stderr-of (fn [sw]
                     (add-watch tally ::at-count (fn [_ _ old new]
                                                   (when (< (:written old) (:written new)) (deliver at-count (str sw)))))
                     (let [stop (server/start! {:declaration fixture/declaration :token fixture/token}
                                               log! tally {:port port :max-body 1024} "127.0.0.1")]
                       (try (:status @(http/request {:method :post
                                                     :url    (str "http://127.0.0.1:" port "/v1/" fixture/token)}))
                            (finally (stop))))))]
    [status @tally text (deref at-count 0 nil)]))

(deftest ^{:stratum 1} test-a-line-the-relay-thread-cannot-build-is-counted-and-never-logged
  (testing "given an accepted request whose evidence line throws on the relay thread → counted once, the path nowhere"
    (let [counts (atom 0)
          ended  (promise)
          [at-count text]
          (stderr-of
           (fn [sw]
            (with-redefs-fn {#'hk/as-channel          (fn [_req {:keys [on-open]}] (on-open ::channel) {:status 200})
                             #'relay/relay!           (fn [_ctx _send! _req] {:status 200 :reason nil})
                             #'server/evidence-entry  (fn [_routes req _outcome _start]
                                                        (throw (ex-info (str "FAKE " (:query-string req)) {})))}
              (fn []
                ((server/handler {:declaration fixture/declaration :token fixture/token}
                                 (fn [_] (deliver ended :logged))
                                 (fn [] (swap! counts inc) (deliver ended (str sw))))
                 {:request-method :post :uri "/v1/messages" :query-string (str "t=" fixture/token)
                  :headers fixture/bearer})
                (deref ended 2000 nil)))))]
      (is (= 1 @counts))
      (is (str/includes? (str at-count) "clojure.lang.ExceptionInfo") "the line is written before the request counts")
      (is (not (str/includes? text fixture/token)) text))))

(deftest ^{:stratum 1} test-http-kits-loggers-name-only-the-exception-class
  (testing "given the options start! passes http-kit → each logger writes the class, never the request"
    (let [opts (atom nil)]
      (with-redefs [hk/run-server (fn [_h o] (reset! opts o) (constantly nil))]
        (server/start! {:declaration fixture/declaration :token fixture/token} identity (atom {}) {:port 0} "127.0.0.1"))
      (doseq [k [:error-logger :warn-logger]]
        (let [[_ text] (stderr-of (fn [_] ((get @opts k) (str "POST /v1/" fixture/token) (ex-info (str "FAKE " fixture/token) {}))))]
          (is (str/includes? text "clojure.lang.ExceptionInfo") (name k))
          (is (not (str/includes? text fixture/token)) (name k)))))))

(deftest ^{:stratum 1} test-a-capsule-disconnect-interrupts-the-relay-and-is-logged-once
  (let [waiting      (promise)
        interrupted? (promise)
        entries      (accepted (fn [_ctx _send! _req]
                                 (try (deliver waiting true) (block-until-interrupted) {:status 200 :reason nil}
                                      (catch InterruptedException _
                                        (deliver interrupted? true)
                                        {:status 502 :reason :upstream-unavailable})))
                               (fn [{:keys [on-open on-close]}]
                                 (on-open ::channel)
                                 (deref waiting 1000 nil)
                                 (on-close ::channel :client-close)))]
    (is (deref interrupted? 1000 false) "the upstream wait is interrupted")
    (is (= [{:route "POST /v1/messages" :status 502 :reason "client-closed"}] (map #(dissoc % :ms) entries)))))

(deftest ^{:stratum 1} test-a-disconnect-before-the-relay-starts-still-interrupts-it
  (let [interrupted? (promise)
        entries      (accepted (fn [_ctx _send! _req]
                                 (try (block-until-interrupted) {:status 200 :reason nil}
                                      (catch InterruptedException _
                                        (deliver interrupted? true)
                                        {:status 502 :reason :upstream-unavailable})))
                               ;; The close lands before the relay's task is recorded.
                               (fn [{:keys [on-open on-close]}]
                                 (on-close ::channel :client-close)
                                 (on-open ::channel)))]
    (is (deref interrupted? 1000 false))
    (is (= ["client-closed"] (map :reason entries)))))

(deftest ^{:stratum 1} test-a-relay-thread-that-cannot-start-still-writes-its-line
  ;; Each request `start!` counts must write a line, or `drain!` waits out
  ;; `:drain-ms` and release reports `:not-drained` for a run that lost none.
  (let [entries (with-redefs-fn {#'server/start-relay! (fn [_state _f] (throw (Error. "FAKE thread failure")))}
                  #(accepted (fn [_ctx _send! _req] {:status 200 :reason nil})
                             (fn [{:keys [on-open]}] (on-open ::channel))))]
    (is (= [{:route "POST /v1/messages" :status 502 :reason "gateway-error"}] (map #(dissoc % :ms) entries)))
    (is (= 1 (:closes (meta entries))) "the capsule gets its 502 and the channel closes")))

(deftest ^{:stratum 1} test-a-failure-answer-that-throws-still-writes-the-line
  (let [entries (with-redefs-fn {#'relay/gateway-response (fn [& _] (throw (ex-info "FAKE answer failure" {})))}
                  #(accepted (fn [_ctx _send! _req] (throw (ex-info "FAKE relay failure" {})))
                             (fn [{:keys [on-open]}] (on-open ::channel))))]
    (is (= [{:route "POST /v1/messages" :status 502 :reason "gateway-error"}] (map #(dissoc % :ms) entries)))
    (is (= 1 (:closes (meta entries))) "the channel closes, so the capsule's request ends")))

(deftest ^{:stratum 1} test-the-gateways-own-close-is-no-disconnect
  (let [entries (accepted (fn [_ctx send! _req]
                            (send! {:status 200 :body "x"} true)
                            {:status 200 :reason nil})
                          (fn [{:keys [on-open]}] (on-open ::channel)))]
    (is (= [{:route "POST /v1/messages" :status 200 :reason nil}] (map #(dissoc % :ms) entries))))
  (testing "nor is the close that ends a failure inside the gateway"
    (doseq [[sends status] [[[] 502] [[[{:status 200 :headers {}} false]] 200]]]
      (let [entries (accepted (fn [_ctx send! _req]
                                (doseq [[data close?] sends] (send! data close?))
                                (throw (IllegalStateException. "a gateway bug")))
                              (fn [{:keys [on-open]}] (on-open ::channel)))]
        (is (= [{:route "POST /v1/messages" :status status :reason "gateway-error"}]
               (map #(dissoc % :ms) entries))
            (str status))))))

(deftest ^{:stratum 1} test-a-first-send-that-throws-gets-the-gateways-502
  ;; http-kit marks the head sent only once it has encoded it, so a send
  ;; that throws first leaves the channel unwritten, and a body-only send
  ;; after it would go out as a 200.
  (testing "given a first send that throws and a fallback http-kit accepts → a closing 502 gateway-error, not the interrupted event"
    (let [out   (atom [])
          calls (atom 0)]
      (with-redefs [hk/send!     (fn [_ch data close?]
                                   (when (= 1 (swap! calls inc))
                                     (throw (IllegalArgumentException. "FAKE unencodable head")))
                                   (swap! out conj [data close?])
                                   true)
                    relay/relay! (fn [_ctx send! _req]
                                   (send! {:status 200 :headers {}} false)
                                   {:status 200 :reason nil})]
        (let [outcome (#'server/relayed! {:interrupted-event interrupted} ::channel {} (atom {}))
              [[resp close?] :as sent] @out]
          (is (= {:status 502 :reason :gateway-error} outcome))
          (is (= 1 (count sent)))
          (is (= [502 "gateway-error" true]
                 [(:status resp) (get-in resp [:headers "x-miniforge-egress-refused"]) close?])))))))

(defn- ^{:stratum 1} fail-after
  "Relays with a relay that sends `sends` and then throws. Returns
   `[outcome channel-sends]`."
  [sends]
  (let [out (atom [])]
    (with-redefs [hk/send!     (fn [_ch data close?] (swap! out conj [data close?]) true)
                  relay/relay! (fn [_ctx send! _req]
                                 (doseq [[data close?] sends] (send! data close?))
                                 (throw (IllegalStateException. "a gateway bug")))]
      [(#'server/relayed! {:interrupted-event interrupted} ::channel {} (atom {})) @out])))

(deftest ^{:stratum 1} test-a-refusal-is-answered-at-once-and-logged-without-headers
  (let [[resp [entry]] (handle {:request-method :post :uri "/v1/messages"
                                :headers {"authorization" "Bearer FAKE-wrong"}})]
    (is (= 403 (:status resp)))
    (is (= "credential-not-issued" (get-in resp [:headers "x-miniforge-egress-refused"])))
    (is (= {:route "POST /v1/messages" :status 403 :reason "credential-not-issued"}
           (dissoc entry :ms)))
    (is (not (str/includes? (pr-str entry) "FAKE-wrong")))))

(deftest ^{:stratum 1} test-a-local-route-is-answered-by-the-gateway-without-a-credential
  (let [[resp [entry]] (handle {:request-method :head :uri "/api/hello" :headers {}})]
    (is (= {:status 204} resp))
    (is (= {:route "HEAD /api/hello" :status 204 :reason nil} (dissoc entry :ms)))))

(deftest ^{:stratum 1} test-evidence-never-holds-the-clients-path-or-method
  (doseq [[method uri label] [[:post (str "/" fixture/token) "unmatched-route"]
                              [:get "/v1/messages" "unmatched-method"]]]
    (let [[_ [entry]] (handle {:request-method method :uri uri :headers fixture/bearer})]
      (is (= label (:route entry)))
      (is (not (str/includes? (pr-str entry) (subs fixture/token 0 8)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-failure-the-handler-throws-ends-at-the-boundary
  (testing "given an Error from the evidence write on a refused request → 500, counted once, the path nowhere"
    (let [[status tally text at-count] (refused-at-boundary (fn [_] (throw (AssertionError. "FAKE error"))))]
      (is (= 500 status))
      (is (= {:started 1 :written 1} tally))
      (is (str/includes? (str at-count) "java.lang.AssertionError") "the line is written before the request counts")
      (is (not (str/includes? text fixture/token)) text)))
  (testing "given an Exception from building the evidence line → 500, counted once, nothing written, the path nowhere"
    (let [logged (atom [])
          [status tally text at-count]
          (with-redefs-fn {#'server/evidence-entry (fn [_routes req _outcome _start]
                                                    (throw (ex-info (str "FAKE " (:uri req)) {})))}
            #(refused-at-boundary (fn [entry] (swap! logged conj entry))))]
      (is (= 500 status))
      (is (= {:started 1 :written 1} tally))
      (is (= [] @logged))
      (is (str/includes? (str at-count) "clojure.lang.ExceptionInfo") "the line is written before the request counts")
      (is (not (str/includes? text fixture/token)) text))))

(deftest ^{:stratum 2} test-a-failure-inside-the-gateway-never-looks-complete
  (testing "before anything is sent: the gateway's own 502"
    (let [[outcome [[resp close?] :as sent]] (fail-after [])]
      (is (= {:status 502 :reason :gateway-error} outcome))
      (is (= 1 (count sent)))
      (is (= [502 "gateway-error" true]
             [(:status resp) (get-in resp [:headers "x-miniforge-egress-refused"]) close?]))))
  (testing "after a stream's headers: the interrupted event, then close"
    (let [[outcome sent] (fail-after [[{:status 200 :headers {}} false]
                                      [(.getBytes "data: one\n\n" "UTF-8") false]])]
      (is (= {:status 200 :reason :gateway-error} outcome))
      (is (= [interrupted true] (last sent))))))
