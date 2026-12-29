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
(ns ai.miniforge.etl.qualification.preflight-runs-integration-test
  "The preflight gate's runs record what each path did: refusals before any
   I/O, connector calls, stage receipts and rule errors, shipped-pack
   validation, and the files the config hash pins."
  (:require
   [ai.miniforge.etl.qualification.files :as files]
   [ai.miniforge.etl.qualification.preflight-fixtures :as fx]
   [ai.miniforge.etl.qualification.preflight-observe :as observe]
   [ai.miniforge.etl.qualification.preflight-runs :as runs]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private observed (delay (observe/observe (files/workspace-root))))

(defn- ^{:stratum 0} stage-named [run stage-name]
  (some #(when (= stage-name (:stage/name %)) %) (:stage-runs run)))

(defn- ^{:stratum 0} write-a-file [dir]
  (spit (io/file dir "f.edn") "{}")
  dir)

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-temp-dir-is-removed
  (testing "with-temp-dir → the directory and its files are gone afterwards"
    (is (not (.exists (files/with-temp-dir write-a-file))))))

(deftest ^{:stratum 1} test-refusal-is-recorded-before-io
  (testing "an unresolved transform through the runner → refused with its problem by stage id, nothing scheduled, no connector call"
    (is (= {:success?     false
            :scheduled?   false
            :problems     [{:stage/id          (:middle fx/ids)
                            :stage/name        (:middle fx/stage-names)
                            :preflight/problem :transform/unresolved
                            :preflight/ref     :no-such-transform}]
            :stage-runs   []
            :source-calls []
            :sink-calls   []}
           (get-in @observed [:runner :unresolved-transform])))))

(deftest ^{:stratum 1} test-completed-run-is-recorded
  (testing "the resolved control → each connector opens, works once and closes, and every stage completes"
    (let [run (get-in @observed [:runner :resolved-transform])]
      (is (true? (:success? run)))
      (is (= [:connect :extract :close] (:source-calls run)))
      (is (= [:connect :publish :close] (:sink-calls run)))
      (is (every? #(= :completed (:status %)) (:stage-runs run))))))

(deftest ^{:stratum 1} test-workspace-files-are-read
  (testing "this workspace → every shipped pack validates, none is unlisted, and the config pins each pack's and the guide's text"
    (let [{:keys [packs unlisted-packs]} @observed
          config                         (runs/config (files/workspace-root))]
      (is (= (count fx/shipped-packs) (count packs)))
      (is (every? :valid? packs))
      (is (= [] unlisted-packs))
      (is (= (set (flatten fx/shipped-packs)) (set (keys (:shipped-packs config)))))
      (is (string? (get-in config [:docs fx/docs-path]))))))

(deftest ^{:stratum 1} test-stage-outcomes-are-recorded
  (testing "receipts, rule errors and publishes reach the summary, on both paths"
    (let [{:keys [runner etl]} @observed
          middle               (:middle fx/stage-names)
          child                (get-in (fx/by-id :spawned-pass-through-child) [:fixture/spawn :spawn/name])
          throws               (stage-named (:rule-throws runner) middle)]
      (is (true? (:pass-through? (stage-named (:spawned-pass-through-child runner) child))))
      (is (true? (:pass-through? (stage-named (:pass-through-validate etl) middle))))
      (is (true? (:published? (:pass-through-validate etl))))
      (is (false? (:published? (:unresolved-transform etl))))
      (is (= :execution (:error-kind throws)))
      (is (= #{:rule/threw} (set (:rule-errors throws)))))))

(deftest ^{:stratum 1} test-quality-results-are-recorded
  (testing "given a rule that accepts every record and one that rejects the first → their quality reports differ by that record"
    (doseq [fixture fx/rule-controls]
      (let [quality  (:quality (stage-named (get-in @observed [:runner (:fixture/id fixture)]) (:middle fx/stage-names)))
            rejected (:fixture/rejected fixture)
            total    (count fx/input-records)]
        (is (= [total (- total (count rejected)) (count rejected)]
               ((juxt :total :passed :failed) quality))
            (pr-str (:fixture/id fixture)))
        (is (= rejected (mapv :record-index (:violations quality))) (pr-str (:fixture/id fixture)))))))
