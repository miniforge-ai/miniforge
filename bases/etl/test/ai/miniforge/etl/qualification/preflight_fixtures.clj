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
(ns ai.miniforge.etl.qualification.preflight-fixtures
  "Fixtures for the strict pipeline preflight gate, as plain data so the
   report can hash them, and the rule check fns they inject.
   `preflight-pipelines` builds their pipelines; `preflight-runs` runs them.

   Every pipeline is ingest → middle → publish, and each fixture changes one
   thing: the middle stage (:fixture/middle), the ingest stage's config
   (:fixture/ingest, a spawn fn returning :fixture/spawn), the sink binding
   (:fixture/sink), or the check fn of the middle stage's one quality rule
   (:fixture/rule).
   :fixture/expect is the refusal a fixture must produce: [stage
   problem-kind missing-ref].")

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} input-records
  "What every source returns."
  [{:id "1" :date "2024-01"} {:id "2" :date "2024-02"}])

;; Fixed ids and names, so fixtures hash the same on every run
(def ^{:stratum 0} ids
  {:source  #uuid "00000000-0000-4000-8000-000000000001"
   :sink    #uuid "00000000-0000-4000-8000-000000000002"
   :ingest  #uuid "00000000-0000-4000-8000-000000000003"
   :middle  #uuid "00000000-0000-4000-8000-000000000004"
   :publish #uuid "00000000-0000-4000-8000-000000000005"
   :raw     #uuid "00000000-0000-4000-8000-000000000006"
   :mid     #uuid "00000000-0000-4000-8000-000000000007"})

(def ^{:stratum 0} stage-names
  {:ingest  "Ingest"
   :middle  "Middle"
   :publish "Publish"})

(def ^{:stratum 0} registered
  "The names the runner context registers. Every other name is unresolved."
  {:transforms [:registered-transform]
   :spawn-fns  [:registered-spawn]})

;; Fixtures
(def ^{:stratum 0} named-faults
  "The four faults the gate names, one fixture each. Both paths run them."
  [{:fixture/id     :unresolved-transform
    :fixture/middle {:stage/family :transform
                     :stage/config {:stage/transform {:transform/type :no-such-transform}}}
    :fixture/expect [:middle :transform/unresolved :no-such-transform]}
   {:fixture/id     :unresolved-spawn-fn
    :fixture/ingest {:stage/spawn-fn :no-such-spawn}
    :fixture/expect [:ingest :spawn-fn/unresolved :no-such-spawn]}
   {:fixture/id     :unknown-quality-rule
    :fixture/middle {:stage/family :validate
                     :stage/config {:stage/quality-pack
                                    {:pack/id    :fixture-pack
                                     :pack/rules [{:rule/type :custom :rule/id :no-such-rule}]}}}
    :fixture/expect [:middle :quality-rule/unresolved :no-such-rule]}
   {:fixture/id     :validator-without-pack
    :fixture/middle {:stage/family :validate :stage/config {}}
    :fixture/expect [:middle :processing/undeclared :validate]}])

(def ^{:stratum 0} other-refusals
  "More preflight refusals: a transform-family stage with no processing,
   and a publish stage bound to a connector that cannot publish."
  [{:fixture/id     :transform-family-without-processing
    :fixture/middle {:stage/family :normalize :stage/config {}}
    :fixture/expect [:middle :processing/undeclared :normalize]}
   {:fixture/id     :sink-without-publish-role
    :fixture/sink   :source-only
    :fixture/expect [:publish :connector/role :connector/sink]}])

(def ^{:stratum 0} controls
  "Pipelines that must run: every name resolves, or the middle stage or a
   spawned child declares pass-through."
  [{:fixture/id     :resolved-transform
    :fixture/middle {:stage/family :transform
                     :stage/config {:stage/transform {:transform/type :registered-transform}}}}
   {:fixture/id     :pass-through-normalize
    :fixture/middle {:stage/family :normalize :stage/config {:stage/pass-through? true}}}
   {:fixture/id     :pass-through-validate
    :fixture/middle {:stage/family :validate :stage/config {:stage/pass-through? true}}}
   {:fixture/id     :spawned-pass-through-child
    :fixture/ingest {:stage/spawn-fn :registered-spawn}
    :fixture/spawn  {:spawn/name   "Pass-through child"
                     :spawn/family :transform
                     :spawn/config {:stage/pass-through? true}}}])

(def ^{:stratum 0} mid-run-faults
  "Faults preflight cannot see: a stage spawned during the run that declares
   no processing, and quality rules that break when they run."
  [{:fixture/id     :spawned-child-without-processing
    :fixture/ingest {:stage/spawn-fn :registered-spawn}
    :fixture/spawn  {:spawn/name   "Unprocessed child"
                     :spawn/family :transform}}
   {:fixture/id         :rule-throws
    :fixture/rule       :throws
    :fixture/rule-error :rule/threw}
   {:fixture/id         :rule-assertion-error
    :fixture/rule       :assertion-error
    :fixture/rule-error :rule/threw}
   {:fixture/id         :rule-malformed-verdict
    :fixture/rule       :malformed-verdict
    :fixture/rule-error :rule/malformed-verdict}])

(def ^{:stratum 0} rule-controls
  "Rules that run: one accepts every record, one rejects the first. A
   rejection is a quality result, so both stages complete and publish; the
   second pipeline declares that it may publish without the record.
   `:fixture/rejected` lists the input-record indexes the rule rejects."
  [{:fixture/id       :rule-accepts
    :fixture/rule     :accepts
    :fixture/rejected []}
   {:fixture/id       :rule-rejects-first
    :fixture/rule     :rejects-first
    :fixture/rejected [0]
    :fixture/declared {:pipeline/record-id :id :pipeline/publication :allow-partial}}])

(def ^{:stratum 0} shipped-packs
  "Every pipeline under packs/data-foundry, with the env it validates with."
  [["packs/data-foundry/github-data/pipelines/github-extract.edn"
    "packs/data-foundry/github-data/envs/local.edn"]
   ["packs/data-foundry/gitlab-data/pipelines/gitlab-extract.edn"
    "packs/data-foundry/gitlab-data/envs/local.edn"]
   ["packs/data-foundry/risk-data/pipelines/fred-risk-data.edn"
    "packs/data-foundry/risk-data/envs/fred-local.edn"]])

(def ^{:stratum 0} docs-path "docs/user-guide/pipeline-stages.md")

;; Rule checks, by :fixture/rule
(defn- ^{:stratum 0} throwing-check [_record] (throw (IllegalStateException.)))

(defn- ^{:stratum 0} asserting-check [_record] (throw (AssertionError.)))

(defn- ^{:stratum 0} malformed-check [_record] {:valid? "yes"})

(defn- ^{:stratum 0} accepting-check [_record] {:valid? true})

(defn- ^{:stratum 0} reject-first-check [record] {:valid? (not= "1" (:id record))})

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} runner-fixtures
  "Everything the pipeline runner path runs."
  (into [] cat [named-faults other-refusals controls mid-run-faults rule-controls]))

(def ^{:stratum 1} etl-fixtures
  "Everything the ETL entry point runs: the named faults and the validate
   pass-through control."
  (into named-faults (filter #(= :pass-through-validate (:fixture/id %))) controls))

(def ^{:stratum 1} refusal-fixtures
  "Every fixture preflight must refuse."
  (into named-faults other-refusals))

(def ^{:stratum 1} rule-faults
  "The broken-rule fixtures."
  (filterv :fixture/rule mid-run-faults))

(def ^{:stratum 1} rule-checks
  {:throws            throwing-check
   :assertion-error   asserting-check
   :malformed-verdict malformed-check
   :accepts           accepting-check
   :rejects-first     reject-first-check})

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} fixtures
  "Every fixture the scenario runs, for the report's fixture hash."
  {:input         input-records
   :runner        runner-fixtures
   :etl           etl-fixtures
   :shipped-packs shipped-packs})

(def ^{:stratum 2} by-id
  "Runner fixtures by :fixture/id."
  (into {} (map (juxt :fixture/id identity)) runner-fixtures))

(comment
  (map :fixture/id runner-fixtures)
  (by-id :rule-throws))
