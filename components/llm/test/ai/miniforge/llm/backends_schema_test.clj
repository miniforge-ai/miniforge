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
(ns ai.miniforge.llm.backends-schema-test
  "llm/backends.edn is validated against its schema as it loads, and a
   refused file fails the load naming the refused value's path."
  (:require
   [ai.miniforge.llm.protocols.impl.llm-client.backend-schema :as backend-schema]
   [ai.miniforge.llm.protocols.impl.llm-client.settings :as settings]
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is testing]]
   [slingshot.slingshot :refer [try+]])
  (:import
   (java.io File)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} shipped
  (edn/read-string (slurp (io/resource "llm/backends.edn"))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-the-shipped-file-is-valid
  (is (nil? (backend-schema/invalid-path shipped))))

(deftest ^{:stratum 1} test-a-refused-gateway-value-is-named-by-its-path
  (doseq [[label f path]
          [["a missing field" #(update % :gateway dissoc :upstream) [:claude :gateway :upstream]]
           ["an http upstream" #(assoc-in % [:gateway :upstream] "http://api.anthropic.com") [:claude :gateway :upstream]]
           ["an unknown field" #(assoc-in % [:gateway :drain-msec] 5000) [:claude :gateway :drain-msec]]
           ["an upper-case header" #(assoc-in % [:gateway :credential-header] "X-Api-Key")
            [:claude :gateway :credential-header]]
           ["a HEAD route not local" #(update-in % [:gateway :routes 2] dissoc :local) [:claude :gateway :routes 2]]
           ["a local answer other than 204" #(assoc-in % [:gateway :routes 2 :local :status] 200)
            [:claude :gateway :routes 2 :local :status]]
           ["a provider selector that is no variable name" #(assoc-in % [:gateway :provider-env 0] "use bedrock")
            [:claude :gateway :provider-env 0]]]]
    (is (= path (backend-schema/invalid-path (update shipped :claude f))) label))
  (testing "given a backend key that is not a keyword → the path names the key"
    (is (= ["claude"] (backend-schema/invalid-path {"claude" {}})))))

(deftest ^{:stratum 1} test-a-refused-file-fails-the-load-with-the-path
  (let [f (doto (File/createTempFile "backends" ".edn") (.deleteOnExit))]
    (spit f (pr-str (assoc-in shipped [:claude :gateway :upstream] "http://api.anthropic.com")))
    (let [real   io/resource
          thrown (with-redefs [io/resource (fn [n & more]
                                             (if (= "llm/backends.edn" n) (io/as-url f) (apply real n more)))]
                   (try+ (#'settings/load-backend-data) nil
                         (catch [:anomaly/category :anomalies/incorrect] a a)))]
      (is (= [:claude :gateway :upstream] (:backends/path thrown)))
      (is (re-find #"llm/backends\.edn is invalid at \[:claude :gateway :upstream\]" (str (:anomaly/message thrown)))))
    (.delete f)))
