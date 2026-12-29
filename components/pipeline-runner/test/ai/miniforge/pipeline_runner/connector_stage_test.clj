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
(ns ai.miniforge.pipeline-runner.connector-stage-test
  "What a publish stage that was running when its process died is taken to
   have done."
  (:require
   [ai.miniforge.pipeline-runner.connector-stage :refer [interrupted-publish]]
   [ai.miniforge.pipeline-runner.messages :as msg]
   [ai.miniforge.pipeline-runner.record-fixtures :refer [sink stage]]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private records
  "What the publish stage read."
  [{:id "a"} {:id "b"}])

(def ^{:stratum 0} ^:private earlier
  "A run that delivered the first record at the publish stage, as
   `record-outcomes/record-outcomes` lists it."
  {:pipeline-run/record-outcomes [{:record/id         "a"
                                   :record/deliveries {"Publish" :delivered}}]})

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} deliveries-after
  "[[record-id delivery] ...], as listed by a publish stage with `config`
   that was interrupted, in a run that goes on from `recovers`, nil for
   none."
  [config recovers]
  (let [publish    (stage "Publish" :publish config [])
        connectors {:sink (sink (atom []) {})}
        context    {:pipeline/record-id    :id
                    :pipeline-run/recovers recovers}
        result     (interrupted-publish publish connectors context records)]
    (mapv (juxt :record/id :record/delivery) (:publish/deliveries result))))

(deftest ^{:stratum 1} test-an-interrupted-publish-fails-its-stage
  (testing "given a publish stage whose process died → it fails as interrupted, and says so"
    (let [publish (stage "Publish" :publish {} [])
          result  (interrupted-publish publish {:sink (sink (atom []) {})} {:pipeline/record-id :id} records)]
      (is (= [:failed :interrupted] [(:status result) (:error-kind result)]))
      (is (= (msg/t :run/publish-interrupted {:name "Publish"}) (:error-message result))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-an-interrupted-publish-leaves-what-was-due-unknown
  (testing "given no earlier run → the delivery of each record is unknown"
    (is (= [["a" :unknown] ["b" :unknown]] (deliveries-after {} nil))))
  (testing "given an earlier run that delivered one record → that delivery stands, and only the other is unknown"
    (is (= [["b" :unknown] ["a" :delivered]] (deliveries-after {} earlier))))
  (testing "given a stage that writes its whole target → nothing that an earlier run delivered stands"
    (is (= [["a" :unknown] ["b" :unknown]] (deliveries-after {:publish-mode :overwrite} earlier)))))
