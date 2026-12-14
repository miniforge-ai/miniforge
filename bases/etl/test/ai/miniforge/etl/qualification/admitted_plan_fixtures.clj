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
(ns ai.miniforge.etl.qualification.admitted-plan-fixtures
  "The logical request the admitted-plan gate runs, and the records its
   source returns, as plain data so the report can hash them.

   The pipeline has two branches with no dependency between them, Issues
   and Users. Issues spawns one Notes child per issue while the run is
   going. Check waits for both branches and the children and rejects the
   one record without a :title; Publish writes what is left to a file.")

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} request-key "qualification/admitted-plan")

(def ^{:stratum 0} credential-variable
  "The environment variable the Issues stage's credential comes from. Only
   the fresh process has it set."
  "MINIFORGE_ADMITTED_PLAN_GATE_CREDENTIAL")

(def ^{:stratum 0} credential-value "fixture-credential")

(def ^{:stratum 0} code-text
  "Text the Clojure reader would run as code with *read-eval* on. It is a
   stage config value, so a plan decoder that evaluates ends the process."
  "#=(java.lang.System/exit 3)")

(def ^{:stratum 0} inputs {:window/from "2026-01-01"})

(def ^{:stratum 0} records
  "What the source returns for each resource. :key names a record in what
   the gate observes."
  {"issues"        [{:key "issue-1" :title "Login fails"}
                    {:key "issue-2" :title "Export is slow"}]
   "users"         [{:key "user-1" :title "Reporter"}
                    {:key "user-2"}]
   "notes/issue-1" [{:key "note-1" :title "Seen twice"}]
   "notes/issue-2" [{:key "note-2" :title "Large files only"}]})

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} pipeline
  {:pipeline/name            "Admitted Plan Gate"
   :pipeline/version         "1.0.0"
   :pipeline/mode            :full-refresh
   :pipeline/input-datasets  []
   :pipeline/output-datasets []
   :pipeline/stages
   [{:stage/name            "Issues"
     :stage/family          :ingest
     :stage/connector-ref   :conn/source
     :stage/input-datasets  []
     :stage/output-datasets [:ds/issues]
     :stage/dependencies    []
     :stage/config          {:resource       "issues"
                             :stage/spawn-fn :issue-notes
                             :stage/note     code-text}}
    {:stage/name            "Users"
     :stage/family          :ingest
     :stage/connector-ref   :conn/source
     :stage/input-datasets  []
     :stage/output-datasets [:ds/users]
     :stage/dependencies    []
     :stage/config          {:resource "users"}}
    {:stage/name            "Check"
     :stage/family          :validate
     :stage/input-datasets  [:ds/issues :ds/users]
     :stage/output-datasets [:ds/checked]
     :stage/dependencies    ["Issues" "Users"]
     :stage/config          {:stage/quality-pack
                             {:pack/id    :admitted-plan-gate
                              :pack/rules [{:rule/type :required :rule/field :title}]}}}
    {:stage/name            "Publish"
     :stage/family          :publish
     :stage/connector-ref   :conn/sink
     :stage/input-datasets  [:ds/checked]
     :stage/output-datasets []
     :stage/dependencies    ["Check"]}]})

(def ^{:stratum 1} environment
  "The environment as written, with the credential's placeholder."
  {:env/name   "admitted-plan-gate"
   :env/stages {"Issues" {:source/credential (str "${" credential-variable "}")}}})

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} request
  {:request/key         request-key
   :request/pipeline    pipeline
   :request/environment environment
   :request/inputs      inputs})

(comment
  (map :stage/name (:pipeline/stages pipeline)))
