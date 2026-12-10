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
(ns ai.miniforge.etl.qualification.preflight-criteria
  "Judges what the preflight gate's fixtures did, one result per criterion.
   `observed` is {:runner {fixture-id run} :etl {fixture-id run} :packs
   [validation] :unlisted-packs [path] :docs text}. Each result carries the
   fixtures it judged as its faults and the runs it judged as observed
   state."
  (:require
   [ai.miniforge.etl.qualification.messages :as msg]
   [ai.miniforge.etl.qualification.preflight-fixtures :as fx]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} result [id pass? reason-key faults observed]
  (cond-> {:criterion/id       id
           :criterion/status   (if pass? :status/pass :status/fail)
           :criterion/faults   (vec faults)
           :criterion/observed observed}
    (not pass?) (assoc :criterion/reason (msg/t reason-key))))

(defn- ^{:stratum 0} runs-of [runs fixtures]
  (into {} (map (fn [{:fixture/keys [id]}] [id (get runs id)])) fixtures))

(defn- ^{:stratum 0} refused-before-io?
  "Refused with no stage run and no connector call. An ETL run has no call
   counts; its output file stands in for the sink."
  [run]
  (and (false? (:success? run))
       (false? (:scheduled? run))
       (empty? (:source-calls run))
       (empty? (:sink-calls run))
       (not (:published? run))))

(defn- ^{:stratum 0} expected-problem [fixture]
  (let [[stage kind ref] (:fixture/expect fixture)]
    {:stage/id          (get fx/ids stage)
     :stage/name        (get fx/stage-names stage)
     :preflight/problem kind
     :preflight/ref     ref}))

(defn- ^{:stratum 0} published? [run]
  (or (true? (:published? run))
      (boolean (some #{:publish} (:sink-calls run)))))

(defn- ^{:stratum 0} stage-run [run stage-name]
  (some #(when (= stage-name (:stage/name %)) %) (:stage-runs run)))

(def ^{:stratum 0} ^:private doc-sections
  ["## Required processing by family"
   "## Optional processing: declared pass-through"
   "## Stages spawned during a run"
   "## Rules that fail to run"])

(defn- ^{:stratum 0} problem-kinds [{:keys [runner etl]}]
  (into (sorted-set)
        (comp (mapcat :problems) (map :preflight/problem))
        (concat (vals runner) (vals etl))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} runner-refusal?
  "Refused before any I/O, naming exactly the expected problem by stage id."
  [run fixture]
  (and (refused-before-io? run)
       (= [(expected-problem fixture)] (:problems run))))

(defn- ^{:stratum 1} etl-refusal?
  "Refused before any stage ran or anything published, naming exactly the
   expected problem. The ETL resolver mints stage ids, so the id is checked
   to be present, not equal."
  [run fixture]
  (let [[problem & more] (:problems run)]
    (and (refused-before-io? run)
         (nil? more)
         (uuid? (:stage/id problem))
         (= (dissoc (expected-problem fixture) :stage/id) (dissoc problem :stage/id)))))

(defn- ^{:stratum 1} pass-through-receipt?
  "Ran and published, with the middle stage completed and marked as a
   declared pass-through."
  [run]
  (let [middle (stage-run run (:middle fx/stage-names))]
    (and (true? (:success? run))
         (published? run)
         (= :completed (:status middle))
         (true? (:pass-through? middle)))))

(defn- ^{:stratum 1} child-refused?
  "The spawned child failed as a configuration error and nothing published."
  [run fixture]
  (let [child (stage-run run (get-in fixture [:fixture/spawn :spawn/name]))]
    (and (false? (:success? run))
         (not (published? run))
         (= :failed (:status child))
         (= :configuration (:error-kind child)))))

(defn- ^{:stratum 1} rule-error?
  "The validate stage failed as an execution error with only the expected
   rule-error kind, and nothing published."
  [run fixture]
  (let [middle (stage-run run (:middle fx/stage-names))]
    (and (false? (:success? run))
         (not (published? run))
         (= :failed (:status middle))
         (= :execution (:error-kind middle))
         (= #{(:fixture/rule-error fixture)} (set (:rule-errors middle))))))

(defn ^{:stratum 1} shipped-packs
  "Every shipped pack validates, and none is left out of the list."
  [{:keys [packs unlisted-packs]}]
  (let [pass? (and (seq packs) (every? :valid? packs) (empty? unlisted-packs))]
    (result :preflight/shipped-packs pass? :reason/shipped-packs []
            {:packs packs :unlisted unlisted-packs})))

(defn ^{:stratum 1} stage-docs
  "The user guide has the required, optional, spawned and broken-rule
   sections, and names every problem kind the fixtures produced."
  [{:keys [docs] :as observed}]
  (let [wanted  (into doc-sections (map #(str "`" % "`")) (problem-kinds observed))
        missing (if docs (filterv #(not (str/includes? docs %)) wanted) wanted)]
    (result :preflight/stage-docs (empty? missing) :reason/stage-docs []
            {:doc fx/docs-path :missing missing})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} before-io
  "Every refusal fixture is refused before I/O with its expected problem,
   and the resolved control runs, so the refusals are not a runner that
   refuses everything."
  [{:keys [runner]}]
  (let [refusals (into fx/named-faults fx/other-refusals)
        control  (get runner :resolved-transform)
        pass?    (and (every? #(runner-refusal? (get runner (:fixture/id %)) %) refusals)
                      (true? (:success? control))
                      (published? control))]
    (result :preflight/before-io pass? :reason/before-io refusals
            {:refusals (runs-of runner refusals) :resolved-control control})))

(defn ^{:stratum 2} structured-refusal
  "Each named fault is refused with its stage and missing capability, with
   no sink call, through the pipeline runner and through the ETL entry
   point."
  [{:keys [runner etl]}]
  (let [faults fx/named-faults
        pass?  (every? #(and (runner-refusal? (get runner (:fixture/id %)) %)
                             (etl-refusal? (get etl (:fixture/id %)) %))
                       faults)]
    (result :preflight/structured-refusal pass? :reason/structured-refusal faults
            {:runner (runs-of runner faults) :etl (runs-of etl faults)})))

(defn ^{:stratum 2} explicit-pass-through
  "Declared pass-through runs with a receipt on both paths; a stage with no
   processing is refused, whether preflight sees it or it is spawned."
  [{:keys [runner etl]}]
  (let [by-id      (into {} (map (juxt :fixture/id identity)) fx/runner-fixtures)
        declared   [:pass-through-normalize :pass-through-validate]
        undeclared [:validator-without-pack :transform-family-without-processing]
        child      (by-id :spawned-child-without-processing)
        fixtures   (mapv by-id (concat declared undeclared [(:fixture/id child)]))
        pass?      (and (every? #(pass-through-receipt? (get runner %)) declared)
                        (pass-through-receipt? (get etl :pass-through-validate))
                        (every? #(runner-refusal? (get runner %) (by-id %)) undeclared)
                        (child-refused? (get runner (:fixture/id child)) child))]
    (result :preflight/explicit-pass-through pass? :reason/explicit-pass-through fixtures
            {:runner (runs-of runner fixtures)
             :etl    {:pass-through-validate (get etl :pass-through-validate)}})))

(defn ^{:stratum 2} rule-execution-error
  "A rule that throws, fails an assertion or returns a malformed verdict
   fails its stage as an execution error and publishes nothing."
  [{:keys [runner]}]
  (let [faults (filterv :fixture/rule fx/mid-run-faults)
        pass?  (every? #(rule-error? (get runner (:fixture/id %)) %) faults)]
    (result :preflight/rule-execution-error pass? :reason/rule-execution-error faults
            {:runner (runs-of runner faults)})))
