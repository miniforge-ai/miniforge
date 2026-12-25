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
(ns ai.miniforge.llm.http-backend-cancel-integration-test
  "A direct HTTP backend call stops waiting when the run is cancelled or
   passes its deadline (N11 §2.2), even while the server holds its reply
   mid-body. Here, not in the llm component: it runs a socket server and
   waits for the cancel."
  (:require
   [ai.miniforge.llm.cancellation :as cancellation]
   [ai.miniforge.llm.messages :as msg]
   [ai.miniforge.llm.protocols.impl.llm-client.http-backend :as http-backend]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.net InetAddress ServerSocket Socket]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} hold-mid-body!
  "Serve one request on SERVER: read it, send the status line, headers and
   the first bytes of a 100-byte body, deliver SENT, then hold the
   connection open without sending the rest."
  [^ServerSocket server sent]
  (with-open [^Socket socket (.accept server)]
    (.read (.getInputStream socket) (byte-array 8192))
    (doto (.getOutputStream socket)
      (.write (.getBytes "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 100\r\n\r\n{\"par"))
      (.flush))
    (deliver sent true)
    (Thread/sleep 30000)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} a-cancel-ends-a-request-the-server-holds-test
  (testing "the server stops mid-body; the run's cancel turns true 300 ms
            in; the call returns its :timeout anomaly then, not at the
            600 s idle timeout"
    (with-open [server (ServerSocket. 0 1 (InetAddress/getLoopbackAddress))]
      (let [sent      (promise)
            serving   (future (hold-mid-body! server sent))
            cancel-at (+ (System/currentTimeMillis) 300)
            started   (System/currentTimeMillis)
            call      (future (cancellation/call-with-cancel-signal
                               #(> (System/currentTimeMillis) cancel-at)
                               #(http-backend/http-post-request
                                 (str "http://127.0.0.1:" (.getLocalPort server) "/v1/messages")
                                 {"Content-Type" "application/json"}
                                 {:model "m"})))
            result    (deref call 5000 ::still-waiting)
            took      (- (System/currentTimeMillis) started)]
        (future-cancel serving)
        (is (true? (deref sent 1000 false)) "the server held its reply mid-body")
        (is (not= ::still-waiting result))
        (is (= :timeout (:anomaly/type result)))
        (is (= (msg/t :http.system/run-cancelled) (:anomaly/message result)))
        (is (= :cancelled (get-in result [:anomaly/data :reason])))
        (is (< took 3000))))))

(comment
  (clojure.test/run-tests 'ai.miniforge.llm.http-backend-cancel-integration-test))
