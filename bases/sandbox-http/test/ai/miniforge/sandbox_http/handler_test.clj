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
(ns ai.miniforge.sandbox-http.handler-test
  (:require
   [ai.miniforge.sandbox-http.handler :as handler]
   [ai.miniforge.sandbox-http.local-test :as view]
   [ai.miniforge.sandbox-http.operator-test :as fixture]
   [cheshire.core :as json]
   [clojure.test :refer [deftest is]]
   [slingshot.slingshot :refer [throw+]])
  (:import
   (java.io ByteArrayInputStream IOException)
   (java.nio.file Files)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} enrolled [run!]
  (let [dir (Files/createTempDirectory "handler-" (fixture/permissions "rwx------"))
        file (.resolve dir "key")
        key (apply str (repeat 8 "a11ce224"))]
    (try
      (Files/createFile file (fixture/permissions "rw-------"))
      (spit (.toFile file) key)
      (run! {:owner fixture/owner :path file :limit 1024} #(fixture/sign key %))
      (finally (Files/deleteIfExists file) (Files/deleteIfExists dir)))))

(defn- ^{:stratum 0} invoke! [settings raw perform!]
  (let [input (update raw :body #(ByteArrayInputStream. %))
        {:keys [status headers body]} (handler/handle (assoc settings :perform! perform!) input)]
    (is (= {"Content-Type" "application/json" "Cache-Control" "no-store"} headers))
    [status (when (bytes? body) (json/parse-string (String. ^bytes body "UTF-8")))]))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} authenticate-before-dispatch
  (enrolled
   (fn [settings sign]
     (let [calls (atom [])
           request (view/create-view)
           raw (sign request)
           id (random-uuid)
           send! #(invoke! settings % (fn [input] (swap! calls conj input) {:status 202 :operation-id id}))]
       (is (= [401 {}] (send! request)))
       (is (= [401 {}] (send! (update raw :headers conj ["IDEMPOTENCY-KEY" "other"]))))
       (is (= [401 {}] (send! (assoc raw :target "/v1/plans"))))
       (is (= [400 {}] (send! (sign (assoc request :body (.getBytes "{}" "UTF-8"))))))
       (doseq [invalid [nil false 0 -1 "32" Integer/MAX_VALUE]]
         (is (= [503 {}] (invoke! (assoc settings :response-limit invalid) raw #(swap! calls conj %)))))
       (is (empty? @calls))
       (is (= [202 {"operationId" (str id) "operationUrl" (str "/v1/operations/" id)}] (send! raw)))
       (is (= [(fixture/enrolled-view request)] @calls))
       (let [in (ByteArrayInputStream. (byte-array 2048))
             reply (handler/handle (assoc settings :perform! #(swap! calls conj %)) (assoc raw :body in))]
         (is (= 413 (:status reply)))
         (is (= 1023 (.available in)))
         (is (= 1 (count @calls))))))))

(deftest ^{:stratum 1} forward-response-limit-only-to-event-reads
  (enrolled
   (fn [settings sign]
     (let [path (str "/v1/operations/" (random-uuid))
           events (view/get-view (str path "/events?cursor=old"))
           snapshot (view/get-view path)
           environment (view/get-view "/v1/environments/events")
           history (view/get-view "/v1/environments/events/events")
           mutation (view/create-view)
           calls (atom [])
           capture! (fn [cmd] (swap! calls conj cmd) {:status 404})]
       (doseq [request [events snapshot environment history mutation]]
         (is (= [404 {}] (invoke! (assoc settings :response-limit 2371) (sign request) capture!))))
       (is (= [(assoc-in (fixture/enrolled-view events) [:read :response-limit] 2371)
               (fixture/enrolled-view snapshot)
               (fixture/enrolled-view environment)
               (assoc-in (fixture/enrolled-view history) [:read :response-limit] 2371)
               (fixture/enrolled-view mutation)]
              @calls))))))

(deftest ^{:stratum 1} only-project-authorized-results
  (enrolled
   (fn [settings sign]
     (let [id (random-uuid)
           path (str "/v1/operations/" id)
           status (sign (view/get-view path))
           stream (sign (view/get-view (str path "/events?cursor=old")))
           mutation (sign (view/create-view))
           answer #(invoke! settings %1 (constantly %2))]
       (is (= [200 {"position" 42}] (answer status {:status 200 :projection {:position 42}})))
       (is (= [410 {"operationUrl" path "oldestAvailable" 7}] (answer stream {:status 410 :projection {"operationUrl" path "oldestAvailable" 7}})))
       (is (= [503 {}] (invoke! (assoc settings :response-limit 32) stream
                                (constantly {:status 410 :projection {"operationUrl" path "oldestAvailable" 7}}))))
       (is (= [406 {}] (answer (update status :headers pop) {:status 200 :projection {}})))
       (doseq [code [401 403 404 409 422 503]]
         (is (= [code {}] (answer mutation {:status code}))))
       (doseq [code [422 503]]
         (is (= [code {"operationId" (str id) "operationUrl" path}]
                (answer mutation {:status code :operation-id id}))))
       (doseq [bad [nil false {:status 301 :location "private"} {:status 200 :projection {} :extra 1}
                    {:status 200 :projection {:position 1 "position" 2}}
                    {:status 200 :projection {:events [{:anomaly/type :fault :anomaly/message "private"}]}}
                    {:status 200 :projection {:target {"id" "one" :id "two"}}}
                    {:status 200 :projection {"anomaly/type" "private"}}
                    {:status 200 :projection {:anomaly/type :fault :anomaly/message "private"}}
                    {:status 200 :projection {:anomaly/category :fault :anomaly/message "private"}}
                    {:status 202 :operation-id id} {:status 410 :oldest 3} {:status 200 :projection "private"}]]
         (is (= [503 {}] (answer status bad))))
       (doseq [code [401 403 404 409]]
         (is (= [503 {}] (answer mutation {:status code :operation-id id}))))
       (is (= [503 {}] (answer mutation {:status 202})))
       (doseq [invalid [{"operationUrl" path "oldestAvailable" 1}
                        {"operationUrl" "/elsewhere" "oldestAvailable" 7}
                        {"operationUrl" path "oldestAvailable" 7 "secret" true}]]
         (is (= [503 {}] (answer stream {:status 410 :projection invalid}))))
       (let [calls (atom 0)]
         (is (= [503 {}] (invoke! settings mutation (fn [_] (swap! calls inc) (throw (IOException. "private"))))))
         (is (= 1 @calls)))))))

(deftest ^{:stratum 1} service-outage-does-not-retry
  (enrolled
   (fn [settings sign]
     (let [raw (sign (view/create-view))
           calls (atom 0)
           action (fn [_] (swap! calls inc) {:status 200 :projection {:private "data"}})]
       (doseq [bad [nil {} (sorted-map "x" "y") (assoc settings :limit Integer/MAX_VALUE)
                    (assoc settings :path "other") (assoc settings :owner false)]]
         (let [cfg (if (sorted? bad) bad (assoc bad :perform! action))]
           (is (= 503 (:status (handler/handle cfg raw))))))
       (is (zero? @calls))
       (is (= [503 {}] (invoke! settings raw action)))
       (is (= 1 @calls))
       (let [cfg (assoc settings :perform! (fn [_] (throw (InterruptedException.))))
             result (handler/handle cfg (update raw :body #(ByteArrayInputStream. %)))
             interrupted? (Thread/interrupted)]
         (is interrupted?)
         (is (= 503 (:status result))))))))

(deftest ^{:stratum 1} keep-service-anomalies-private
  (enrolled
   (fn [settings sign]
     (let [raw (sign (view/create-view))
           calls (atom 0)
           fail! (fn [_] (swap! calls inc) (throw+ {:anomaly/type :fault :anomaly/message "private"}))]
       (is (= [503 {}] (invoke! settings raw fail!)))
       (is (= 1 @calls))
       (is (thrown? AssertionError (invoke! settings raw (fn [_] (throw (AssertionError. "fatal"))))))))))
