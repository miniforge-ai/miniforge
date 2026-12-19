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
(ns ai.miniforge.llm.proxy-connect-test
  "The probe's CONNECT: what a proxy is sent, how its answer is read, and
   that one deadline covers the whole exchange."
  (:require
   [ai.miniforge.llm.proxy-connect :as sut]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]])
  (:import
   (java.io InputStream)
   (java.net InetAddress ServerSocket Socket)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private target-url
  "A URL as `proxy-request-opts` gives it: the port named."
  "https://api.anthropic.com:443/")

(def ^{:stratum 0} ^:private short-timeout-ms
  "A deadline a test waits out."
  40)

(def ^{:stratum 0} ^:private long-timeout-ms
  "A deadline no passing test reaches."
  5000)

(def ^{:stratum 0} ^:private tls-handshake-record
  "The first byte a TLS client sends."
  22)

(defn- ^{:stratum 0} head-lines
  "The request line and headers sent on `socket`."
  [^Socket socket]
  (let [in (io/reader (.getInputStream socket))]
    (vec (take-while seq (repeatedly #(.readLine ^java.io.BufferedReader in))))))

(defn- ^{:stratum 0} send-text [^Socket socket ^String text]
  (doto (.getOutputStream socket)
    (.write (.getBytes text))
    (.flush)))

(defn- ^{:stratum 0} loopback-server
  "A server on a free port of the address that `plain-url` names."
  ^ServerSocket []
  (ServerSocket. 0 1 (InetAddress/getByName "127.0.0.1")))

(defn- ^{:stratum 0} plain-url [port]
  (str "http://127.0.0.1:" port))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} ask
  "Ask a proxy that handles its one connection with `serve`. `url` makes
   the proxy's URL from its port. Returns the response and what `serve`
   returned."
  [serve {:keys [url timeout]}]
  (with-open [server (loopback-server)]
    (let [served (future (with-open [socket (.accept server)] (serve socket)))
          response @(sut/request {:url target-url
                                  :proxy-url (url (.getLocalPort server))
                                  :timeout timeout})]
      {:response response
       :served (deref served long-timeout-ms :still-serving)})))

(defn- ^{:stratum 1} answering
  "Serve a connection by sending `text` once the request is in; returns
   the request's lines."
  [text]
  (fn [socket]
    (let [lines (head-lines socket)]
      (send-text socket text)
      lines)))

(defn- ^{:stratum 1} trickling
  "Send an interim answer, then parts of a status line, with a pause after
   each, until the client goes away."
  [socket]
  (try
    (doseq [part (cons "HTTP/1.1 103 Early Hints\r\n\r\n" (cycle "HTTP/1.1 "))]
      (send-text socket (str part))
      (Thread/sleep (quot short-timeout-ms 4)))
    (catch java.io.IOException _ :client-gone)))

(defn- ^{:stratum 1} flooding
  "Send `opening`, then `more` again and again until the client goes away."
  [opening more]
  (fn [socket]
    (try
      (run! #(send-text socket %) (cons opening (repeat (str/join (repeat 1000 more)))))
      (catch java.io.IOException _ :client-gone))))

(deftest ^{:stratum 1} a-proxy-that-cannot-be-reached-is-an-error-test
  (let [port (with-open [server (loopback-server)] (.getLocalPort server))]
    (is (instance? java.net.ConnectException
                   (:error @(sut/request {:url target-url :proxy-url (plain-url port) :timeout long-timeout-ms}))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} the-proxy-is-asked-for-the-target-test
  (let [url #(str "http://user:secret@127.0.0.1:" %)
        {:keys [response served]} (ask (answering "HTTP/1.1 200 Connection established\r\n\r\n")
                                       {:url url :timeout long-timeout-ms})]
    (is (= {:status 200} response))
    (is (= ["CONNECT api.anthropic.com:443 HTTP/1.1" "Host: api.anthropic.com:443" "User-Agent: miniforge"]
           served)
        "the proxy URL's credentials are not sent")))

(deftest ^{:stratum 2} the-answer-is-read-up-to-its-status-test
  (doseq [[answer status] {"HTTP/1.0 407 Proxy Authentication Required\r\n\r\n" 407
                           "HTTP/1.1 502\r\n\r\n" 502
                           "HTTP/1.1 103 Early Hints\r\nLink: </a>\r\n\r\nHTTP/1.1 100\r\n\r\nHTTP/1.1 200 OK\r\n\r\n" 200
                           "HTTP/1.1 103 Early Hints\r\n\r\nHTTP/1.1 502 Bad Gateway\r\n\r\n" 502
                           "HTTP/1.1 103 Early Hints\r\nLink: </a>" nil
                           "HTTP/1.1 200 OK" nil
                           "HTTP/1.1 2000\r\n\r\n" nil
                           "SSH-2.0-OpenSSH_9.9\r\n" nil
                           "" nil}]
    (testing (pr-str answer)
      (is (= {:status status}
             (:response (ask (answering answer) {:url plain-url :timeout long-timeout-ms})))))))

(deftest ^{:stratum 2} a-proxy-that-never-answers-is-left-at-the-deadline-test
  (is (= {:response {} :served -1}
         (ask (fn [socket]
                (head-lines socket)
                (.read (.getInputStream ^Socket socket)))
              {:url plain-url :timeout short-timeout-ms}))
      "the connection is closed at the deadline"))

(deftest ^{:stratum 2} one-deadline-covers-the-exchange-test
  (testing "a proxy whose every byte comes before the deadline, but whose final status does not"
    (is (= {} (:response (ask trickling {:url plain-url :timeout short-timeout-ms}))))))

(deftest ^{:stratum 2} an-answer-without-end-is-left-test
  (doseq [[endless opening more] [["status line" "HTTP/1.1 200 " "x"]
                                  ["interim header" "HTTP/1.1 103 Early Hints\r\nLink: " "x"]
                                  ["run of interim headers" "HTTP/1.1 103 Early Hints\r\n" "Link: </a>\r\n"]]]
    (testing endless
      (is (= {:response {:status nil} :served :client-gone}
             (ask (flooding opening more) {:url plain-url :timeout long-timeout-ms}))
          "the connection is closed before the deadline"))))

(deftest ^{:stratum 2} an-https-proxy-is-asked-over-tls-test
  (let [{:keys [response served]} (ask (fn [^Socket socket]
                                         (let [in ^InputStream (.getInputStream socket)
                                               opening (.read in)]
                                           (send-text socket "HTTP/1.1 200 OK\r\n\r\n")
                                           opening))
                                       {:url #(str "HTTPS://127.0.0.1:" %) :timeout long-timeout-ms})]
    (is (= tls-handshake-record served) "nothing is sent in the clear")
    (is (str/includes? (str (class (:error response))) "javax.net.ssl")
        "an answer that is not TLS is refused")))
