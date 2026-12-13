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
  "Judges what the preflight gate's fixtures did, one result per criterion,
   from what `preflight-observe/observe` gathered. Each result carries the
   fault fixtures it judged as its faults, and their runs and the controls'
   runs as observed state. A missing run fails its criterion."
  (:require
   [ai.miniforge.etl.qualification.messages :as msg]
   [ai.miniforge.etl.qualification.preflight-fixtures :as fx]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} result [id pass? reason-key faults evidence]
  (let [status (if pass? :status/pass :status/fail)
        row    {:criterion/id       id
                :criterion/status   status
                :criterion/faults   (vec faults)
                :criterion/observed evidence}]
    (if pass? row (assoc row :criterion/reason (msg/t reason-key)))))

(defn- ^{:stratum 0} runs-of [runs fixtures]
  (select-keys runs (map :fixture/id fixtures)))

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

(defn- ^{:stratum 0} sink-unused?
  "A runner run's sink-call log is recorded and holds no publish. A missing
   log is no evidence that nothing published."
  [run]
  (and (vector? (:sink-calls run))
       (not-any? #{:publish} (:sink-calls run))))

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

(defn ^{:stratum 1} shipped-packs
  "Every listed pack has exactly one validation result and validates, and no
   pack is left out of the list."
  [{:keys [packs unlisted-packs]}]
  (let [listed   (map first fx/shipped-packs)
        results  (map :pipeline packs)
        missing  (vec (remove (set results) listed))
        one-each (= (sort listed) (sort results))
        pass?    (boolean (and one-each (every? :valid? packs) (empty? unlisted-packs)))
        evidence {:packs    packs
                  :missing  missing
                  :unlisted unlisted-packs}]
    (result :preflight/shipped-packs pass? :reason/shipped-packs [] evidence)))

(defn- ^{:stratum 1} runner-refusal?
  "Refused before any I/O, naming exactly the expected problem by stage id.
   Both connectors' call recordings must be present: a missing one is no
   evidence that the connector was not called."
  [runs fixture]
  (let [run (get runs (:fixture/id fixture))]
    (and (refused-before-io? run)
         (vector? (:source-calls run))
         (vector? (:sink-calls run))
         (= [(expected-problem fixture)] (:problems run)))))

(defn- ^{:stratum 1} etl-refusal?
  "Refused before any stage ran or anything published, naming exactly the
   expected problem. The ETL resolver mints stage ids, so the id is checked
   to be present, not equal. The ETL path records no connector calls, so
   `:published?` must be recorded as false."
  [runs fixture]
  (let [run              (get runs (:fixture/id fixture))
        [problem & more] (:problems run)
        expected         (dissoc (expected-problem fixture) :stage/id)]
    (and (refused-before-io? run)
         (false? (:published? run))
         (nil? more)
         (uuid? (:stage/id problem))
         (= expected (dissoc problem :stage/id)))))

(defn- ^{:stratum 1} control-ran?
  "Ran and published."
  [runs fixture]
  (let [run (get runs (:fixture/id fixture))]
    (and (true? (:success? run)) (published? run))))

(defn- ^{:stratum 1} pass-through-receipt?
  "Ran and published, with the named stage completed and marked as a
   declared pass-through."
  [run stage-name]
  (let [stage (stage-run run stage-name)]
    (and (true? (:success? run))
         (published? run)
         (= :completed (:status stage))
         (true? (:pass-through? stage)))))

(defn- ^{:stratum 1} rule-ran?
  "Ran and published, with the validate stage completed, no rule errors,
   and a quality report over every input record that rejected exactly the
   fixture's records."
  [runs fixture]
  (let [run      (get runs (:fixture/id fixture))
        middle   (stage-run run (:middle fx/stage-names))
        quality  (:quality middle)
        rejected (:fixture/rejected fixture)
        total    (count fx/input-records)]
    (and (true? (:success? run))
         (published? run)
         (= :completed (:status middle))
         (empty? (:rule-errors middle))
         (= [total (- total (count rejected)) (count rejected)]
            ((juxt :total :passed :failed) quality))
         (= rejected (mapv :record-index (:violations quality))))))

(defn- ^{:stratum 1} child-refused?
  "The spawned child failed as a configuration error, and the recorded sink
   calls hold no publish."
  [runs fixture]
  (let [run   (get runs (:fixture/id fixture))
        child (stage-run run (get-in fixture [:fixture/spawn :spawn/name]))]
    (and (false? (:success? run))
         (sink-unused? run)
         (= :failed (:status child))
         (= :configuration (:error-kind child)))))

(defn- ^{:stratum 1} rule-error?
  "The validate stage failed as an execution error with only the expected
   rule-error kind, and the recorded sink calls hold no publish."
  [runs fixture]
  (let [run    (get runs (:fixture/id fixture))
        middle (stage-run run (:middle fx/stage-names))]
    (and (false? (:success? run))
         (sink-unused? run)
         (= :failed (:status middle))
         (= :execution (:error-kind middle))
         (= #{(:fixture/rule-error fixture)} (set (:rule-errors middle))))))

(defn- ^{:stratum 1} missing-docs
  "Sections and observed problem kinds the user guide does not contain."
  [{:keys [docs] :as observed}]
  (let [kinds  (map #(str "`" % "`") (problem-kinds observed))
        wanted (into doc-sections kinds)]
    (filterv #(not (str/includes? (str docs) %)) wanted)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} before-io
  "Every refusal fixture is refused before I/O with its expected problem,
   and every control runs, so the refusals are not a runner that refuses
   every transform, validate, spawn or sink."
  [{:keys [runner]}]
  (let [refusals fx/refusal-fixtures
        refused? (every? (partial runner-refusal? runner) refusals)
        ran?     (every? (partial control-ran? runner) fx/controls)
        pass?    (and refused? ran?)
        refused  (runs-of runner refusals)
        controls (runs-of runner fx/controls)
        evidence {:refusals refused
                  :controls controls}]
    (result :preflight/before-io pass? :reason/before-io refusals evidence)))

(defn ^{:stratum 2} structured-refusal
  "Each named fault is refused with its stage and missing capability, with
   no sink call, through the pipeline runner and through the ETL entry
   point."
  [{:keys [runner etl]}]
  (let [faults      fx/named-faults
        runner?     (every? (partial runner-refusal? runner) faults)
        etl?        (every? (partial etl-refusal? etl) faults)
        pass?       (and runner? etl?)
        runner-runs (runs-of runner faults)
        etl-runs    (runs-of etl faults)
        evidence    {:runner runner-runs
                     :etl    etl-runs}]
    (result :preflight/structured-refusal pass? :reason/structured-refusal faults evidence)))

(defn ^{:stratum 2} explicit-pass-through
  "Declared pass-through runs with a receipt on both paths, spawned or not;
   a stage with no processing is refused, spawned or not."
  [{:keys [runner etl]}]
  (let [middle      (:middle fx/stage-names)
        declared    [:pass-through-normalize :pass-through-validate]
        spawned     (get runner :spawned-pass-through-child)
        spawn-name  (get-in (fx/by-id :spawned-pass-through-child) [:fixture/spawn :spawn/name])
        undeclared  (mapv fx/by-id [:validator-without-pack :transform-family-without-processing])
        child       (fx/by-id :spawned-child-without-processing)
        faults      (conj undeclared child)
        etl-run     (get etl :pass-through-validate)
        receipts?   (every? #(pass-through-receipt? (get runner %) middle) declared)
        spawned?    (pass-through-receipt? spawned spawn-name)
        etl-receipt (pass-through-receipt? etl-run middle)
        refused?    (every? (partial runner-refusal? runner) undeclared)
        child?      (child-refused? runner child)
        pass?       (and receipts? spawned? etl-receipt refused? child?)
        controls    (select-keys runner (conj declared :spawned-pass-through-child))
        evidence    {:runner   (runs-of runner faults)
                     :controls controls
                     :etl      {:pass-through-validate etl-run}}]
    (result :preflight/explicit-pass-through pass? :reason/explicit-pass-through faults evidence)))

(defn ^{:stratum 2} rule-execution-error
  "A rule that throws, fails an assertion or returns a malformed verdict
   fails its stage as an execution error and publishes nothing, while a
   rule that accepts or rejects records completes and publishes."
  [{:keys [runner]}]
  (let [faults   fx/rule-faults
        errors?  (every? (partial rule-error? runner) faults)
        ran?     (every? (partial rule-ran? runner) fx/rule-controls)
        pass?    (and errors? ran?)
        evidence {:runner   (runs-of runner faults)
                  :controls (runs-of runner fx/rule-controls)}]
    (result :preflight/rule-execution-error pass? :reason/rule-execution-error faults evidence)))

(defn ^{:stratum 2} stage-docs
  "The user guide has the required, optional, spawned and broken-rule
   sections, and names every problem kind the fixtures produced."
  [observed]
  (let [missing  (missing-docs observed)
        evidence {:doc     fx/docs-path
                  :missing missing}]
    (result :preflight/stage-docs (empty? missing) :reason/stage-docs [] evidence)))

(comment
  (expected-problem (first fx/named-faults)))
