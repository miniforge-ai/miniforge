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
(ns ai.miniforge.publish-effect.turn-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.effect-transaction.interface :as fx]
   [ai.miniforge.publish-effect.fixtures :refer [in-own-directory new-directory]]
   [ai.miniforge.publish-effect.turn :as turn]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing use-fixtures]]))

(use-fixtures :each in-own-directory)

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} had-it [directory key]
  (turn/with-turn directory key (constantly :had-it)))

(deftest ^{:stratum 0} test-a-turn-returns-the-conflict-it-was-for
  (let [own (anomaly/sub-anomaly :conflict :anomalies.effect-transaction/id-conflict
                                 "EffectTransaction identity is already durable and cannot be replaced"
                                 {:effect/id (random-uuid)})]
    (is (= own (turn/with-turn (new-directory) (random-uuid) (constantly own))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-one-turn-at-a-time
  (let [directory (new-directory)
        key       (random-uuid)
        again     #(had-it directory key)]
    (doseq [[who hold!] {"this process"    turn/with-turn
                         "another process" fx/with-record-lock}]
      (testing (str who " has the turn")
        (let [refused (hold! directory key again)]
          (is (= :conflict (:anomaly/type refused)))
          (is (= key (get-in refused [:anomaly/data :operation/key])))
          (is (str/includes? (:anomaly/message refused) "another delivery of it is under way")))
        (is (= :had-it (again)) "until it has ended")))
    (is (= :had-it (turn/with-turn directory key #(had-it directory (random-uuid)))) "another key is free")
    (is (= :had-it (turn/with-turn directory key #(had-it (new-directory) key))) "so is another directory")))

(deftest ^{:stratum 1} test-a-turn-ends-with-what-it-was-for
  (let [directory (new-directory)
        key       (random-uuid)]
    (is (thrown? ArithmeticException (turn/with-turn directory key #(/ 1 0))))
    (is (= :had-it (had-it directory key)))))

(deftest ^{:stratum 1} test-a-refused-turn-opens-no-second-lock
  (let [directory (new-directory)
        key       (random-uuid)
        opened    (atom 0)
        lock!     fx/with-record-lock]
    (with-redefs [fx/with-record-lock (fn [& args] (swap! opened inc) (apply lock! args))]
      (is (= :conflict (:anomaly/type (turn/with-turn directory key #(had-it directory key))))))
    (is (= 1 @opened) "closing a second lock file in this process would drop the first lock")))

(deftest ^{:stratum 1} test-no-turn-without-a-lock
  (is (= :fault (:anomaly/type (had-it (io/file "/dev/null/effects") (random-uuid)))))
  (testing "a directory whose path cannot be resolved"
    (let [key     (random-uuid)
          refused (had-it (io/file "effects\u0000here") key)]
      (is (= :fault (:anomaly/type refused)))
      (is (= key (get-in refused [:anomaly/data :operation/key]))))))

(comment
  (had-it "/tmp/effects" (random-uuid)))
