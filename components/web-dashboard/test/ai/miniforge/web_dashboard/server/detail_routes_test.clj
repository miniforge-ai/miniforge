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
(ns ai.miniforge.web-dashboard.server.detail-routes-test
  "The server's detail routes hand their handler the whole id that follows
   the route prefix. Each test drives the assembled handler with an id whose
   first character matters, so a prefix cut one character late shows up as a
   handler receiving the wrong id."
  (:require
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.web-dashboard.server :as server]
   [ai.miniforge.web-dashboard.server.auth :as auth]
   [ai.miniforge.web-dashboard.server.handlers :as handlers]
   [ai.miniforge.web-dashboard.state.core :as state-core]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private stub-response
  "What a stubbed handler returns; the tests read the id it was given, not this."
  {:status 200 :headers {} :body ""})

(defn- ^{:stratum 0} authed-state
  "A dashboard with one operator, so read and mutating routes both pass the
   gates once the request carries that operator's session."
  []
  (state-core/create-state
   {:auth (auth/build-auth-state
           {:users [{:username "alice"
                     :password "wonderland"
                     :role :operator}]})}))

(defn- ^{:stratum 0} body-stream [content]
  (java.io.ByteArrayInputStream. (.getBytes (str content) "UTF-8")))

(defn- ^{:stratum 0} route-case
  "One detail route: the request to send, the handler var it must reach, and
   the id that handler must be given."
  [method uri handler-var expected-id]
  {:method method :uri uri :handler-var handler-var :expected-id expected-id})

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private detail-routes
  "Every route that reads an id after a fixed prefix."
  [(route-case :get "/api/evidence/wf-7" #'handlers/handle-api-evidence-detail "wf-7")
   (route-case :get "/api/artifacts/art-7" #'handlers/handle-api-artifact-detail "art-7")
   (route-case :get "/api/artifacts/art-7/provenance" #'handlers/handle-api-artifact-provenance "art-7")
   (route-case :post "/api/listeners/lst-7/annotate" #'handlers/handle-api-listener-annotate "lst-7")
   (route-case :delete "/api/listeners/lst-7" #'handlers/handle-api-listener-deregister "lst-7")
   (route-case :post "/api/approvals/apr-7/sign" #'handlers/handle-api-approval-sign "apr-7")
   (route-case :get "/api/approvals/apr-7" #'handlers/handle-api-approval-get "apr-7")])

(defn- ^{:stratum 1} login-cookie
  "Drive the login flow against `handler` and return the session cookie."
  [handler]
  (-> (handler {:uri "/login"
                :request-method :post
                :headers {"content-type" "application/x-www-form-urlencoded"}
                :body (body-stream "username=alice&password=wonderland&return-to=%2F")})
      (get-in [:headers "Set-Cookie"])))

(defn- ^{:stratum 1} id-received
  "Send `route`'s request through `handler` with the route's handler stubbed,
   and return the id the stub was given."
  [handler cookie {:keys [method uri handler-var]}]
  (let [seen (atom nil)
        stub (fn [_state id & _] (reset! seen id) stub-response)]
    (with-redefs-fn {handler-var stub}
      #(handler {:uri uri
                 :request-method method
                 :headers {"content-type" "application/json" "cookie" cookie}
                 :body (body-stream "{}")}))
    @seen))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} detail-routes-pass-the-whole-id-test
  (testing "given a detail route with an id after its prefix → its handler gets that whole id"
    (let [handler (server/create-handler (authed-state))
          cookie (login-cookie handler)]
      (doseq [{:keys [uri expected-id] :as route} detail-routes]
        (is (= expected-id (id-received handler cookie route))
            (str uri " must reach its handler with id " expected-id))))))
