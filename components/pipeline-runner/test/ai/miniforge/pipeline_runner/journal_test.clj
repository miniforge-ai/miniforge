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
(ns ai.miniforge.pipeline-runner.journal-test
  "Which stages may run again after an attempt whose end nobody knows."
  (:require [ai.miniforge.connector.interface :as conn]
            [ai.miniforge.pipeline-runner.journal :as journal]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defrecord ^{:stratum 0} OwnOutput []
  conn/WholeOutputSink
  (whole-output? [_] true))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} repeatable?
  "Whether a stage of `family` with `config` may repeat. Its connector is
   the one named `connector-ref`: :file, a sink that writes where its config
   says, or :output, one whose every publish writes an output of its own."
  [family connector-ref config]
  (let [connectors {:file   (reify conn/SinkConnector)
                    :output (->OwnOutput)}
        stage      {:stage/family        family
                    :stage/connector-ref connector-ref
                    :stage/config        config}]
    (#'journal/repeatable? connectors stage)))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-publish-repeats-only-when-that-replaces-what-it-wrote
  (testing "given a stage that publishes nothing → it may repeat"
    (is (true? (repeatable? :ingest :file {}))))
  (testing "given a publish stage that adds to its target → it may not"
    (is (= [false false] (map #(repeatable? :publish :file %) [{} {:publish-mode :append}]))))
  (testing "given one that hands its sink another mode, a nil too → it may: the sink writes its whole target"
    (is (= [true true] (map #(repeatable? :publish :file {:publish-mode %}) [:overwrite nil]))))
  (testing "given a sink whose every publish writes an output of its own → it may not, whatever the mode"
    (is (= [false false] (map #(repeatable? :publish :output {:publish-mode %}) [:append :overwrite]))))
  (testing "given a config that says a repeat does no harm → it may, with either sink"
    (is (= [true true] (map #(repeatable? :publish % {:publish/repeatable? true}) [:file :output])))))
