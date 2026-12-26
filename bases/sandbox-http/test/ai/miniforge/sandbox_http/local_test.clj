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
(ns ai.miniforge.sandbox-http.local-test
  (:require
   [ai.miniforge.sandbox-http.local :as local]
   [ai.miniforge.sandbox-http.request-test :as fixture]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} get-view [target]
  {:method "GET" :target target :body (byte-array 0)
   :headers (conj (subvec fixture/headers 0 4) ["Sandbox-Event-Version" "1.0"])})

(defn ^{:stratum 0} create-view []
  (let [json (str "{\"version\":\"1.0\",\"arguments\":{\"planRef\":\"a\",\"planDigest\":\"" fixture/digest "\"}}")]
    (assoc (fixture/post fixture/headers) :target "/v1/environments" :body (.getBytes json "UTF-8"))))

(defn ^{:stratum 0} receive [raw]
  (local/receive (constantly {:principal fixture/id}) 4096 raw))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} withhold-route-details-before-authentication
  (let [raw (create-view)
        bad (fn [_] :denied)]
    (doseq [input [nil (get-view "/v1/capabilities") (get-view "/v1/jobs") raw
                   (update raw :headers subvec 1) (assoc raw :body (byte-array 0))]]
      (is (= 401 (local/receive bad 4096 input))))
    (doseq [principal [{:principal fixture/id :admin true}
                       (sorted-map-by (constantly 0) :principal fixture/id)]]
      (is (= 401 (local/receive (constantly principal) 4096 raw))))
    (is (= 401 (local/receive (constantly nil) 4096 raw)))
    (is (= 401 (local/receive (constantly {:principal (random-uuid)}) 4096 raw)))
    (is (= 401 (local/receive (constantly true) 4096 raw)))))

(deftest ^{:stratum 1} bind-the-exact-query-and-negotiated-snapshot
  (let [op (str "/v1/operations/" fixture/id)
        events (str op "/events")
        resource "/v1/environments/E"
        cursor "opaque_1"]
    (doseq [target [op events resource (str resource "/events")]]
      (let [view (get-view target)]
        (is (= 406 (receive (update view :headers pop))))
        (is (= 406 (receive (assoc-in view [:headers 4 1] "1.1"))))
        (is (= {:principal fixture/id :read {:path target :version "1.0"}} (receive view)))))
    (doseq [path ["/v1/definitions" "/v1/environments" "/v1/capabilities"]]
      (is (= path (get-in (receive (update (get-view path) :headers pop)) [:read :path]))))
    (doseq [path [events (str resource "/events") "/v1/environments"]]
      (let [target (str path "?cursor=" cursor)
            sent (atom nil)
            answer (local/receive (fn [proof] (reset! sent proof) {:principal fixture/id}) 999 (get-view target))]
        (is (= target (get-in @sent [:material/request :request/target])))
        (is (= {:path path :cursor cursor :version "1.0"} (:read answer)))))
    (doseq [path ["/v1/jobs" "/v1/operations/wrong" (str resource "/")
                  "/v1/environments/%2f" "/v1/definitions#other"]]
      (is (= 404 (receive (get-view path)))))
    (is (= 400 (receive (get-view "/v1/environments/events?cursor=a"))))
    (is (= "a" (get-in (receive (get-view "/v1/environments/events/events?cursor=a")) [:read :cursor])))
    (doseq [path [(str op "?cursor=x") (str events "?cursor=") (str events "?cursor=x&cursor=y")
                  (str events "?") "/v1/environments?cursor=a%20b"]]
      (is (= 400 (receive (get-view path)))))
    (is (= 400 (receive (assoc (get-view op) :body (byte-array 1)))))))

(deftest ^{:stratum 1} mutations-have-one-owner-and-one-input
  (let [view (create-view)
        result (receive view)]
    (is (= {:principal fixture/id
            :mutation {:key "Case_Sensitive" :path "/v1/environments"
                       :body {"version" "1.0" "arguments" {"planRef" "a" "planDigest" fixture/digest}}}}
           result))
    (doseq [media ["application/json;charset=utf-8" "Application/JSON ; charset=\"UTF-8\""]]
      (is (= result (receive (assoc-in view [:headers 4 1] media)))))
    (doseq [media ["application/json;charset=\"utf-8" "application/json;charset=utf-8\""]]
      (is (= 415 (receive (assoc-in view [:headers 4 1] media)))))
    (is (= 415 (receive (assoc-in view [:headers 4 1] "text/plain"))))
    (is (= 400 (receive (update view :headers pop))))
    (is (= 400 (receive (assoc view :target "/v1/environments?caller=x"))))
    (is (= 400 (receive (assoc view :body (byte-array 0)))))
    (is (= result (local/receive (fn [_] (aset-byte (:body view) 0 (byte 0)) {:principal fixture/id}) 4096 view)))))
