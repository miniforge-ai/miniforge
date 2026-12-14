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
(ns ai.miniforge.etl.qualification.admitted-plan-faults
  "What the admitted-plan gate injects, as plain data so the report can
   hash it: requests that must be refused, JSON that must not decode, and
   one case per way a single stage ends, each with what must come of it."
  (:require
   [ai.miniforge.etl.qualification.admitted-plan-fixtures :as fx]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} records-of
  "What a stage's outcome says of the `n` records it produced. The probe
   puts the name of the stage for its id."
  [stage-name n]
  [{:artifact/kind :records :artifact/stage stage-name :artifact/count n}])

(def ^{:stratum 0} conflicting-request
  "The gate's request key with other inputs."
  (assoc fx/request :request/inputs {:window/from "2026-02-01"}))

(def ^{:stratum 0} evaluated-property
  "The system property the code in `altered-json` sets if it ever runs."
  "miniforge.admitted-plan-gate.evaluated")

(def ^{:stratum 0} refused-requests
  "Requests that name behavior no worker has. The plan is admitted; the
   worker must refuse it before it opens a connector."
  {:unknown-spawn-fn (assoc-in fx/request
                               [:request/pipeline :pipeline/stages 0 :stage/config :stage/spawn-fn]
                               :no-such-spawn-fn)
   :unknown-rule     (assoc-in fx/request
                               [:request/pipeline :pipeline/stages 2 :stage/config :stage/quality-pack :pack/rules]
                               [{:rule/type :no-such-rule :rule/field :title}])})

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} stage-cases
  "One stage run on its own per case. :case/source names the source:
   :records is the gate's own; any other is the anomaly category its
   extract throws, or :uncategorized for a plain exception."
  [{:case/id     :succeeds
    :case/stage  "Users"
    :case/source :records
    :case/expect {:outcome :succeeded :rejected 0 :artifacts (records-of "Users" 2) :calls [:connect :extract]}}
   {:case/id     :rejects-a-record
    :case/stage  "Check"
    :case/source :records
    :case/expect {:outcome :succeeded :rejected 1 :artifacts (records-of "Check" 1) :calls []}}
   {:case/id     :source-unavailable
    :case/stage  "Users"
    :case/source :anomalies/unavailable
    :case/expect {:outcome :transient-failure :rejected 0 :artifacts [] :calls [:connect :extract]}}
   {:case/id     :source-broken
    :case/stage  "Users"
    :case/source :uncategorized
    :case/expect {:outcome :permanent-failure :rejected 0 :artifacts [] :calls [:connect :extract]}}
   {:case/id         :cancelled
    :case/stage      "Users"
    :case/source     :records
    :case/cancelled? true
    :case/expect     {:outcome :cancelled :rejected 0 :artifacts [] :calls []}}])

(def ^{:stratum 1} ^:private evaluating-form
  "A form `clojure.core/read-string` runs as it reads it, escaped for a JSON
   string."
  (str "#=(java.lang.System/setProperty \\\"" evaluated-property "\\\" \\\"yes\\\") "))

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} altered-json
  "Edits to the encoded plan, as [text replacement]. Each must leave JSON
   that does not decode to a plan, and the code in two of them must not run."
  {:newer-version    ["\"plan/version\":1" "\"plan/version\":2"]
   :another-request  ["\"plan/request-key\":\"" "\"plan/request-key\":\"another/"]
   :renamed-stage    ["\"name\":\"Users\"" "\"name\":\"People\""]
   :cut-short        ["}]}" ""]
   :code-as-stage    ["\"edn\":\"" (str "\"edn\":\"" evaluating-form)]
   :code-as-pipeline ["\"plan/pipeline\":\"" (str "\"plan/pipeline\":\"" evaluating-form)]})

(comment
  (map :case/id stage-cases))
