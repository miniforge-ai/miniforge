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
(ns ai.miniforge.sandbox-definition.reader-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.sandbox-definition.fixtures :refer [golden limits sample]]
   [ai.miniforge.sandbox-definition.interface :as definition]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} closed-edn
  (doseq [prefix ["#_1 " "#=42 " "#inst \"2000\" " "#uuid \"inert\" " "^:private "]]
    (is (anomaly/anomaly? (definition/read-definition limits (str prefix sample)))))
  (doseq [bad [(str sample " {}") (str sample sample)
               (str/replace sample ":version" ":extra 1 :version")
               (str/replace sample ":version" ":version 1 :version")
               (str/replace sample ":db :artifact" ":db :unexpected 1 :artifact")
               (str/replace sample ":seed 4281" ":seed 04281")
               (str/replace sample ":seed 4281" ":seed 4281N")
               (str/replace sample "8080" "65536")
               (str/replace sample ":synthetic" ":empty")
               (str/replace sample ":id" ":preview {:service :db :port 8080} :id")
               (str/replace sample ":id" ":egress :unrestricted :id")]]
    (testing "Invalid fields and reader forms are rejected"
      (is (anomaly/anomaly? (definition/read-definition limits bad)))))
  (doseq [bound [:depth :bytes :lifetime-seconds]]
    (is (anomaly/anomaly? (definition/read-definition (assoc limits bound 1) sample)))))

(deftest ^{:stratum 0} normalized-definition
  (let [parsed (definition/read-definition limits sample)
        explicit (str/replace sample ":id" ":egress :none :preview :disabled :id")]
    (is (= golden (:digest parsed)))
    (is (= parsed (definition/read-definition limits explicit)))
    (is (= [] (get-in parsed [:definition :services 0 :ports])))
    (is (= [:db :api] (:order parsed)))))

(deftest ^{:stratum 0} graph-and-endpoints
  (doseq [[before after] [[":db :artifact" ":api :artifact"]
                          [":db :artifact" ":db :depends-on [:api] :artifact"]
                          ["[:db]" "[:missing]"]
                          ["[:db]" "[:db :db]"]
                          ["8080" "8080 8080"]
                          [":service :api" ":service :missing"]
                          ["60}" "1801}"]
                          [":id" ":preview {:service :api :port 80} :id"]
                          [":id" ":preview {:service :api :port 8080 :open 1} :id"]]]
    (is (anomaly/anomaly? (definition/read-definition limits (str/replace sample before after)))))
  (let [with-ties (str/replace sample ":services [" ":services [{:name :web :artifact :example/web :depends-on [:db]} ")]
    (is (= [:db :web :api] (:order (definition/read-definition limits with-ties)))))
  (let [enabled (str/replace sample ":id" ":egress :restricted :preview {:service :api :port 8080} :id")
        result (definition/read-definition limits enabled)]
    (is (= {:service :api :port 8080} (get-in result [:definition :preview])))
    (is (not= golden (:digest result)))))

(deftest ^{:stratum 0} reject-lossy-or-ambiguous-input
  (doseq [bad [(str sample " :ai.miniforge.sandbox-definition.input/end")
               (str/replace sample "4281" "9007199254740992")
               (str/replace sample "4281" "-9007199254740992")
               (str/replace sample "4281" "0x10")
               (str/replace sample "4281" "1.0")
               (str/replace sample "4281" "1e1")
               (str/replace sample "00Z" "00.0Z")
               (str/replace sample "00Z" "00+00:00")
               (str/replace sample "1.0.0" "\\uD800")
               (str/replace sample ":example/orders" ":orders")
               (str/replace sample ":example/orders" ":example/orders :description #inst \"2026\"")
               (str/replace sample ":seed 4281" "")]]
    (is (anomaly/anomaly? (definition/read-definition limits bad))))
  (let [quoted (str/replace sample ":id" ":description \"#_1 [[;]]\" :id")]
    (is (= "#_1 [[;]]" (get-in (definition/read-definition limits quoted) [:definition :description])))))

(deftest ^{:stratum 0} numeric-boundaries-match-the-edn-reader
  (doseq [space ["\u2003" "\u001C" "\u3000" "\t" ","]]
    (let [read-seed (fn [n]
                      (definition/read-definition limits
                                                  (str/replace sample ":seed 4281" (str ":seed" space n space))))]
      (doseq [bad ["0x10" "010" "1e2" "5N"]]
        (is (anomaly/anomaly? (read-seed bad))))
      (is (= golden (:digest (read-seed "4281")))))))

(deftest ^{:stratum 0} multibyte-definition-at-the-byte-limit
  (let [description "Café 東京"
        text (str/replace sample ":id" (str ":description " (pr-str description) " :id"))
        size (alength (.getBytes text "UTF-8"))
        parse #(definition/read-definition (assoc limits :bytes %) text)]
    (is (< (count text) (dec size)))
    (is (anomaly/anomaly? (parse (dec size))))
    (is (= description (get-in (parse size) [:definition :description])))))
