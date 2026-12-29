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
   [malli.core :as m]
   [slingshot.slingshot :refer [try+]])
  (:import
   (java.io File)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} shipped
  (edn/read-string (slurp (io/resource "llm/backends.edn"))))

(def ^{:stratum 0} drain-ms
  "The drain time §5.8.1 gives the :claude backend's gateway."
  5000)

(def ^{:stratum 0} unparseable-upstream
  "An upstream with a space in its host, which `java.net.URI` refuses to
   parse."
  "https://api anthropic.com")

(defn- ^{:stratum 0} load-data
  "What `load-backend-data` returns when llm/backends.edn holds `data`, or
   the `:anomalies/incorrect` anomaly it throws. Only that resource is
   redefined: the llm message catalog loads through `io/resource` too."
  [data]
  (let [f    (doto (File/createTempFile "backends" ".edn") (.deleteOnExit))
        real io/resource]
    (spit f (pr-str data))
    (try+
      (with-redefs [io/resource (fn [n & more]
                                  (if (= "llm/backends.edn" n) (io/as-url f) (apply real n more)))]
        (#'settings/load-backend-data))
      (catch [:anomaly/category :anomalies/incorrect] a a)
      (finally (.delete f)))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} refused-values
  "`[label ks value]`: `value` at `ks` in the :claude backend's `:gateway`
   map is refused, and the refusal names that path."
  [["an http upstream" [:upstream] "http://api.anthropic.com"]
   ["an upstream with an upper-case scheme" [:upstream] "HTTPS://api.anthropic.com"]
   ["an upstream with no host" [:upstream] "https://?x=1"]
   ["an upstream port that is not a number" [:upstream] "https://api.anthropic.com:abc"]
   ["an upstream port past 65535" [:upstream] "https://api.anthropic.com:65536"]
   ["an upstream with user info" [:upstream] "https://user@api.anthropic.com"]
   ["an upstream with a path" [:upstream] "https://api.anthropic.com/v1"]
   ["an upstream with a query" [:upstream] "https://api.anthropic.com?x=1"]
   ["an upstream with a fragment" [:upstream] "https://api.anthropic.com#f"]
   ["an upstream that does not parse" [:upstream] unparseable-upstream]
   ["an unknown field" [:drain-msec] drain-ms]
   ["a drain time of zero" [:drain-ms] 0]
   ["a drain time that is not a number" [:drain-ms] "5000"]
   ["a secret wait of zero" [:secret-wait-ms] 0]
   ["a secret wait that is not a number" [:secret-wait-ms] "30000"]
   ["a build ceiling of zero" [:build-timeout-ms] 0]
   ["a negative build ceiling" [:build-timeout-ms] -900000]
   ["a build ceiling that is not an integer" [:build-timeout-ms] 900000.5]
   ["an upper-case header" [:credential-header] "X-Api-Key"]
   ["auth headers without the client header" [:auth-headers] ["x-api-key"]]
   ["auth headers without the credential header" [:auth-headers] ["authorization"]]
   ["a route path with a query" [:routes 0 :path] "/v1/messages?debug=1"]
   ["a route path with a fragment" [:routes 0 :path] "/v1/messages#fragment"]
   ["a route path with a control character" [:routes 0 :path] "/v1/messages\u0000"]
   ["a route path with a non-ASCII letter" [:routes 0 :path] "/v1/m\u00e9ssages"]
   ["a route path with a bad escape" [:routes 0 :path] "/v1/%zz"]
   ["a route path not led by a slash" [:routes 0 :path] "v1/messages"]
   ["a scheme with a space" [:client-header :scheme] "Bea rer"]
   ["a scheme with a trailing space" [:client-header :scheme] "Bearer "]
   ["a scheme with a line break" [:client-header :scheme] "Bearer\r\n"]
   ["an empty scheme" [:client-header :scheme] ""]
   ["a local answer other than 204" [:routes 2 :local :status] 200]
   ["an event name with line feeds" [:stream-interrupted :event] "error\n\ndata: {}\n\n"]
   ["an event name with a carriage return" [:stream-interrupted :event] "error\r"]
   ["an error that is not a map" [:stream-interrupted :data :error] "invalid"]
   ["a provider selector that is no variable name" [:provider-env 0] "use bedrock"]])

(def ^{:stratum 1} accepted-values
  "`[label ks value]`: `value` at `ks` in the :claude backend's `:gateway`
   map passes."
  [["an upstream with a port" [:upstream] "https://api.anthropic.com:8443"]
   ["an interrupted-stream event with no error" [:stream-interrupted :data] {:type "error"}]
   ["an interrupted-stream error of nil" [:stream-interrupted :data :error] nil]
   ["a drain time" [:drain-ms] drain-ms]
   ["a secret wait" [:secret-wait-ms] 45000]
   ["a build ceiling" [:build-timeout-ms] 1800000]
   ["a lower-case scheme" [:client-header :scheme] "bearer"]
   ["a route path with escapes and sub-delimiters" [:routes 0 :path] "/v1/a:b@c/%7Bid%7D;v=1"]
   ["the root path" [:routes 0 :path] "/"]])

(defn- ^{:stratum 1} invalid-path-with
  "`invalid-path` of the shipped file with `value` at `ks` in the :claude
   backend's `:gateway` map."
  [ks value]
  (backend-schema/invalid-path (assoc-in shipped (into [:claude :gateway] ks) value)))

(deftest ^{:stratum 1} test-an-upstream-that-does-not-parse-is-not-an-origin
  (testing "given an upstream that does not parse → false, not a throw"
    (is (false? (#'backend-schema/https-origin? unparseable-upstream)))))

(deftest ^{:stratum 1} test-a-header-name-is-a-lower-case-http-token
  (testing "given lower-case HTTP tokens with `_`, `.` and the other token characters → they pass"
    (doseq [h ["x_api_key" "x.api.key" "x-api-key" "a!#$%&'*+^`|~"]]
      (is (m/validate backend-schema/HeaderName h) h)))
  (testing "given an upper-case letter, a space, a separator, a line feed or nothing → refused"
    (doseq [h ["X-Api-Key" "x api" "x:api" "x/api" "x\napi" ""]]
      (is (not (m/validate backend-schema/HeaderName h)) h)))
  (testing "given a credential header with `_` that the auth headers name → the file passes"
    (is (nil? (backend-schema/invalid-path
               (-> shipped
                   (assoc-in [:claude :gateway :credential-header] "x_api_key")
                   (update-in [:claude :gateway :auth-headers] conj "x_api_key")))))))

(deftest ^{:stratum 1} test-the-shipped-file-is-valid
  (testing "given the shipped file → no path"
    (is (nil? (backend-schema/invalid-path shipped)))))

(deftest ^{:stratum 1} test-a-refused-file-fails-the-load-with-the-path
  (testing "given an http upstream → the load throws the anomaly with the path"
    (let [thrown (load-data (assoc-in shipped [:claude :gateway :upstream] "http://api.anthropic.com"))]
      (is (= [:claude :gateway :upstream] (:backends/path thrown)))
      (is (re-find #"llm/backends\.edn is invalid at \[:claude :gateway :upstream\]"
                   (str (:anomaly/message thrown)))))))

(deftest ^{:stratum 1} test-a-gateway-drain-time-loads
  (testing "given a :gateway map with :drain-ms 5000 → the file loads with it"
    (is (= drain-ms (get-in (load-data (assoc-in shipped [:claude :gateway :drain-ms] drain-ms))
                            [:claude :gateway :drain-ms])))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-refused-gateway-value-is-named-by-its-path
  (testing "given a refused value → the path names it"
    (doseq [[label ks value] refused-values]
      (is (= (into [:claude :gateway] ks) (invalid-path-with ks value)) label)))
  (testing "given a missing field → the path names the field"
    (is (= [:claude :gateway :upstream]
           (backend-schema/invalid-path (update-in shipped [:claude :gateway] dissoc :upstream)))))
  (testing "given a HEAD route that is not local → the path names the route"
    (is (= [:claude :gateway :routes 2]
           (backend-schema/invalid-path (update-in shipped [:claude :gateway :routes 2] dissoc :local)))))
  (testing "given a backend key that is not a keyword → the path names the key"
    (is (= ["claude"] (backend-schema/invalid-path {"claude" {}})))))

(deftest ^{:stratum 2} test-an-accepted-gateway-value-passes
  (testing "given an accepted value → no path"
    (doseq [[label ks value] accepted-values]
      (is (nil? (invalid-path-with ks value)) label))))
