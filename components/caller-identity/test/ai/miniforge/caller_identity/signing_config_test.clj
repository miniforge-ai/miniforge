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
(ns ai.miniforge.caller-identity.signing-config-test
  "The signed-request skew comes from EDN config with a schema; a config that does not
   load or validate is a fault, never the default."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.caller-identity.reference.signing-config :as signing-config]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.io StringReader]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private shipped-skew-seconds
  "The skew `config/caller-identity/signed-requests.edn` ships: five minutes covers
   callers whose clocks NTP keeps."
  300)

(defn- ^{:stratum 0} read-text
  [text]
  (signing-config/settings (StringReader. text)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-the-skew-comes-from-config
  (testing "given the shipped config → the shipped skew"
    (is (= {:max-skew-seconds shipped-skew-seconds}
           (signing-config/settings (io/resource signing-config/config-resource)))))
  (testing "given no skew → the default; the largest allowed skew → taken"
    (is (= {:max-skew-seconds signing-config/default-max-skew-seconds}
           (read-text "{:caller-identity/signed-requests {}} ; approved skew\n")))
    (is (= {:max-skew-seconds signing-config/max-allowed-skew-seconds}
           (read-text (str "{:caller-identity/signed-requests {:max-skew-seconds "
                           signing-config/max-allowed-skew-seconds "}}")))))
  (testing "given a skew of 0, one past the largest, another key or no config map → invalid, not the default"
    (doseq [text ["{:caller-identity/signed-requests {:max-skew-seconds 0}}"
                  (str "{:caller-identity/signed-requests {:max-skew-seconds "
                       (inc signing-config/max-allowed-skew-seconds) "}}")
                  "{:caller-identity/signed-requests {:skew 5}}"
                  "{}"]]
      (is (= :anomalies.caller-identity/invalid-signing-config (anomaly/subtype (read-text text))) text)))
  (testing "given invalid EDN or more than one form → unreadable"
    (doseq [text ["{:caller-identity/signed-requests"
                  "{:caller-identity/signed-requests {}} {}"
                  "{:caller-identity/signed-requests {}} ]"]]
      (is (= :anomalies.caller-identity/unreadable-signing-config (anomaly/subtype (read-text text))) text))))
