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
(ns ai.miniforge.pipeline-runner.recovery-rules-test
  "What a run that goes on from an earlier one owes, as functions of the
   earlier run's record outcomes."
  (:require
   [ai.miniforge.connector.interface :as conn]
   [ai.miniforge.pipeline-runner.messages :as msg]
   [ai.miniforge.pipeline-runner.publication :as publication]
   [ai.miniforge.pipeline-runner.recovery :as recovery]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} outcome
  "The outcome of the accepted record `id` with `deliveries`, {stage delivery}."
  [id deliveries]
  {:record/id id :record/processing :processed :record/verdict :accepted :record/deliveries deliveries})

(defrecord ^{:stratum 0} WholeOutput []
  conn/WholeOutputSink
  (whole-output? [_] true))

(def ^{:stratum 0} ^:private publish
  {:stage/id :publish :stage/name "Publish" :stage/family :publish :stage/connector-ref :sink
   :stage/dependencies [:check]})

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private whole-output-sink
  "A sink whose every publish writes its whole output."
  (->WholeOutput))

(defn- ^{:stratum 1} rejected
  "The outcome of record `id`, which each of the stages `stage-names`
   rejected by a rule named as the stage."
  [id & stage-names]
  (assoc (outcome id {})
         :record/verdict :rejected
         :rule/ids       (mapv keyword stage-names)
         :rule/stages    (into {} (map (juxt identity (comp vector keyword))) stage-names)))

(def ^{:stratum 1} ^:private earlier
  "A run that delivered a, failed b, and does not know what became of c."
  [(outcome "a" {"Publish" :delivered})
   (outcome "b" {"Publish" :failed})
   (assoc (outcome "c" {"Publish" :unknown}) :delivery/errors {"Publish" "timeout"})])

(deftest ^{:stratum 1} test-a-run-answers-for-what-it-kept
  (let [open   (assoc (outcome "p" {}) :record/processing :pending)
        mixed  [(outcome "a" {"Publish" :delivered "Mirror" :failed})]
        mirror [(outcome "a" {"Mirror" :delivered}) (outcome "b" {"Mirror" :failed})]]
    (testing "a stage failed a delivery → it is left open when every record is asked for, not when some will do"
      (is (= #{"Mirror"} (publication/left-open :require-complete mixed)))
      (is (empty? (publication/left-open :allow-partial mirror))))
    (testing "no stage finished with a record → counted when every record is asked for, else the run is partial"
      (is (= 1 (publication/unprocessed :require-complete [open (outcome "a" {})])))
      (is (nil? (publication/unprocessed :allow-partial [open])))
      (is (= :partial (publication/run-status :allow-partial [open]))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-sink-that-writes-everything-is-given-everything
  (testing "the stage's mode is :overwrite, or its sink always writes its whole output → it rewrites"
    (is (true? (recovery/rewrites? nil {:stage/config {:publish-mode :overwrite}})))
    (is (true? (recovery/rewrites? whole-output-sink publish))))
  (testing "its mode is written as nil, or is one of the sink's own → it rewrites: only :append is known to add"
    (is (= [true true] (map #(recovery/rewrites? nil {:stage/config {:publish-mode %}}) [nil :upsert]))))
  (testing "another sink, and no mode or :append → it does not"
    (is (false? (recovery/rewrites? (reify conn/SinkConnector) publish)))
    (is (false? (recovery/rewrites? nil {:stage/config {:publish-mode :append}})))))

(deftest ^{:stratum 2} test-only-open-deliveries-are-due
  (let [kept-a     {:record/id "a" :record/delivery :delivered}
        kept-c     {:record/id "c" :record/delivery :unknown :delivery/error "timeout"}
        repeatable (assoc publish :stage/config {:publish/repeatable? true})]
    (testing "a delivered, a failed, an unknown and a new record → the failed and the new one are due"
      (is (= {:publish/due #{"b" "d"} :publish/kept [kept-a kept-c]}
             (recovery/due earlier publish ["a" "b" "c" "d"]))))
    (testing "a repeat does no harm → the unknown one is due too, and a record not read now keeps its delivery"
      (is (= {:publish/due #{"b" "c"} :publish/kept [kept-a]} (recovery/due earlier repeatable ["b" "c"]))))
    (testing "no earlier run → every record is due"
      (is (= {:publish/due #{"a"} :publish/kept []} (recovery/due nil publish ["a"]))))
    (testing "the ids that are due → their records, in the order read"
      (is (= [{:id "b"}] (recovery/due-records :id #{"b"} [{:id "a"} {:id "b"}]))))))

(deftest ^{:stratum 2} test-a-run-that-cannot-be-recovered-says-why
  (let [pipeline {:pipeline/id :handbook :pipeline/version "1" :pipeline/record-id :id}
        run      {:pipeline-run/id (random-uuid) :pipeline-run/pipeline-id :handbook :pipeline-run/version "1"
                  :pipeline-run/record-outcomes earlier}
        no-id    (dissoc pipeline :pipeline/record-id)
        newer    (assoc pipeline :pipeline/version "2")
        none     (assoc run :pipeline-run/record-outcomes [])
        twice    (update run :pipeline-run/record-outcomes conj (first earlier))]
    (testing "the same pipeline and version, and outcomes that read → nothing stands in the way"
      (is (nil? (recovery/problem pipeline run))))
    (doseq [[given reason pipeline run]
            [["a pipeline without a record id" :run/recovery-needs-record-id no-id run]
             ["another version of the pipeline" :run/recovery-of-another-pipeline newer run]
             ["a run without record outcomes" :run/recovery-without-outcomes pipeline none]
             ["an outcome listed twice" :run/recovery-outcomes-malformed pipeline twice]]]
      (testing (str given " → " reason)
        (is (= (msg/t reason {:run (:pipeline-run/id run)}) (recovery/problem pipeline run)))))))

(deftest ^{:stratum 2} test-a-rejection-holds-until-its-stage-judges-the-record-again
  (let [stage-map {:ingest  {:stage/id :ingest :stage/name "Ingest" :stage/family :ingest :stage/dependencies []}
                   :trim    {:stage/id :trim :stage/name "Side" :stage/family :transform :stage/dependencies [:ingest]}
                   :check   {:stage/id :check :stage/name "Check" :stage/family :validate :stage/dependencies [:trim]}
                   :side    {:stage/id :side :stage/name "Side" :stage/family :validate :stage/dependencies [:ingest]}
                   :publish publish}
        context   {:pipeline/record-id   :id
                   :pipeline-run/recovers {:pipeline-run/record-outcomes
                                           [(outcome "a" {"Publish" :delivered}) (rejected "b" "Check")
                                            (rejected "s" "Side") (rejected "z" "Spawned")
                                            (rejected "m" "Side" "Spawned")]}}
        both      [{:id "a"} {:id "b"}]
        held      (fn [stage-def trimmed runs]
                    (recovery/rejections-not-lifted context stage-map stage-def {:ingest both :trim trimmed} runs))
        judged    [{:stage/id :check :quality-report {}}]
        rejection (fn [id rule] {:record/id id :rule/ids [rule]})
        unknown   [(rejection "z" :Spawned) (rejection "m" :Spawned)]]
    (testing "b is read again, but a stage before Check uses it up → Check's rejection holds, as do a missing stage's"
      (is (= (into [(rejection "b" :Check)] unknown) (held publish [{:id "a"}] judged))))
    (testing "Check is given b and does not get to judge it → its rejection holds"
      (is (= (into [(rejection "b" :Check)] unknown) (held publish both [{:stage/id :check}]))))
    (testing "Check judges b again → lifted; Side is not before Publish, though a transform of that name is"
      (is (= unknown (held publish both judged))))
    (testing "a stage that does not publish, or a run that recovers none → nothing is held"
      (is (nil? (held (:check stage-map) both judged)))
      (is (nil? (recovery/rejections-not-lifted (dissoc context :pipeline-run/recovers) stage-map publish {} []))))))

(deftest ^{:stratum 2} test-a-stage-that-is-gone-is-left-open-beside-a-rejection
  (let [check   {:stage/id :check :stage/name "Check" :stage/family :validate :stage/dependencies [:ingest]}
        spawner (assoc check :stage/config {:stage/spawn-fn :archive})
        side    {:stage/id :side :stage/name "Side" :stage/family :validate :stage/dependencies [:ingest]}
        ingest  {:stage/id :ingest :stage/name "Archive" :stage/family :ingest :stage/dependencies []}
        child   {:stage/id :child :stage/name "Child" :stage/family :transform :stage/dependencies [:check]
                 :stage/config {:stage/spawn-fn :deeper}}
        static  [ingest spawner side publish]
        kept    (fn [policy stages & rejections]
                  (recovery/kept-from policy stages (cons (outcome "a" {"Archive" :delivered "Publish" :delivered})
                                                          rejections)))]
    (testing "Check rejected b and spawns; Archive, which it spawned before, is not in this run → Archive is left open"
      (is (= #{"Archive"} (kept :require-complete static (rejected "b" "Check")))))
    (testing "a stage that spawns depends on Check, or this run has no stage of the rejection's → the same"
      (is (= #{"Archive"} (kept :require-complete [ingest check child publish] (rejected "b" "Check"))))
      (is (= #{"Archive"} (kept :require-complete static (rejected "b" "Spawned")))))
    (testing "the rejection is of a branch that spawns nothing, there is none, or some records will do → nil"
      (is (nil? (kept :require-complete static (rejected "b" "Side"))))
      (is (nil? (kept :require-complete static)))
      (is (nil? (kept :allow-partial static (rejected "b" "Check")))))
    (testing "this run has the stage that published before → none is gone"
      (is (nil? (kept :require-complete (conj static (assoc publish :stage/id :archive :stage/name "Archive"))
                      (rejected "b" "Check")))))))

(deftest ^{:stratum 2} test-earlier-outcomes-stand-where-this-run-made-none
  (let [failed (assoc (outcome "lost" {"Publish" :delivered}) :record/processing :failed)
        before [(outcome "a" {"Publish" :delivered}) (outcome "b" {"Publish" :failed})
                (rejected "r" "Check") (rejected "q" "Check" "Side") (rejected "w" "Side")
                (outcome "gone" {"Publish" :delivered}) failed]
        now    [(outcome "a" {"Publish" :not-attempted}) (outcome "b" {"Publish" :delivered})
                (outcome "r" {}) (outcome "q" {}) (rejected "w" "Check")]
        stages [{:stage/id :check :stage/name "Check" :stage/dependencies [:ingest]}
                {:stage/id :side :stage/name "Side" :stage/dependencies [:ingest]}
                publish]
        wrote  {:stage/id :publish :status :completed :publish/accounted? true :publish/deliveries []}
        ran    {:stages stages :stage-runs [{:stage/id :check :quality-report {}} {:stage/id :side} wrote]}
        ids    {:ingest ["a" "b" "r" "q" "w"]}
        after  #(recovery/outcomes-after before {:sink %} ran ids now)
        judged [(outcome "r" {}) (rejected "q" "Side") (rejected "w" "Side" "Check")]]
    (testing "a sink that adds to its target → earlier deliveries and open rejections stand; unread records stay"
      (is (= (concat [(outcome "a" {"Publish" :delivered}) (outcome "b" {"Publish" :delivered})]
                     judged
                     [(outcome "gone" {"Publish" :delivered}) failed])
             (after (reify conn/SinkConnector)))))
    (testing "a stage writes its whole target again → its earlier deliveries go, but not what no stage finished"
      (is (= (concat [(outcome "a" {"Publish" :not-attempted}) (outcome "b" {"Publish" :delivered})]
                     judged
                     [(assoc failed :record/deliveries {})])
             (after whole-output-sink))))))

(deftest ^{:stratum 2} test-what-stands-when-a-stage-writes-its-whole-target-again
  (let [unsure (assoc (outcome "c" {"Publish" :unknown "Mirror" :delivered}) :delivery/errors {"Publish" "timeout"})
        side   (assoc (rejected "x" "Side") :record/deliveries {"Publish" :delivered})
        before [unsure side (outcome "idle" {}) (outcome "gone" {"Publish" :delivered})]
        ran    {:stage/id :publish :status :completed :publish/accounted? true :publish/deliveries []}
        idle   [(outcome "c" {"Publish" :not-attempted "Mirror" :not-attempted})]
        failed (assoc ran :status :failed)
        mute   (dissoc ran :publish/accounted?)
        broke  (dissoc failed :publish/accounted?)
        lost   {:record/id "new" :record/delivery :unknown}
        threw  (assoc broke :publish/deliveries [lost])
        partly (assoc failed :publish/deliveries [lost {:record/id "newer" :record/delivery :delivered}])
        none   (assoc failed :publish/deliveries [{:record/id "new" :record/delivery :failed}])
        doubt  #(assoc % :record/deliveries {"Publish" :unknown})
        doubts [unsure (doubt side) (outcome "idle" {}) (doubt (outcome "gone" {}))]
        gone   [(outcome "c" {"Mirror" :delivered}) (assoc side :record/deliveries {}) (outcome "idle" {})]
        after  (fn [sink run now]
                 (recovery/outcomes-after before {:sink sink} {:stages [publish] :stage-runs [run]} {} now))]
    (testing "the target is written again → the stage's deliveries and their errors go, and all else stays"
      (is (= gone (after whole-output-sink ran []))))
    (testing "its sink delivered one record of two → the target was written again"
      (is (= gone (after whole-output-sink partly []))))
    (testing "its sink wrote an empty target, and the stage's spawn then failed → the target was written again"
      (is (= gone (after whole-output-sink failed []))))
    (testing "the stage does not get to its sink → it replaces nothing"
      (is (= before (after whole-output-sink {:stage/id :publish} []))))
    (testing "its sink gives no account of what it wrote → what it delivered before is unknown, and nothing goes"
      (is (= doubts (after whole-output-sink threw []))))
    (testing "its sink says that it delivered none of its records → what it delivered before is unknown"
      (is (= doubts (after whole-output-sink none []))))
    (testing "it has no record to send and its sink fails → what it delivered before is unknown, and nothing goes"
      (is (= doubts (after whole-output-sink broke []))))
    (testing "it has no record to send and its sink answers without a list of receipts → unknown as well"
      (is (= doubts (after whole-output-sink mute []))))
    (testing "a sink that does not write its whole output → the earlier deliveries stay as they were"
      (is (= before (after (reify conn/SinkConnector) threw []))))
    (testing "a delivery this run does not attempt → it keeps what the earlier run said, with the sink's error"
      (is (= [unsure] (take 1 (after (reify conn/SinkConnector) ran idle)))))))
