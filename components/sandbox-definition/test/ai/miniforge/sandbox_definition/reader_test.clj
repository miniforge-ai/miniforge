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
   [ai.miniforge.sandbox-definition.interface :as definition]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} sample
  (slurp (io/resource "config/sandbox-definition/orders.edn")))

(def ^{:stratum 0} limits
  "The example fits these bounds with room for a few optional fields."
  {:bytes 2048 :depth 8 :lifetime-seconds 3600})

(def ^{:stratum 0} golden
  "Independently normalized with the runtime canonical encoder."
  "bf4e89c3f3efda66b5870b3ff452e40ddcb9254e1119a2f381096cf2d26ad037")

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} closed-edn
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

(deftest ^{:stratum 1} normalized-definition
  (let [parsed (definition/read-definition limits sample)
        explicit (str/replace sample ":id" ":egress :none :preview :disabled :id")]
    (is (= golden (:digest parsed)))
    (is (= parsed (definition/read-definition limits explicit)))
    (is (= [] (get-in parsed [:definition :services 0 :ports])))
    (is (= [:db :api] (:order parsed)))))
