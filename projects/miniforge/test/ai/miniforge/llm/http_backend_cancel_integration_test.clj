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
   connection open without sending the rest until RELEASE is delivered."
  [^ServerSocket server sent release]
  (with-open [^Socket socket (.accept server)]
    (.read (.getInputStream socket) (byte-array 8192))
    (doto (.getOutputStream socket)
      (.write (.getBytes "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 100\r\n\r\n{\"par"))
      (.flush))
    (deliver sent true)
    (deref release 30000 nil)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} cancelled-mid-body
  "Run CALL, a function of the server's URL, under a cancel check, against
   a server that holds its reply mid-body. The cancel turns true only
   once the server has sent its partial reply and CALL is still waiting.
   Returns {:sent? :pending? :result :ms-after-cancel}."
  [call]
  (with-open [server (ServerSocket. 0 1 (InetAddress/getLoopbackAddress))]
    (let [sent      (promise)
          release   (promise)
          cancelled (atom false)
          serving   (future (hold-mid-body! server sent release))
          url       (str "http://127.0.0.1:" (.getLocalPort server) "/v1/messages")
          pending   (future (cancellation/call-with-cancel-signal #(deref cancelled) #(call url)))
          sent?     (deref sent 5000 false)
          waiting?  (not (realized? pending))
          armed     (System/currentTimeMillis)
          _         (reset! cancelled true)
          result    (deref pending 5000 ::still-waiting)
          took      (- (System/currentTimeMillis) armed)]
      (deliver release true)
      (deref serving 1000 nil)
      {:sent? sent? :pending? waiting? :result result :ms-after-cancel took})))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-cancel-ends-a-request-the-server-holds
  (testing "given a server holding its reply mid-body and a cancel armed
            only then → the transport call returns its :timeout anomaly,
            not at the 600 s idle timeout"
    (let [{:keys [sent? pending? result ms-after-cancel]}
          (cancelled-mid-body #(http-backend/http-post-request % {"Content-Type" "application/json"} {:model "m"}))]
      (is (true? sent?) "the server sent its partial reply")
      (is (true? pending?) "the call was still waiting when the cancel was armed")
      (is (= :timeout (:anomaly/type result)))
      (is (= (msg/t :http.system/run-cancelled) (:anomaly/message result)))
      (is (= :cancelled (get-in result [:anomaly/data :reason])))
      (is (< ms-after-cancel 3000)))))

(deftest ^{:stratum 2} test-http-complete-keeps-the-cancellation-anomaly
  (testing "given a cancelled request through http-complete, for each
            response parser → a failed response whose :anomaly is the
            cancellation's :timeout, with :reason :cancelled"
    (doseq [backend [{:provider "Anthropic" :api-key-env "MINIFORGE_TEST_UNUSED_KEY"}
                     {:provider "Ollama"}]]
      (let [{:keys [sent? pending? result]}
            (cancelled-mid-body #(http-backend/http-complete (assoc backend :api-endpoint %)
                                                             {:prompt "q" :model "m"}
                                                             {:api-key "test-key"}))]
        (is (true? sent?) (:provider backend))
        (is (true? pending?) (:provider backend))
        (is (false? (:success result)) (:provider backend))
        (is (= :timeout (get-in result [:anomaly :anomaly/type])) (:provider backend))
        (is (= :cancelled (get-in result [:anomaly :anomaly/data :reason])) (:provider backend))))))

(comment
  (clojure.test/run-tests 'ai.miniforge.llm.http-backend-cancel-integration-test))
