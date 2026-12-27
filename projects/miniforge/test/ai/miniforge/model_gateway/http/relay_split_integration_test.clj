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
(ns ai.miniforge.model-gateway.http.relay-split-integration-test
  "The relay's split sweep: each form of the credential value split at
   every point `split-points` gives, a few hundred relays. Under babashka
   on a loaded host it passes 100 ms, so it runs with the project's tests
   (`bb test:integration`) and not with the brick's; the brick splits each
   form once, before its last byte, under the JVM and babashka."
  (:require
   [ai.miniforge.model-gateway.http.relay-test :as relay-test]
   [ai.miniforge.model-gateway.redact :as redact]
   [ai.miniforge.model-gateway.request-test :as fixture]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-each-form-split-at-every-point-reaches-the-client-as-the-token
  (testing "given each form of the value split at every sweep point → the client gets the token's form, never the value's"
    (doseq [v (remove nil? (redact/forms (.getBytes ^String relay-test/value "UTF-8")))
            :let [whole (str "data: x" v "y\n\n")]
            i (relay-test/split-points whole 7 (count v))]
      (let [[_ body] (relay-test/streamed-text relay-test/ctx [(subs whole 0 i) (subs whole i)] false)]
        (is (= (redact/redact (relay-test/redactor-for relay-test/value fixture/token) whole) body) (str "split at " i))
        (is (not (str/includes? body v)) (str "split at " i))))))
