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
   and the fallbacks apply when config is silent."
  (:require
   [ai.miniforge.config.interface :as config]
   [ai.miniforge.webhook-intake.listener-config :as sut]
   [clojure.test :refer [deftest is testing]]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} configured
  "Limits unlike the fallbacks, so a lookup that ignores config shows."
  {:webhook-intake/stop-timeout-ms 1234
   :webhook-intake/max-body-bytes 4096})

(deftest ^{:stratum 0} shipped-config-test
  (testing "config/webhook-intake/listener.edn passes its schema and is what the listener loads"
    (let [shipped (config/read-config-resource-or sut/config-resource nil)]
      (is (m/validate sut/config-schema shipped))
      (is (= shipped @sut/loaded))
      (is (contains? shipped :webhook-intake/stop-timeout-ms))
      (is (contains? shipped :webhook-intake/max-body-bytes)))))

;------------------------------------------------------------------------------ Layer 1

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
