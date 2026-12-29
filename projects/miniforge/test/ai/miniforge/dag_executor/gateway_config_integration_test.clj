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
(ns ai.miniforge.dag-executor.gateway-config-integration-test
  "The config `gateway-config` builds from the packaged `:claude` gateway
   declaration, read back from its EDN text as the sidecar reads its mounted
   file, passes the gateway program's own startup check, `config-problem`,
   which `-main` runs on that file. It joins the executor's gateway plan and
   the gateway program, two bricks, so it runs with the project's tests."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.gateway :as gateway]
   [ai.miniforge.llm.interface :as llm]
   [ai.miniforge.model-gateway.main :as main]
   [clojure.edn :as edn]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} fake-value
  "A visibly fake API key."
  "sk-ant-api03-FAKE-TEST-VALUE-notarealkey0notarealkey0")

(def ^{:stratum 0} names #{"ANTHROPIC_API_KEY" "CLAUDE_CODE_OAUTH_TOKEN"})

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} config-from
  "The gateway's config for a `:claude` launch with `declaration` and a
   capsule time limit of `limit-ms`, 10 minutes when not given, as the
   gateway reads it back from the EDN text of its config file."
  ([declaration] (config-from declaration 600000))
  ([declaration limit-ms]
   (let [resolved (:data (gateway/resolve-gateway :claude declaration names {} {"ANTHROPIC_API_KEY" fake-value}))]
     (edn/read-string (pr-str (gateway/gateway-config resolved (gateway/lifetime-ms resolved limit-ms)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-the-packaged-declarations-config-passes-the-gateways-startup-check
  (let [packaged (get-in llm/backends [:claude :gateway])]
    (testing "given the packaged :claude declaration → the startup check accepts its config"
      (is (nil? (main/config-problem (config-from packaged)))))
    (testing "given the packaged declaration with :drain-ms 12500 → the config holds 12500 and passes the check"
      (let [config (config-from (assoc packaged :drain-ms 12500))]
        (is (= 12500 (:drain-ms config)))
        (is (nil? (main/config-problem config)))))
    (testing "given the packaged declaration without :drain-ms → the config holds the fallback and passes the check"
      (let [config (config-from (dissoc packaged :drain-ms))]
        (is (= gateway/default-drain-ms (:drain-ms config)))
        (is (nil? (main/config-problem config)))))
    (testing "given the longest task timeout's limit → the config's lifetime passes the check"
      (let [config (config-from packaged (* (quot Long/MAX_VALUE 1000) 1000))]
        (is (= Long/MAX_VALUE (:lifetime-ms config)))
        (is (nil? (main/config-problem config)))))))
