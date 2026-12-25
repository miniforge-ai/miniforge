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
   [ai.miniforge.model-gateway.request-test :as fixture]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [org.httpkit.server :as hk]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} interrupted (.getBytes "\n\nevent: error\ndata: {}\n\n" "UTF-8"))

(defn- ^{:stratum 0} handle
  "Runs the handler on `req`; returns `[response logged]`."
  [req]
  (let [logged (atom [])
        resp   ((server/handler {:declaration fixture/declaration :token fixture/token}
                                #(swap! logged conj %))
                req)]
    [resp @logged]))

(deftest ^{:stratum 0} test-an-accepted-request-is-relayed-with-its-query-and-logged-without-it
  ;; Claude Code 2.1.332 sends `POST /v1/messages?beta=true`; a capsule can
  ;; put the token in the query, and the evidence line must not show it.
  (let [logged (promise)
        seen   (atom nil)
        query  (str "beta=true&t=" fixture/token)]
    (with-redefs [hk/as-channel (fn [_req {:keys [on-open]}] (on-open ::channel) {:status 200})
                  relay/relay!  (fn [_ctx _send! req] (reset! seen req) {:status 200 :reason nil})]
      ((server/handler {:declaration fixture/declaration :token fixture/token} #(deliver logged %))
       {:request-method :post :uri "/v1/messages" :query-string query :headers fixture/bearer})
      (let [entry (deref logged 5000 nil)]
        (is (= {:route "POST /v1/messages" :status 200 :reason nil} (dissoc entry :ms)))
        (is (not (str/includes? (pr-str entry) (subs fixture/token 0 8))))
        (is (= query (:query-string @seen)))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} fail-after
  "Relays with a relay that sends `sends` and then throws. Returns
   `[outcome channel-sends]`."
  [sends]
  (let [out (atom [])]
    (with-redefs [hk/send!     (fn [_ch data close?] (swap! out conj [data close?]) true)
                  relay/relay! (fn [_ctx send! _req]
                                 (doseq [[data close?] sends] (send! data close?))
                                 (throw (IllegalStateException. "a gateway bug")))]
      [(#'server/relayed! {:interrupted-event interrupted} ::channel {}) @out])))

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
