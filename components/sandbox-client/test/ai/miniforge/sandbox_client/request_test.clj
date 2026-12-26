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
(ns ai.miniforge.sandbox-client.request-test
  (:require
   [ai.miniforge.caller-identity.interface :as caller]
   [ai.miniforge.sandbox-client.interface :as client]
   [ai.miniforge.sandbox-client.request :as request]
   [clojure.test :refer [deftest is]])
  (:import (java.time Instant)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} operator {:caller "operator" :principal (random-uuid)})

(def ^{:stratum 0} credential (apply str (repeat 8 "a11ce224")))

(def ^{:stratum 0} now (Instant/ofEpochSecond 1765454400))

(def ^{:stratum 0} empty-digest "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855")

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} id (:principal operator))

(defn ^{:stratum 1} prepare [command]
  (client/request operator credential now 1024 command))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} sign-only-typed-reads
  (doseq [[command target version?] [[[:capabilities] "/v1/capabilities" false]
                                     [[:catalog] "/v1/definitions" false]
                                     [[:list] "/v1/environments" false]
                                     [[:list "abc"] "/v1/environments?cursor=abc" false]
                                     [[:inspect "demo"] "/v1/environments/demo" true]
                                     [[:activity "demo"] "/v1/environments/demo/events" true]
                                     [[:activity "demo" "a_b"] "/v1/environments/demo/events?cursor=a_b" true]
                                     [[:status id] (str "/v1/operations/" id) true]
                                     [[:events id "b-c"] (str "/v1/operations/" id "/events?cursor=b-c") true]]]
    (let [{:keys [method headers body] :as result} (prepare command)
          proof {:material/caller-id "operator" :material/principal-id id :material/timestamp "1765454400"
                 :material/request {:request/method "GET" :request/target target :request/body-sha256 empty-digest}}]
      (is (= "GET" method))
      (is (= target (:target result)))
      (is (and (bytes? body) (zero? (alength ^bytes body))))
      (is (= (cond-> {"X-Miniforge-Caller" "operator" "X-Miniforge-Principal" (str id)
                      "X-Miniforge-Timestamp" "1765454400" "X-Miniforge-Signature" (caller/request-signature credential proof)}
               version? (assoc "Sandbox-Event-Version" "1.0"))
             (into {} headers))))))

(deftest ^{:stratum 2} reject-ambiguous-targets-and-credentials
  (doseq [command [nil {} [:status (str id)] [:activity ".."] [:inspect "x/y"] [:catalog :extra]
                   [:inspect "one" "cursor"] [:events id ""] [:events id nil] [:list "?other"]
                   [:events id "one&cursor=two"] [:list "a" "b"] ["/v1/jobs"] [:activities]
                   [:events id "a" nil] [:inspect] [:capabilities nil] '(:capabilities)]]
    (is (nil? (prepare command))))
  (doseq [bad [(assoc operator :admin true) (assoc operator :caller "a\nX-Key: bad")
               (assoc operator :principal (str id)) (sorted-map "caller" "operator") nil]]
    (is (nil? (client/request bad credential now 1024 [:catalog]))))
  (doseq [bad [nil "" "data" "0" (str credential "0")]]
    (is (nil? (client/request operator bad now 1024 [:catalog]))))
  (doseq [bad [nil Instant/MIN Instant/MAX "1765454400"]]
    (is (nil? (client/request operator credential bad 1024 [:catalog])))))

(deftest ^{:stratum 2} send-only-the-validated-command
  (let [utf8 #(.getBytes ^String % "UTF-8")
        text "{\"version\":\"1.0\",\"arguments\":{\"project\":\"a\",\"definition\":\"example/orders\",\"definitionVersion\":\"1\"}}"
        payload (utf8 text)
        command [:plan "Case_Key" payload]
        {:keys [method target headers body]} (prepare command)]
    (is (= "POST" method))
    (is (= "/v1/plans" target))
    (is (= "application/json" (get (into {} headers) "Content-Type")))
    (is (= "Case_Key" (get (into {} headers) "Idempotency-Key")))
    (let [sent (get (into {} headers) "X-Miniforge-Signature")
          digest (fn [^bytes data]
                   (format "%064x" (BigInteger. 1 (.digest (java.security.MessageDigest/getInstance "SHA-256") data))))
          different (utf8 (str text " "))
          request {:request/method "POST" :request/target "/v1/plans" :request/body-sha256 (digest payload)
                   :request/idempotency-key "Case_Key" :request/content-type "application/json"}
          sign #(caller/request-signature credential {:material/caller-id "operator" :material/principal-id id
                                                      :material/timestamp "1765454400" :material/request %})]
      (is (string? sent))
      (is (= (sign request) sent))
      (doseq [changed [(assoc request :request/body-sha256 (digest different))
                       (assoc request :request/target "/v1/environments")
                       (assoc request :request/idempotency-key "case_key")
                       (assoc request :request/content-type "application/json;charset=UTF-8")]]
        (let [other (sign changed)]
          (is (string? other))
          (is (not= sent other)))))
    (doseq [bad [[:plan "key" "{}"] [:plan "key" (utf8 "{}")] [:create "key" payload]
                 [:plan "" payload] [:plan "key" payload nil] [:plan "x,y" payload]
                 [:unknown "key" payload] [:plan "key" nil]]]
      (is (nil? (prepare bad))))
    (is (nil? (client/request operator credential now (dec (alength payload)) command)))
    (aset-byte payload 0 (byte 0))
    (is (= (vec (utf8 text)) (vec body)))))

(deftest ^{:stratum 2} bind-the-action-to-the-target
  (let [body (fn [terms] (.getBytes (str "{\"version\":\"1.0\"," terms "}") "UTF-8"))
        cancel (body "\"arguments\":{\"operationRevision\":3}")
        confirmation "\"arguments\":{\"confirm\":true},\"expectedRevision\":2"
        reset-body (body (str confirmation ",\"leaseId\":\"l\",\"leaseGeneration\":1"))
        destroy-body (body confirmation)]
    (is (= (str "/v1/operations/" id "/cancel") (:target (prepare [:cancel id "k" cancel]))))
    (is (= "/v1/environments/E/actions/reset" (:target (prepare [:reset "E" "k" reset-body]))))
    (is (= "/v1/environments/E/actions/destroy" (:target (prepare [:destroy "E" "k" destroy-body]))))
    (doseq [command [[:cancel "E" "k" cancel] [:cancel id "k" reset-body] [:reset "E" "k" destroy-body]
                     [:destroy "E" "k" reset-body] [:reset "../E" "k" reset-body] [:reset "E" reset-body]]]
      (is (nil? (prepare command))))))

(deftest ^{:stratum 2} validate-before-preparing-signed-material
  (let [calls (atom 0)]
    (with-redefs [request/prepare (fn [& _] (swap! calls inc) :prepared)]
      (doseq [command [[:plan "key" (.getBytes "{}" "UTF-8")] [:events id ""] [:status "abc"]]]
        (is (nil? (prepare command))))
      (is (nil? (client/request operator nil now 1024 [:catalog])))
      (is (zero? @calls))
      (is (= :prepared (prepare [:catalog])))
      (is (= 1 @calls)))))

(deftest ^{:stratum 2} require-the-exact-controls-for-each-environment-action
  (let [revision "\"expectedRevision\":2,"
        lease "\"leaseId\":\"current\","
        generation "\"leaseGeneration\":3,"
        send! (fn [command controls args]
                (let [body (str "{\"version\":\"1.0\"," controls "\"arguments\":" args "}")]
                  (prepare (conj command "key" (.getBytes body "UTF-8")))))
        create (str "{\"planRef\":\"plan\",\"planDigest\":\"" (apply str (repeat 64 "a")) "\"}")]
    (is (= "/v1/environments" (:target (send! [:create] "" create))))
    (is (nil? (send! [:create] revision create)))
    (doseq [[verb target fenced? args]
            [[:clone "/v1/environments/E/actions/clone" true "{\"destinationProject\":\"shop\"}"]
             [:exec "/v1/environments/E/actions/exec" true "{\"argv\":[\"check\"]}"]
             [:write-file "/v1/environments/E/actions/write-file" true "{\"path\":\"a/b\",\"content\":\"YQ==\"}"]
             [:preview "/v1/environments/E/actions/preview" true "{\"lifetimeSeconds\":9}"]
             [:reset "/v1/environments/E/actions/reset" true "{\"confirm\":true}"]
             [:revoke-preview "/v1/environments/E/actions/revoke-preview" false "{\"previewId\":\"demo\"}"]
             [:destroy "/v1/environments/E/actions/destroy" false "{\"confirm\":true}"]]]
      (let [request! #(send! [verb "E"] % args)
            fence (str lease generation)
            result (request! (str revision (when fenced? fence)))]
        (is (= "POST" (:method result)))
        (is (= target (:target result)))
        (is (nil? (request! (when fenced? fence))))
        (is (nil? (request! (str revision lease))))
        (is (nil? (request! (str revision generation))))
        (is (nil? (request! (if fenced? revision (str revision fence)))))))))
