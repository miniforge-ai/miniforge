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
(ns ai.miniforge.sandbox-lifecycle.observation-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.sandbox-lifecycle.fixtures :refer [instant payloads sample]]
   [ai.miniforge.sandbox-lifecycle.interface :as lifecycle]
   [cheshire.core :as json]
   [clojure.string :as str]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} decode [text]
  (lifecycle/decode-event "1.0" 4096 (.getBytes ^String text "UTF-8")))

(deftest ^{:stratum 0} require-negotiated-profile-and-bounded-utf8
  (let [event (sample "sandbox.decided")
        text (json/generate-string event)
        data (.getBytes ^String text "UTF-8")
        limit (count data)]
    (is (= event (lifecycle/decode-event "1.0" limit data)))
    (doseq [profile [nil "1" "1.1" ["1.0"]]]
      (is (= :unsupported (:anomaly/type (lifecycle/decode-event profile limit data)))))
    (doseq [[bound input] [[nil data] [1.5 data] [(dec limit) data] [limit text] [limit nil]
                           [50000 (.getBytes (apply str (repeat 10000 "[")) "UTF-8")]]]
      (is (= [:invalid-input {}] ((juxt :anomaly/type :anomaly/data) (lifecycle/decode-event "1.0" bound input)))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} closed-registry
  (doseq [type (keys payloads)]
    (let [event (sample type)]
      (is (= event (decode (json/generate-string event))))
      (doseq [bad [(assoc event "extra" 1) (assoc event "version" "1.1") (assoc event "type" "unknown")
                   (assoc-in event ["payload" "extra"] "text")
                   (assoc event "position" 1.0) (assoc event "position" 0) (assoc event "position" 9007199254740992)
                   (assoc event "producer" "wrong value") (assoc event "eventId" "1-1-1-1-1")
                   (assoc event "occurredAt" "2026-02-30T00:00:00Z") (assoc event "leaseGeneration" 1)
                   (assoc event "environmentId" nil) (assoc event "sourceEnvironmentId" "same" "environmentId" "same")]]
        (is (anomaly/anomaly? (decode (json/generate-string bad)))))
      (doseq [key (keys (payloads type))]
        (is (anomaly/anomaly? (decode (json/generate-string (update event "payload" dissoc key)))))))))

(deftest ^{:stratum 1} single-json-document
  (let [text (json/generate-string (sample "sandbox.decided"))]
    (doseq [bad [(str text text) (str text " null") (str text "!") ""
                 (str/replace text "}" ",}")
                 (str/replace text "{\"decision\"" "{\"decision\":\"allow\",\"decision\"")
                 (str/replace text "\"producer\":" "\"producer\":\"other\",\"producer\":")
                 (str/replace text "\"position\":1" "\"position\":1e0")]]
      (is (anomaly/anomaly? (decode bad))))
    (is (anomaly/anomaly? (lifecycle/decode-event "1.0" 4096 (byte-array [-1]))))))

(deftest ^{:stratum 1} time-and-generation
  (let [used (sample "sandbox.usage")
        leased (assoc used "environmentId" "clone" "sourceEnvironmentId" "source" "leaseGeneration" 2)]
    (is (= leased (decode (json/generate-string leased))))
    (doseq [bad [(assoc-in used ["payload" "end"] instant)
                 (assoc-in used ["payload" "end"] "2025-01-01T00:00:00Z")
                 (assoc-in used ["payload" "end"] "2026-01-01T00:00:02+00:00")
                 (assoc leased "leaseGeneration" 0)]]
      (is (anomaly/anomaly? (decode (json/generate-string bad)))))))

(deftest ^{:stratum 1} fractional-intervals
  (let [event (sample "sandbox.usage")
        interval #(-> event (assoc-in ["payload" "start"] (str "2026-01-01T00:00:00." %1 "Z"))
                      (assoc-in ["payload" "end"] (str "2026-01-01T00:00:00." %2 "Z")))]
    (doseq [ok [(interval "1" "11") (interval "9999999990" "9999999991") (interval "001" "02")]]
      (is (= ok (decode (json/generate-string ok)))))
    (doseq [bad [(interval "1" "10") (interval "0002" "0001") (interval "1" "")
                 (interval "" "1") (interval "9999999991" "9999999990")]]
      (is (anomaly/anomaly? (decode (json/generate-string bad)))))))

(deftest ^{:stratum 1} utc-boundaries
  (let [leap "2016-12-31t23:59:60Z"
        before "2016-12-31T23:59:59.9999999999Z"
        after "2017-01-01T00:00:00Z"
        usage #(-> (sample "sandbox.usage") (assoc-in ["payload" "start"] %1) (assoc-in ["payload" "end"] %2))
        observed #(assoc (sample "sandbox.decided") "occurredAt" % "recordedAt" %)]
    (doseq [ok [(observed "2026-01-01t00:00:00Z") (observed leap) (observed "1972-06-30T23:59:60Z")
                (usage before leap) (usage leap after)
                (usage "2016-12-31T23:59:60.9999999990Z" "2016-12-31T23:59:60.9999999991Z")]]
      (is (= ok (decode (json/generate-string ok)))))
    (doseq [bad [(usage leap before) (usage after leap) (usage leap "2016-12-31T23:59:60.00Z")
                 (observed "2016-12-31T23:58:60Z") (observed "2017-12-31T23:59:60Z")
                 (observed "2016-12-31T23:59:61Z") (observed "2016-12-31T23:59:60z")]]
      (is (anomaly/anomaly? (decode (json/generate-string bad)))))))
