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
(ns ai.miniforge.model-gateway.main-test
  (:require
   [ai.miniforge.model-gateway.limits :as limits]
   [ai.miniforge.model-gateway.main :as main]
   [ai.miniforge.model-gateway.messages :as messages]
   [ai.miniforge.model-gateway.redact :as redact]
   [ai.miniforge.model-gateway.request-test :as fixture]
   [cheshire.core :as json]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]])
  (:import
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} value "sk-ant-api03-FAKE-TEST-VALUE-notarealkey0notarealkey0")

(defn- ^{:stratum 0} temp-file
  "A path in a fresh temp directory."
  [file-name]
  (str (Files/createTempDirectory "model-gateway-test" (make-array FileAttribute 0)) "/" file-name))

(deftest ^{:stratum 0} test-the-interrupted-event-is-one-frame-whatever-its-message
  (let [message "a \"quoted\" \\ path\nand a second line\n\ndata: forged"
        frame   (String. ^bytes (main/interrupted-event {:event "error" :data {:type "error" :error {:type "api_error"}}}
                                                        message)
                         "UTF-8")
        [_ block & more] (str/split frame #"\n\n" -1)
        [event-line data-line & extra] (str/split-lines block)]
    (is (str/starts-with? frame "\n\n"))
    (is (= [""] more) "one event, then the blank line that ends it")
    (is (= "event: error" event-line))
    (is (nil? extra))
    (is (= {:type "error" :error {:type "api_error" :message message}}
           (json/parse-string (subs data-line (count "data: ")) true)))))

(deftest ^{:stratum 0} test-a-config-without-a-positive-drain-time-does-not-start
  (is (nil? (main/config-problem {:drain-ms 5000 :lifetime-ms 725000})))
  (doseq [v [nil 0 -1 1.5 "5000"]]
    (is (= :drain-ms-invalid (main/config-problem {:drain-ms v :lifetime-ms 725000})) (pr-str v)))
  (testing "given a :drain-ms at the bound → it starts; one past it, or Long/MAX_VALUE → it does not"
    (is (nil? (main/config-problem {:drain-ms limits/max-drain-ms :lifetime-ms 725000})))
    (doseq [v [(inc limits/max-drain-ms) Long/MAX_VALUE]]
      (is (= :drain-ms-invalid (main/config-problem {:drain-ms v :lifetime-ms 725000})) (pr-str v)))))

(deftest ^{:stratum 0} test-a-config-without-a-positive-lifetime-does-not-start
  (testing "given a config without :lifetime-ms → it does not start"
    (is (= :lifetime-ms-invalid (main/config-problem {:drain-ms 5000}))))
  (testing "given a :lifetime-ms that is zero, negative or not a whole number → it does not start"
    (doseq [v [nil 0 -1 1.5 "725000"]]
      (is (= :lifetime-ms-invalid (main/config-problem {:drain-ms 5000 :lifetime-ms v})) (pr-str v)))))

(deftest ^{:stratum 0} test-the-lifetime-prints-its-line-then-exits-once
  (let [events   (atom [])
        stopping (atom false)
        log!     (fn [entry] (swap! events conj [:line entry (Thread/holdsLock stopping)]))
        exit!    (fn [code] (swap! events conj [:exit code]))]
    (testing "given a gateway not stopping → its lifetime line, printed under the stop lock, then exit 0"
      (main/end-lifetime! stopping log! exit!)
      (is (= [[:line {:model-gateway/lifetime-ended true} true] [:exit 0]] @events))
      (is (true? @stopping)))
    (testing "given a lifetime that ends again → nothing more"
      (main/end-lifetime! stopping log! exit!)
      (is (= 2 (count @events)))))
  (testing "given a stop signal that came first → no line and no exit, so the drained line stays the last"
    (let [events (atom [])]
      (main/end-lifetime! (atom true) #(swap! events conj [:line %]) #(swap! events conj [:exit %]))
      (is (= [] @events)))))

(deftest ^{:stratum 0} test-a-short-value-gives-no-context
  (doseq [v ["" "sk-short"]]
    (is (= {:refusal :value-too-short}
           (main/context {:declaration fixture/declaration} {:token fixture/token :value v} ::transport))))
  (testing "a value of whitespace alone, however long, gives none"
    (doseq [v [(apply str (repeat redact/min-value-bytes " ")) (str "\t" (apply str (repeat 40 " ")) "\n")]]
      (is (= {:refusal :value-blank}
             (main/context {:declaration fixture/declaration} {:token fixture/token :value v} ::transport))
          (pr-str v))))
  (testing "each reason the gateway does not start has operator text"
    (doseq [k [:no-secret :value-too-short :value-blank :drain-ms-invalid :lifetime-ms-invalid]]
      (is (str/includes? (messages/system k {:min redact/min-value-bytes :max limits/max-drain-ms}) "did not start")
          (name k)))
    (is (str/includes? (messages/system :drain-ms-invalid {:max limits/max-drain-ms}) "from 1 to 2147483647"))
    (is (str/includes? (messages/system :value-too-short {:min redact/min-value-bytes}) "16 bytes"))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-the-secret-file-is-read-once-and-deleted
  (let [path (temp-file "secret.edn")]
    (spit path (pr-str {:token fixture/token :value value}))
    (is (= {:token fixture/token :value value} (main/await-secret! path 0)))
    (is (not (.exists (io/file path)))))
  (testing "a missing file ends the wait with nothing"
    (is (nil? (main/await-secret! (temp-file "absent.edn") 0))))
  (testing "a file that does not parse is deleted and gives nothing"
    (let [path (temp-file "secret.edn")]
      (spit path (str "{:value " value))
      (is (nil? (main/await-secret! path 0)))
      (is (not (.exists (io/file path)))))))

(deftest ^{:stratum 1} test-the-context-carries-the-interrupted-event-and-redactor
  (let [ctx   (main/context {:declaration (assoc fixture/declaration :stream-interrupted
                                                 {:event "error" :data {:type "error" :error {:type "api_error"}}})
                             :upstream "https://upstream.invalid" :max-body 10}
                {:token fixture/token :value value}
                ::transport)
        event (String. ^bytes (:interrupted-event ctx) "UTF-8")]
    (is (str/starts-with? event "\n\nevent: error\ndata: {\"type\":\"error\",\"error\":{\"type\":\"api_error\",\"message\":\"The miniforge model gateway ended"))
    (is (= fixture/token (redact/redact (:redactor ctx) value)))
    (is (= ::transport (:transport ctx)))))
