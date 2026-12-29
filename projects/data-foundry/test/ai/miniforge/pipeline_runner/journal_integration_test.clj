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
(ns ai.miniforge.pipeline-runner.journal-integration-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.etl.qualification.jvm :as jvm]
            [ai.miniforge.pipeline-run-store.interface :as run-store]
            [ai.miniforge.pipeline-runner.journal-fixtures :refer [*dir* admitted in-own-directory run-on store wanted]]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing use-fixtures]]))

(use-fixtures :each in-own-directory)

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private completed-stages
  "The status that each stage has in the store once the run completed."
  {"Ingest"  :completed
   "Split"   :completed
   "Part a"  :completed
   "Part b"  :completed
   "Publish" :completed})

(def ^{:stratum 0} ^:private worker
  "The namespace whose -main is the process that is killed."
  'ai.miniforge.pipeline-runner.journal-worker)

(def ^{:stratum 0} ^:private unstorable-record
  "A record that does not read back from EDN as it was."
  {:id    "a"
   :value (Object.)})

(def ^{:stratum 0} ^:private unreadable
  "What the store gives for the results of a run when it cannot read one."
  (anomaly/anomaly :unavailable "a stored result is gone" {}))

(defn- ^{:stratum 0} stage-facts
  "{stage-name (f stage)} for the stages of the stored run."
  [f]
  (let [state (run-store/run-state (store) (:plan/run-id admitted))]
    (into {} (map (juxt :stage/name f)) (vals (:run/stages state)))))

(defn- ^{:stratum 0} first-attempt-repeatable? [stage]
  (:attempt/repeatable? (first (:stage/attempts stage))))

(defn- ^{:stratum 0} run-status [result]
  (get-in result [:pipeline-run :pipeline-run/status]))

(defn- ^{:stratum 0} comparable
  "`result`'s run without what differs from one run to the next."
  [result]
  (let [unclocked #(dissoc % :started-at :completed-at)
        kept      [:pipeline-run/status :pipeline-run/record-outcomes :pipeline-run/stage-runs]]
    (-> (select-keys (:pipeline-run result) kept)
        (update :pipeline-run/stage-runs (partial mapv unclocked)))))

(defn- ^{:stratum 0} deliveries
  "How many of the run's records the publish stage left in each state."
  [result]
  (let [outcomes (get-in result [:pipeline-run :pipeline-run/record-outcomes])]
    (frequencies (map #(get-in % [:record/deliveries "Publish"]) outcomes))))

(defn- ^{:stratum 0} lose!
  "Have another process replace the run that `owned` holds. Returns nil."
  [owned]
  (run-store/release-run! owned)
  (run-store/release-run! (run-store/start-run! (store) (assoc wanted :replace? true)))
  nil)

(defn- ^{:stratum 0} die-during
  "Run the pipeline in a process that dies during `call`, and return the
   calls it made."
  [call configs]
  (let [owned (run-store/start-run! (store) wanted)
        calls (atom [])
        die   #(throw (Error. "the process died"))]
    (is (thrown? Error (run-on owned calls {call die} configs {})))
    @calls))

(defn- ^{:stratum 0} resume
  "Go on with the stored run in another process. Returns its :result and
   the :calls it made."
  [configs]
  (let [owned  (run-store/resume-run! (store) wanted)
        calls  (atom [])
        result (run-on owned calls {} configs {})]
    {:result result
     :calls  @calls}))

(deftest ^{:stratum 0} test-a-journalled-run-is-its-execution
  (testing "given a run with a journal → it has the id and creation time of its execution in the store"
    (let [owned  (run-store/start-run! (store) wanted)
          run    (:pipeline-run (run-on owned (atom []) {}))
          stored (run-store/current-state owned)]
      (is (= (:run/execution-id stored) (:pipeline-run/id run)))
      (is (= (:run/created-at stored) (:pipeline-run/created-at run) (:pipeline-run/started-at run))))))

(deftest ^{:stratum 0} test-a-run-is-released-when-its-pipeline-is-over
  (testing "given a run whose pipeline is over → the fixtures have released it, and its owner can write to it no more"
    (let [owned (run-store/start-run! (store) wanted)]
      (run-on owned (atom []) {})
      (is (= :conflict (:anomaly/type (run-store/update-run! owned identity)))))))

(defn- ^{:stratum 0} processing-after
  "{record-id its processing} after a run whose calls answer as `during`
   has it."
  [during]
  (let [owned    (run-store/start-run! (store) wanted)
        result   (run-on owned (atom []) during)
        outcomes (get-in result [:pipeline-run :pipeline-run/record-outcomes])]
    (into {} (map (juxt :record/id :record/processing)) outcomes)))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private unstorable-extract
  "What a source gives when the one record it reads is `unstorable-record`."
  {:records        [unstorable-record]
   :extract/cursor {:cursor/type :offset :cursor/value 1}})

(def ^{:stratum 1} ^:private unstorable-made
  "A record like `unstorable-record` that a transform made: no stage before
   it had a record with its id."
  (assoc unstorable-record :id "made"))

(defn- ^{:stratum 1} repeatable-after
  "{stage-name whether its attempt may repeat} after a run whose publish
   stage has `config`."
  [config]
  (let [owned (run-store/start-run! (store) wanted)]
    (run-on owned (atom []) {} {"Publish" config} {})
    (stage-facts first-attempt-repeatable?)))

(defn- ^{:stratum 1} run-losing
  "Run the pipeline in a process that loses its run during call
   `lost-during`, or before its first stage for nil. Returns the :result,
   the :calls it made and the :statuses that the stored stages are left in."
  [lost-during]
  (let [owned    (run-store/start-run! (store) wanted)
        lose     (partial lose! owned)
        _        (when-not lost-during (lose))
        calls    (atom [])
        result   (run-on owned calls {lost-during lose})
        statuses (set (vals (stage-facts :stage/status)))]
    {:result   result
     :calls    @calls
     :statuses statuses}))

(defn- ^{:stratum 1} resumed-after
  "Have a process die during `call`, and another go on with its run.
   Returns the calls of the first under :died, the :result and :calls of the
   second, and the :statuses that the stored stages are left in."
  [call configs]
  (let [died    (die-during call configs)
        resumed (resume configs)]
    (assoc resumed :died died :statuses (stage-facts :stage/status))))

(defn- ^{:stratum 1} resumed-after-kill
  "Have a JVM of its own be killed during `call`, so that nothing of it
   unwinds, and this process go on with its run. Returns the code the first
   exited with under :exit, the :result and :calls of the second, and the
   :statuses that the stored stages are left in."
  [call]
  (let [ended   (jvm/run-main! worker [(str *dir*) (name call)])
        resumed (resume {})]
    (assoc resumed :exit (:exit ended) :statuses (stage-facts :stage/status))))

(defn- ^{:stratum 1} ended-then-resumed
  "Run the pipeline to its end with `during`, then go on with it in another
   process. Returns the :first result and what `resume` does."
  [during]
  (let [ended (run-on (run-store/start-run! (store) wanted) (atom []) during)]
    (assoc (resume {}) :first ended)))

(deftest ^{:stratum 1} test-a-journal-does-not-change-a-run
  (testing "given a run with a journal and one without → the same outcomes, and the store has every stage completed"
    (let [owned  (run-store/start-run! (store) wanted)
          result (run-on owned (atom []) {})
          plain  (run-on nil (atom []) {})]
      (is (= :completed (run-status result)))
      (is (= (comparable plain) (comparable result)))
      (is (= completed-stages (stage-facts :stage/status))))))

(deftest ^{:stratum 1} test-a-cancelled-stage-whose-end-is-not-on-disk-fails-the-run
  (testing "given a run that is cancelled, and lost before its journal says so → it fails, with the journal's anomaly"
    (let [owned  (run-store/start-run! (store) wanted)
          cancel #(nil? (lose! owned))
          result (run-on owned (atom []) {} {} {:cancelled? cancel})]
      (is (= :failed (run-status result)))
      (is (= :conflict (get-in result [:journal/anomaly :anomaly/type]))))))

(deftest ^{:stratum 1} test-a-result-that-cannot-be-stored-fails-its-stage
  (testing "given a stage whose record holds an object → it fails, the next stage is skipped, and the journal holds"
    (let [owned  (run-store/start-run! (store) wanted)
          result (run-on owned (atom []) {:split (constantly [unstorable-record])})
          split  (last (get-in result [:pipeline-run :pipeline-run/stage-runs]))
          kind   (get-in split [:stage/outcome :stage.outcome/kind])]
      (is (= :failed (run-status result)))
      (is (nil? (:journal/anomaly result)))
      (is (= [:failed :not-storable :permanent-failure] [(:status split) (:error-kind split) kind]))
      (is (not (contains? split :records)))
      (is (= ["a"] (:stage/read-ids split)))
      (is (= {"Ingest" :completed "Split" :failed "Publish" :skipped} (stage-facts :stage/status))))))

(deftest ^{:stratum 1} test-a-result-that-cannot-be-read-stops-the-run-before-it-starts
  (testing "given a run whose stored results cannot be read → no stage runs, and it fails with the store's anomaly"
    (die-during :split {})
    (let [{:keys [calls result]} (with-redefs [run-store/ended-results (constantly unreadable)] (resume {}))]
      (is (= [] calls))
      (is (= :failed (run-status result)))
      (is (= unreadable (:journal/anomaly result))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-an-attempt-says-whether-it-may-repeat
  (doseq [[label config expected] [["adds to its target" {} false]
                                   ["says a repeat does no harm" {:publish/repeatable? true} true]
                                   ["writes its whole target" {:publish-mode :overwrite} true]]]
    (testing (str "given a publish stage that " label " → its attempt may repeat: " expected ", and the others' may")
      (let [others (zipmap (keys completed-stages) (repeat true))]
        (is (= (assoc others "Publish" expected) (in-own-directory #(repeatable-after config))))))))

(deftest ^{:stratum 2} test-a-result-that-cannot-be-stored-still-names-its-records
  (doseq [[label during ids] [["an ingest reads" {:extract (constantly unstorable-extract)} ["a"]]
                              ["a transform makes" {:split (constantly [unstorable-made])} ["a" "b" "made"]]]]
    (testing (str "given a record that " label " holds an object → the run says that each record so far failed")
      (is (= (zipmap ids (repeat :failed)) (in-own-directory #(processing-after during)))))))

(deftest ^{:stratum 2} test-nothing-goes-on-from-what-is-not-on-disk
  (doseq [[lost-during expected-calls expected-deliveries] [[nil [] {}]
                                                            [:split [:extract :split] {:not-attempted 2}]
                                                            [:publish [:extract :split :publish] {:delivered 4}]]]
    (testing (str "given another process took the run during " (or lost-during "nothing") " → no stage starts after")
      (let [{:keys [result calls statuses]} (in-own-directory #(run-losing lost-during))
            reason (name (get-in result [:journal/anomaly :anomaly/type]))]
        (is (= expected-calls calls))
        (is (= :failed (run-status result)))
        (is (= expected-deliveries (deliveries result)))
        (is (= :conflict (get-in result [:journal/anomaly :anomaly/type])))
        (is (str/includes? (:error result) reason))
        (is (= #{:pending} statuses))))))

(deftest ^{:stratum 2} test-a-run-goes-on-after-its-process-died
  (doseq [[call first-calls later-calls] [[:extract [:extract] [:extract :split :publish]]
                                          [:split [:extract :split] [:split :publish]]]]
    (testing (str "given a process that died during " call " → the next runs that stage again, and none before it")
      (let [{:keys [died calls result statuses]} (in-own-directory #(resumed-after call {}))]
        (is (= first-calls died))
        (is (= later-calls calls))
        (is (= completed-stages statuses))
        (is (= (comparable (in-own-directory #(run-on nil (atom []) {}))) (comparable result)))))))

(deftest ^{:stratum 2} test-an-interrupted-publish-is-not-repeated
  (testing "given a process that died while publishing → the stage fails, each delivery unknown, and no sink is called"
    (let [{:keys [calls result statuses]} (resumed-after :publish {})
          publish (last (get-in result [:pipeline-run :pipeline-run/stage-runs]))
          kind    (get-in publish [:stage/outcome :stage.outcome/kind])]
      (is (= [] calls))
      (is (= :failed (run-status result)))
      (is (= [:failed :interrupted :permanent-failure] [(:status publish) (:error-kind publish) kind]))
      (is (= {:unknown 4} (deliveries result)))
      (is (= :unknown (get statuses "Publish"))))))

(deftest ^{:stratum 2} test-a-killed-process-leaves-a-run-that-another-goes-on-with
  (testing "given a JVM that was killed while publishing → this process runs no stage again and calls no sink; each delivery is unknown"
    (let [{:keys [exit calls result statuses]} (resumed-after-kill :publish)]
      (is (= jvm/died-exit-code exit))
      (is (= [] calls))
      (is (= :failed (run-status result)))
      (is (= {:unknown 4} (deliveries result)))
      (is (= (assoc completed-stages "Publish" :unknown) statuses)))))

(deftest ^{:stratum 2} test-an-interrupted-publish-that-may-repeat-runs-again
  (doseq [[label config] [["says a repeat does no harm" {:publish/repeatable? true}]
                          ["writes its whole target" {:publish-mode :overwrite}]]]
    (testing (str "given a process that died while publishing at a stage that " label " → the next publishes again")
      (let [{:keys [calls result]} (in-own-directory #(resumed-after :publish {"Publish" config}))]
        (is (= [:publish] calls))
        (is (= :completed (run-status result)))
        (is (= {:delivered 4} (deliveries result)))))))

(deftest ^{:stratum 2} test-a-run-whose-stages-all-ended-only-says-so-again
  (doseq [[label during status] [["completed" {} :completed]
                                 ["failed to spawn" {:split (constantly [{:id "a"} {:id "a"}])} :failed]]]
    (testing (str "given a run that " label ", resumed → the same outcomes and id, and no stage runs")
      (let [{:keys [calls result] ended :first} (in-own-directory #(ended-then-resumed during))]
        (is (= status (run-status ended)))
        (is (= [] calls))
        (is (= (comparable ended) (comparable result)))
        (is (= (get-in ended [:pipeline-run :pipeline-run/id]) (get-in result [:pipeline-run :pipeline-run/id])))))))
