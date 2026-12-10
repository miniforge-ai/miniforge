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
(ns ai.miniforge.webhook-intake.listener-config-test
  "The shipped listener limits pass their schema, the lookups read them,
   the fallbacks apply when the file is absent; a bad file is refused."
  (:require
   [ai.miniforge.config.interface :as config]
   [ai.miniforge.webhook-intake.listener-config :as sut]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [malli.core :as m]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} configured
  "Limits unlike the fallbacks, so a lookup that ignores config shows."
  {:webhook-intake/stop-timeout-ms 1234
   :webhook-intake/max-body-bytes 4096})

(defn ^{:stratum 0} with-resource
  "Call `f` with classpath resource `path` holding `text`, or absent when
   `text` is nil."
  [path text f]
  (let [real io/resource
        url (when text (let [file (java.io.File/createTempFile "config" ".edn")]
                         (.deleteOnExit file)
                         (spit file text)
                         (io/as-url file)))]
    (with-redefs [io/resource (fn ([n] (if (= path n) url (real n))) ([n loader] (real n loader)))]
      (f))))

(deftest ^{:stratum 0} shipped-config-test
  (testing "config/webhook-intake/listener.edn passes its schema and is what the listener loads"
    (let [shipped (config/read-config-resource-or sut/config-resource nil)]
      (is (m/validate sut/config-schema shipped))
      (is (= shipped (sut/load-config)))
      (is (contains? shipped :webhook-intake/stop-timeout-ms))
      (is (contains? shipped :webhook-intake/max-body-bytes)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} load-config-test
  (testing "an absent file gives the fallbacks"
    (with-resource sut/config-resource nil
      #(do (is (= {} (sut/load-config)))
           (is (= sut/default-max-body-bytes (sut/max-body-bytes (sut/load-config)))))))
  (testing "a file that is not an EDN map refuses with an :invalid-input anomaly naming it and the error"
    (doseq [[text error] [["{:webhook-intake/stop-timeout-ms" "EOF while reading"] ["[5000]" "not a map"]]]
      (let [refusal (with-resource sut/config-resource text
                      #(try+ (sut/load-config) (catch [:anomaly/type :invalid-input] refusal refusal)))]
        (is (= :invalid-input (:anomaly/type refusal)) text)
        (is (str/includes? (str (:anomaly/message refusal)) sut/config-resource) text)
        (is (str/includes? (str (:anomaly/message refusal)) error) text))))
  (testing "a value that fails the schema refuses with an :invalid-input anomaly naming the key"
    (doseq [[bad k] [[{:webhook-intake/stop-timeout-ms 0} :webhook-intake/stop-timeout-ms]
                     [{:webhook-intake/max-body-bytes (inc sut/max-body-bytes-ceiling)} :webhook-intake/max-body-bytes]
                     [{:webhook-intake/max-body sut/default-max-body-bytes} :webhook-intake/max-body]]]
      (let [refusal (try+ (sut/load-config bad) (catch [:anomaly/type :invalid-input] refusal refusal))]
        (is (= :invalid-input (:anomaly/type refusal)) (pr-str bad))
        (is (str/includes? (str (:anomaly/message refusal)) (str k)) (pr-str bad))))))

(deftest ^{:stratum 1} lookups-test
  (testing "a configured value wins over the fallback"
    (is (= (:webhook-intake/stop-timeout-ms configured) (sut/stop-timeout-ms configured)))
    (is (= (:webhook-intake/max-body-bytes configured) (sut/max-body-bytes configured))))
  (testing "silent config gets the fallbacks"
    (is (= sut/default-stop-timeout-ms (sut/stop-timeout-ms {})))
    (is (= sut/default-max-body-bytes (sut/max-body-bytes {})))))

(deftest ^{:stratum 1} config-schema-test
  (testing "the schema takes positive limits up to the body ceiling"
    (is (m/validate sut/config-schema configured))
    (is (m/validate sut/config-schema {:webhook-intake/max-body-bytes sut/max-body-bytes-ceiling})))
  (testing "it rejects a zero, a body limit over the ceiling, a string and an unknown key"
    (is (not (m/validate sut/config-schema {:webhook-intake/stop-timeout-ms 0})))
    (is (not (m/validate sut/config-schema {:webhook-intake/max-body-bytes (inc sut/max-body-bytes-ceiling)})))
    (is (not (m/validate sut/config-schema {:webhook-intake/max-body-bytes "5MiB"})))
    (is (not (m/validate sut/config-schema {:webhook-intake/max-body sut/default-max-body-bytes})))))
