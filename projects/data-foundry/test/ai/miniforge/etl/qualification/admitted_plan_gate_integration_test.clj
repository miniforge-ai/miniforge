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
(ns ai.miniforge.etl.qualification.admitted-plan-gate-integration-test
  "The admitted-plan gate passes every criterion through the qualification
   harness, fresh JVM included, and each criterion fails when the evidence
   it judges is wrong."
  (:require
   [ai.miniforge.etl.qualification.admitted-plan :as gate]
   [ai.miniforge.etl.qualification.admitted-plan-criteria :as criteria]
   [ai.miniforge.etl.qualification.admitted-plan-fixtures :as fx]
   [ai.miniforge.etl.qualification.admitted-plan-runs :as runs]
   [ai.miniforge.etl.qualification.files :as files]
   [ai.miniforge.qualification.interface :as qualification]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private pinned-build
  "A clean build at a fixed commit, so the harness can give a pass verdict
   on a dirty working tree."
  {:build/git-sha   (apply str (repeat 40 "0"))
   :build/clean?    true
   :build/deps-hash (apply str (repeat 64 "0"))})

(defn- ^{:stratum 0} drop-last-child [children] (vec (butlast children)))

(defn- ^{:stratum 0} twice [records] (into records records))

(defn- ^{:stratum 0} without-artifact [run] (dissoc run :artifact))

(defn- ^{:stratum 0} with-credential [json] (str json fx/credential-value))

(def ^{:stratum 0} ^:private observed
  (delay (gate/observe (files/workspace-root) runs/run-in-fresh-jvm)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} stage-id [stage-name]
  (some (fn [[id stage]] (when (= stage-name (:name stage)) id)) (get-in @observed [:local :stages])))

(deftest ^{:stratum 1} test-gate-passes-through-the-harness
  (testing "given this workspace and a clean build → the harness accepts the output and every criterion passes, in gate order"
    (files/with-temp-dir
      (fn [dir]
        (let [opts   {:out-dir  (str dir)
                      :build-fn (constantly pinned-build)
                      :command  ["bb" "qualify" "pipeline/admitted-plan"]}
              result (qualification/run-gate! gate/gate #(gate/scenario @observed) opts)
              rows   (get-in result [:report :report/criteria])]
          (is (some? (:paths result)) (pr-str (dissoc result :report)))
          (is (= :verdict/pass (get-in result [:report :report/verdict])))
          (is (= (mapv :criterion/id (:gate/criteria gate/gate)) (mapv :criterion/id rows)))
          (doseq [row rows]
            (is (= :status/pass (:criterion/status row)) (pr-str (dissoc row :criterion/faults)))))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-criteria-fail-on-wrong-evidence
  (testing "given evidence that something went wrong → that criterion fails with a reason"
    (doseq [[criterion path tamper label]
            [[criteria/stable-admission [:admission] (constantly nil) "admission missing"]
             [criteria/stable-admission [:admission :valid?] (constantly false) "plan not valid"]
             [criteria/stable-admission [:admission :again :plan/run-id] (constantly (random-uuid)) "another run id"]
             [criteria/stable-admission [:admission :conflict] (constantly nil) "conflict accepted"]
             [criteria/stable-admission [:admission :altered :renamed-stage] (constantly nil) "altered JSON decoded"]
             [criteria/stable-admission [:admission :altered] #(dissoc % :newer-version) "an altered JSON not tried"]
             [criteria/stable-admission [:admission :evaluated?] (constantly true) "code in the JSON ran"]
             [criteria/fresh-jvm [:fresh] (constantly {:failed {:outcome :timed-out}}) "the JVM failed"]
             [criteria/fresh-jvm [:fresh :pid] (constantly (:pid @observed)) "the same process"]
             [criteria/fresh-jvm [:fresh :decoded :plan/request-key] (constantly "other") "another plan decoded"]
             [criteria/fresh-jvm [:fresh :readmitted :plan/run-id] (constantly (random-uuid)) "another identity on admission"]
             [criteria/fresh-jvm [:fresh :backend :run :published] rest "a record missing there"]
             [criteria/fresh-jvm [:fresh :backend :run :credentials "issues"] (constantly :unresolved) "credential not resolved there"]
             [criteria/fresh-jvm [:local :credentials "issues"] (constantly :resolved) "credential resolved here"]
             [criteria/fresh-jvm [:backend :json] with-credential "credential in the JSON"]
             [criteria/fresh-jvm [:backend :json] (constantly nil) "no JSON recorded"]
             [criteria/stage-outcomes [:stages :source-unavailable :outcome] (constantly :permanent-failure) "transient reported as permanent"]
             [criteria/stage-outcomes [:stages :rejects-a-record :rejected] (constantly 0) "rejection not counted"]
             [criteria/stage-outcomes [:stages :succeeds :artifacts 0 :artifact/stage] (constantly nil) "an artifact of no stage"]
             [criteria/stage-outcomes [:stages :succeeds :artifacts 0 :artifact/kind] (constantly :rows) "another kind of artifact"]
             [criteria/stage-outcomes [:stages :cancelled :calls] (constantly [:connect]) "cancelled stage connected"]
             [criteria/stage-outcomes [:stages] #(dissoc % :succeeds) "a case missing"]
             [criteria/stable-children [:spawned :attempts 1 0] (constantly (random-uuid)) "another child on replay"]
             [criteria/stable-children [:spawned] (constantly {:attempts [[] []] :derived []}) "no children"]
             [criteria/stable-children [:fresh :backend :run :stages (stage-id "Issues") :children] drop-last-child "a child missing there"]
             [criteria/stable-children [:backend :run :graph] (constantly {}) "children not in the graph"]
             [criteria/parity [:backend :run :artifact :sha256] (constantly "0") "another file"]
             [criteria/parity [:backend :run :graph] empty "another graph"]
             [criteria/parity [:backend :submitted 1] (constantly {:execution/id (random-uuid)}) "a second execution"]
             [criteria/parity [:backend :operations] pop "an operation not recorded"]
             [criteria/parity [:backend :run] (constantly nil) "backend run missing"]
             [criteria/refused-before-effect [:refusals :unknown-spawn-fn :calls] (constantly [:connect]) "connector opened"]
             [criteria/refused-before-effect [:refusals :unknown-rule :published?] (constantly true) "published"]
             [criteria/refused-before-effect [:refusals :unknown-rule :admitted?] (constantly false) "never admitted"]
             [criteria/refused-before-effect [:refusals] #(dissoc % :unknown-rule) "a refusal missing"]
             [criteria/refused-before-effect [:packs :remote] (constantly {:success? true}) "fell back to local"]
             [criteria/refused-before-effect [:packs :local :published?] (constantly false) "control did not publish"]
             [criteria/temporal-free [:temporal "bases/etl/src" :naming-temporal] (constantly ["runner.clj"]) "SDK named"]
             [criteria/temporal-free [:temporal "bb.edn" :files] (constantly 0) "a path not read"]
             [criteria/temporal-free [:temporal] #(dissoc % "tasks") "a path left out"]]]
      (let [r (criterion (update-in @observed path tamper))]
        (is (= :status/fail (:criterion/status r)) label)
        (is (string? (:criterion/reason r)) label))))
  (testing "given both runs wrong in the same way → parity still fails"
    (doseq [[tamper label] [[#(update % :published twice) "published twice"]
                            [without-artifact "no file"]
                            [#(assoc % :status :failed) "the run failed"]
                            [#(assoc-in % [:stages (stage-id "Publish") :status] :failed) "a stage failed"]
                            [#(assoc-in % [:stages (stage-id "Publish") :outcome] :permanent-failure)
                             "a stage's outcome is a failure"]]]
      (let [r (criteria/parity (-> @observed (update :local tamper) (update-in [:backend :run] tamper)))]
        (is (= :status/fail (:criterion/status r)) label)))))
