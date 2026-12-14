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
(ns ai.miniforge.publish-effect.interface-test
  (:require
   [ai.miniforge.publish-effect.fixtures :refer [payload write]]
   [clojure.test :refer [deftest is testing]])
  (:import
   (java.time LocalDate)))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-a-key-names-who-writes-what-where
  (let [key-of (fn [identity content] (:operation/key (write content identity)))
        key    (key-of {} payload)]
    (is (= key (key-of {} {:title "other content"})))
    (doseq [other [{:tenant-id (random-uuid)} {:run-id (random-uuid)} {:stage-id (random-uuid)}
                   {:target "handbook/travel"} {:target-revision "8"} {:target-revision nil}]]
      (is (not= key (key-of other payload)) (pr-str other)))
    (testing "an earlier write gives its own"
      (is (= key (key-of {:run-id (random-uuid) :key key} payload))))))

(deftest ^{:stratum 0} test-a-write-that-cannot-be-named-is-refused
  (doseq [operation [(write {} {:target " "})
                     (write {} {:target nil})
                     (write {} {:target-revision ""})
                     (write {:on (LocalDate/of 2026 12 14)})
                     (write {:title (Object.)})]]
    (is (= :invalid-input (:anomaly/type operation)))))

(comment
  (test-a-key-names-who-writes-what-where))
