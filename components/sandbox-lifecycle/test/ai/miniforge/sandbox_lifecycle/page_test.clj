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
(ns ai.miniforge.sandbox-lifecycle.page-test
  (:require
   [ai.miniforge.sandbox-lifecycle.fixtures :as f]
   [ai.miniforge.sandbox-lifecycle.interface.page :as page]
   [cheshire.core :as json]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} stream (select-keys f/base ["tenantId" "operationId" "version"]))

(defn- ^{:stratum 0} event [n]
  (assoc (f/sample "sandbox.transition") "position" n "eventId" (str (random-uuid))))

(defn- ^{:stratum 0} encode [doc]
  (.getBytes ^String (json/generate-string doc) "UTF-8"))

(defn- ^{:stratum 0} reply [events]
  {"events" events "nextCursor" "opaque"})

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} whole-or-nothing
  (let [a (event 1) b (event 2)
        check #(page/decode stream 0 65536 (encode %))]
    (doseq [events [[] [a] [a b] (mapv event (range 1 101))]]
      (is (= (reply events) (check (reply events)))))
    (doseq [bad [[b] [a a] [a (assoc b "eventId" (a "eventId"))] [a (event 3)] [a nil]
                 [a (assoc b "tenantId" (str (random-uuid)))]
                 [a (assoc b "operationId" (str (random-uuid)))]
                 [a (assoc b "version" "2.0")] [a (assoc b "type" "sandbox.unknown")]
                 [a (assoc-in b ["payload" "secret"] 1)] (mapv event (range 1 102))]]
      (is (nil? (check (reply bad)))))
    (doseq [bad [{"events" [a]} (assoc (reply [a]) "nextCursor" "x#y") (reply nil)
                 (assoc (reply [a]) "nextCursor" nil) (assoc (reply [a]) "more" "private")]]
      (is (nil? (check bad))))))

(deftest ^{:stratum 1} watermark-and-version
  (let [answer (reply [(event 44)])
        data (encode answer)
        n (alength ^bytes data)]
    (is (= answer (page/decode stream 43 n data)))
    (is (nil? (page/decode stream 43 (dec n) data)))
    (doseq [at [0 -1 42 44 43.0 nil Long/MAX_VALUE]]
      (is (nil? (page/decode stream at n data))))
    (doseq [bad [(assoc stream "version" "1.1") (dissoc stream "tenantId")
                 (assoc stream "operationId" (str "x" (stream "operationId")))
                 (assoc stream "operationId" "not-an-id") nil (sorted-map :bad 3)]]
      (is (nil? (page/decode bad 0 n (encode (reply []))))))))

(deftest ^{:stratum 1} source-and-destination
  (let [a (assoc (event 2) "sourceEnvironmentId" "from")
        b (assoc a "eventId" (str (random-uuid)) "position" 3 "environmentId" "to")
        c (assoc b "eventId" (str (random-uuid)) "position" 4 "leaseGeneration" 10)
        check #(page/decode stream 0 4096 (encode (reply [(event 1) a b %])))]
    (is (some? (check c)))
    (doseq [bad [(dissoc c "sourceEnvironmentId") (assoc c "sourceEnvironmentId" "other")
                 (dissoc c "leaseGeneration" "environmentId") (assoc c "environmentId" "other")]]
      (is (nil? (check bad))))))

(deftest ^{:stratum 1} closed-json
  (let [original (json/generate-string (reply [(event 1)]))
        decode #(page/decode stream 0 65536 (.getBytes ^String % "UTF-8"))]
    (doseq [bad [(str original "{}")
                 (str "{\"events\":[]," (subs original 1))
                 (.replace ^String original "\"revision\":0" "\"revision\":0,\"revision\":0")
                 (str "{\"events\":" (apply str (repeat 195 "[")) "0" (apply str (repeat 195 "]")) "}")
                 (apply str (repeat 30000 "["))]]
      (is (nil? (decode bad))))))

(deftest ^{:stratum 1} last-representable-position
  (let [last-position 9007199254740991
        decode #(page/decode stream %1 4096 (encode (reply %2)))]
    (is (= (reply []) (decode last-position [])))
    (is (some? (decode (dec last-position) [(event last-position)])))
    (is (nil? (decode last-position [(event (inc last-position))])))
    (is (nil? (decode (inc last-position) [])))))

(deftest ^{:stratum 1} every-registered-event
  (let [ordered (mapv (fn [n type] (assoc (f/sample type) "position" n "eventId" (str (random-uuid))))
                      (iterate inc 1) (keys f/payloads))
        bytes (encode (reply ordered))]
    (is (= (reply ordered) (page/decode stream 0 8192 bytes)))
    (aset-byte bytes 1 (unchecked-byte 255))
    (is (nil? (page/decode stream 0 8192 bytes)))))
