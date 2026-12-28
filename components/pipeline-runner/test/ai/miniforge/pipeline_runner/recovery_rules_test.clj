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
   [ai.miniforge.pipeline-runner.publication :as publication]
   [ai.miniforge.pipeline-runner.recovery :as recovery]
   [clojure.string :as str]
   [clojure.test :refer [deftest is]]))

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
    (is (= #{"Mirror"} (publication/left-open :require-complete mixed)))
    (is (empty? (publication/left-open :allow-partial mirror)))
    (is (= 1 (publication/unprocessed :require-complete [open (outcome "a" {})])))
    (is (nil? (publication/unprocessed :allow-partial [open])))
    (is (= :partial (publication/run-status :allow-partial [open])))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-sink-that-writes-everything-is-given-everything
  (is (true? (recovery/rewrites? nil {:stage/config {:publish-mode :overwrite}})))
  (is (true? (recovery/rewrites? whole-output-sink publish)))
  (is (false? (recovery/rewrites? (reify conn/SinkConnector) publish))))

(deftest ^{:stratum 2} test-only-open-deliveries-are-due
  (let [kept-a {:record/id "a" :record/delivery :delivered}
        kept-c {:record/id "c" :record/delivery :unknown :delivery/error "timeout"}]
    (is (= {:publish/due #{"b" "d"} :publish/kept [kept-a kept-c]}
           (recovery/due earlier publish ["a" "b" "c" "d"]))
        "a failed delivery and a new record are due")
    (is (= {:publish/due #{"b" "c"} :publish/kept [kept-a]}
           (recovery/due earlier (assoc publish :stage/config {:publish/repeatable? true}) ["b" "c"]))
        "an unknown delivery is due when a repeat does no harm, and a record not read now keeps its delivery")
    (is (= {:publish/due #{"a"} :publish/kept []} (recovery/due nil publish ["a"])) "no earlier run")
    (is (= [{:id "b"}] (recovery/due-records :id #{"b"} [{:id "a"} {:id "b"}])))))

(deftest ^{:stratum 2} test-a-run-that-cannot-be-recovered-says-why
  (let [pipeline {:pipeline/id :handbook :pipeline/version "1" :pipeline/record-id :id}
        twice    #(update % :pipeline-run/record-outcomes conj (first earlier))
        run      {:pipeline-run/id (random-uuid) :pipeline-run/pipeline-id :handbook :pipeline-run/version "1"
                  :pipeline-run/record-outcomes earlier}]
    (is (nil? (recovery/problem pipeline run)))
    (doseq [[phrase pipeline run] [["declares no :pipeline/record-id" (dissoc pipeline :pipeline/record-id) run]
                                   ["another version" (assoc pipeline :pipeline/version "2") run]
                                   ["no record outcomes" pipeline (assoc run :pipeline-run/record-outcomes [])]
                                   ["are damaged" pipeline (twice run)]]]
      (is (str/includes? (recovery/problem pipeline run) phrase)))))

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
    (is (= (into [(rejection "b" :Check)] unknown) (held publish [{:id "a"}] judged))
        "b was read again, but a stage before Check used it up; and a stage that this run does not have")
    (is (= (into [(rejection "b" :Check)] unknown) (held publish both [{:stage/id :check}]))
        "Check was given b and did not get to judge it")
    (is (= unknown (held publish both judged))
        "Check judged b again; and the validate stage Side is not before Publish, though a transform of that name is")
    (is (nil? (held (:check stage-map) both judged)) "only a publish stage is held back")
    (is (nil? (recovery/rejections-not-lifted (dissoc context :pipeline-run/recovers) stage-map publish {} [])))))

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
        runs   [{:stage/id :check :quality-report {}} {:stage/id :side} {:stage/id :publish :publish/deliveries []}]
        after  #(recovery/outcomes-after before {:sink %} {:stages stages :stage-runs runs}
                                         {:ingest ["a" "b" "r" "q" "w"]} now)
        judged [(outcome "r" {}) (rejected "q" "Side") (rejected "w" "Side" "Check")]]
    (is (= (concat [(outcome "a" {"Publish" :delivered}) (outcome "b" {"Publish" :delivered})]
                   judged
                   [(outcome "gone" {"Publish" :delivered}) failed])
           (after (reify conn/SinkConnector)))
        "an earlier delivery; a rejection until its stage judges the record again; and a record that was not read")
    (is (= (concat [(outcome "a" {"Publish" :not-attempted}) (outcome "b" {"Publish" :delivered})]
                   judged
                   [(assoc failed :record/deliveries {})])
           (after whole-output-sink))
        "a stage that wrote its whole target again replaces its earlier deliveries, but not what no stage finished")))

(deftest ^{:stratum 2} test-what-stands-when-a-stage-writes-its-whole-target-again
  (let [unsure (assoc (outcome "c" {"Publish" :unknown "Mirror" :delivered}) :delivery/errors {"Publish" "timeout"})
        side   (assoc (rejected "x" "Side") :record/deliveries {"Publish" :delivered})
        before [unsure side (outcome "idle" {}) (outcome "gone" {"Publish" :delivered})]
        ran    {:stage/id :publish :publish/deliveries []}
        idle   [(outcome "c" {"Publish" :not-attempted "Mirror" :not-attempted})]
        threw  (assoc ran :publish/deliveries [{:record/id "new" :record/delivery :unknown}])
        partly (update threw :publish/deliveries conj {:record/id "newer" :record/delivery :delivered})
        doubt  #(assoc % :record/deliveries {"Publish" :unknown})
        gone   [(outcome "c" {"Mirror" :delivered}) (assoc side :record/deliveries {}) (outcome "idle" {})]
        after  (fn [sink run now]
                 (recovery/outcomes-after before {:sink sink} {:stages [publish] :stage-runs [run]} {} now))]
    (is (= gone (after whole-output-sink ran []))
        "its deliveries and their errors go; another stage's delivery, a rejection and a record nobody sent stay")
    (is (= gone (after whole-output-sink partly []))
        "its sink accounted for one record of two, so the target was written again")
    (is (= before (after whole-output-sink {:stage/id :publish} []))
        "a stage that did not get to its sink replaced nothing")
    (is (= [unsure (doubt side) (outcome "idle" {}) (doubt (outcome "gone" {}))] (after whole-output-sink threw []))
        "its sink gave no account of what it wrote, so what it delivered before is unknown, and nothing goes")
    (is (= before (after (reify conn/SinkConnector) threw []))
        "a sink that does not write its whole output leaves the earlier deliveries as they were")
    (is (= [unsure] (take 1 (after (reify conn/SinkConnector) ran idle)))
        "a delivery this run did not attempt keeps what the earlier run said of it, with the sink's error")))
