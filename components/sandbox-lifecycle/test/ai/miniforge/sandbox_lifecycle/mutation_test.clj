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
(ns ai.miniforge.sandbox-lifecycle.mutation-test
  (:require
   [ai.miniforge.sandbox-lifecycle.interface :as lifecycle]
   [cheshire.core :as json]
   [clojure.string :as str]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} cancel (str "/v1/operations/" (random-uuid) "/cancel"))

(def ^{:stratum 0} actions "/v1/environments/sample_2/actions/")

(def ^{:stratum 0} digest (apply str (repeat 64 "a")))

(def ^{:stratum 0} fence {"leaseId" "lease-1" "leaseGeneration" 2})

(def ^{:stratum 0} revision {"expectedRevision" 0})

(def ^{:stratum 0} base {"version" "1.0"})

(defn ^{:stratum 0} read-body [path keys text]
  (lifecycle/decode-mutation path keys 4096 (.getBytes ^String text "UTF-8")))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} cases
  [["/v1/plans" {} {"project" "shop" "definition" "example/orders" "definitionVersion" "1"}]
   ["/v1/environments" {} {"planRef" "orders" "planDigest" digest}]
   [cancel {} {"operationRevision" 0}]
   [(str actions "destroy") revision {"confirm" true}]
   [(str actions "clone") (merge revision fence) {"destinationProject" "elsewhere"}]
   [(str actions "revoke-preview") revision {"previewId" "private"}]
   [(str actions "reset") (merge revision fence) {"confirm" true}]
   [(str actions "exec") (merge revision fence) {"argv" ["run" "a}\\\"[{" ""]}]
   [(str actions "write-file") (merge revision fence) {"path" "a/b" "content" "YQ=="}]
   [(str actions "preview") (merge revision fence) {"lifetimeSeconds" 9}]])

(defn ^{:stratum 1} invalid? [path body]
  (= [:invalid-input {}] ((juxt :anomaly/type :anomaly/data) (read-body path ["K"] (json/generate-string body)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} only-the-registered-command
  (doseq [[path control args] cases]
    (let [body (assoc (merge base control) "arguments" args)
          read! #(read-body path ["Key_a-1"] (json/generate-string %))]
      (is (= {:path path :key "Key_a-1" :body body} (read! body)))
      (is (= (read! body) (read! (into (sorted-map) body))))
      (doseq [k (keys body)]
        (is (invalid? path (dissoc body k)))
        (is (invalid? path (assoc body k nil))))
      (doseq [k (keys args)]
        (is (invalid? path (update body "arguments" dissoc k)))
        (is (invalid? path (assoc-in body ["arguments" k] nil))))
      (when (get control "leaseId")
        (is (invalid? path (dissoc body "leaseId" "leaseGeneration"))))
      (doseq [bad [(assoc body "version" "1.1") (assoc body "caller" "admin")
                   (assoc-in body ["arguments" "allow"] true)
                   (if (get control "leaseId") (assoc body "leaseGeneration" 0) (merge body fence))
                   (assoc body "expectedRevision" 9007199254740992)]]
        (is (invalid? path bad)))
      (doseq [bad [(str path "/") (str path "?") (str/upper-case path) "/v1/environments/../actions/reset"]]
        (is (invalid? bad body))))))

(deftest ^{:stratum 2} malformed-mutations
  (let [body (assoc base "arguments" {"planRef" "p" "planDigest" digest})
        route "/v1/environments"
        text (json/generate-string body)
        data (.getBytes text "UTF-8")]
    (is (not= (:anomaly/message (read-body route [] text))
              (:anomaly/message (lifecycle/decode-event "1.0" 4096 data))))
    (doseq [keys [nil [] ["same" "same"] ["a" "b"] [""] ["k\n"] ["a.b"] ["é"] [(apply str (repeat 129 "a"))]]]
      (is (= :invalid-input (:anomaly/type (read-body route keys text)))))
    (doseq [bad [(str text " null") (str text text) (str text ",") (str/replace text "}" ",}")
                 (str/replace text "\"version\"" "\"version\":\"1.0\",\"version\"")
                 (str/replace text "\"planRef\"" "\"planRef\":\"q\",\"plan\\u0052ef\"")]]
      (is (= :invalid-input (:anomaly/type (read-body route ["x"] bad)))))
    (doseq [[n input] [[(dec (alength data)) data] [1 (byte-array [-1])] [4096 text] [nil data]
                       [30000 (.getBytes (apply str (repeat 25000 "[")) "UTF-8")]]]
      (is (= :invalid-input (:anomaly/type (lifecycle/decode-mutation route ["x"] n input)))))
    (is (invalid? route (assoc-in body ["arguments" "planDigest"] (str/upper-case digest))))
    (is (invalid? cancel (assoc base "arguments" {"operationRevision" 1.0})))
    (doseq [[op args] [["exec" {"argv" []}] ["exec" {"argv" ["  "]}] ["exec" {"argv" ["a" "a\u0000"]}]
                       ["write-file" {"path" "../x" "content" "YQ=="}] ["write-file" {"path" "/x" "content" ""}]
                       ["write-file" {"path" "x" "content" "YR=="}] ["write-file" {"path" "x" "content" "YQ"}]
                       ["preview" {"lifetimeSeconds" 0}] ["reset" {"confirm" false}]]]
      (is (invalid? (str actions op) (assoc (merge base revision fence) "arguments" args))))))

(deftest ^{:stratum 2} unicode-and-numeric-boundaries
  (let [sample (assoc (merge base fence revision) "arguments" {"argv" ["run" "value"]})
        text (json/generate-string sample)
        decode #(read-body (str actions "exec") ["key"] (str/replace text "value" %))]
    (is (= "😀" (get-in (decode "\\ud83d\\ude00") [:body "arguments" "argv" 1])))
    (doseq [bad ["\\ud83d" "\\ude00" "\\ude00\\ud83d" "\\u0000"]]
      (is (= :invalid-input (:anomaly/type (decode bad)))))
    (doseq [value ["1e0" "0.0" "-1" "9007199254740992"]]
      (let [wire (str "{\"arguments\":{\"operationRevision\":" value "},\"version\":\"1.0\"}")]
        (is (= :invalid-input (:anomaly/type (read-body cancel ["key"] wire))))))
    (is (not (invalid? cancel (assoc base "arguments" {"operationRevision" 9007199254740991}))))))
