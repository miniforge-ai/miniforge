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
(ns ai.miniforge.job-contract.schema-test
  "Request bodies are closed: a field claiming authority, any other
   unknown field, a non-canonical spelling or a payload that does not fit
   the control kind is refused, and an unsupported api_version is refused
   before the body's shape is checked."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.caller-identity.interface :as caller-identity]
   [ai.miniforge.job-contract.fixtures :as f]
   [ai.miniforge.job-contract.interface :as contract]
   [ai.miniforge.job-contract.schema :as schema]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} read-submit
  [body]
  (contract/read-submit (f/->json body)))

(defn- ^{:stratum 0} read-control
  [body]
  (contract/read-control (f/->json body)))

(defn- ^{:stratum 0} refused-as?
  [type result]
  (and (anomaly/anomaly? result) (= type (:anomaly/type result))))

(deftest ^{:stratum 0} test-each-kind-takes-one-action
  (testing "given each control kind → the run action the Authorizer decides on"
    (is (= {:cancel :run/control :input :run/control
            :approval-decision :run/approve :acceptance-decision :run/accept}
           (into {} (map (juxt identity contract/control-action))
                 [:cancel :input :approval-decision :acceptance-decision]))))
  (testing "given every control kind → its action is one caller-identity owns"
    (is (every? caller-identity/actions (map contract/control-action (keys schema/control-rules)))))
  (testing "given an unknown kind → no action"
    (is (nil? (contract/control-action :approve-all))))
  (testing "given each kind → only the decisions carry a decision"
    (is (= [false false true true]
           (map contract/decision-kind? [:cancel :input :approval-decision :acceptance-decision])))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-submit-reads-as-edn
  (testing "given a valid body → its EDN value, with caller inputs left as sent"
    (is (= {:api-version "1.0"
            :workflow    {:id "widget-fix" :version "1.2.0"}
            :inputs      {"prompt" "Add a health check" "options" {"strict" true "retries" [1 2.5M nil]}}
            :resources   {:cpu-millicores 500 :memory-mib 512}}
           (read-submit (f/submit-body)))))
  (testing "given no resources, or only some limits → the limits sent, the rest left to the server"
    (is (not (contains? (read-submit (dissoc (f/submit-body) "resources")) :resources)))
    (is (= {:memory-mib 256} (:resources (read-submit (f/submit-body "resources" {"memory_mib" 256})))))))

(deftest ^{:stratum 1} test-forged-authority-fields-are-refused
  (doseq [field f/forged-authority-fields]
    (testing (str "given " field " in a submit, its workflow or resources, or a control's payload or expected state"
                  " → invalid")
      (is (refused-as? :invalid-input (read-submit (f/submit-body field "tenant-b"))))
      (is (refused-as? :invalid-input (read-submit (assoc-in (f/submit-body) ["workflow" field] true))))
      (is (refused-as? :invalid-input (read-submit (assoc-in (f/submit-body) ["resources" field] 1))))
      (is (refused-as? :invalid-input (read-control (assoc-in (f/control-body "cancel") ["payload" field] true))))
      (is (refused-as? :invalid-input (read-control (assoc-in (f/control-body "cancel") ["expected" field] true)))))))

(deftest ^{:stratum 1} test-unknown-fields-and-other-spellings-are-refused
  (testing "given an unknown field, or a known one spelled otherwise than snake_case → invalid"
    (doseq [body [(f/submit-body "priority" "high")
                  (f/submit-body "profile" {"id" "widget-fix" "version" 1})
                  (dissoc (f/submit-body "apiVersion" "1.0") "api_version")
                  (dissoc (f/submit-body "api-version" "1.0") "api_version")
                  (f/submit-body "resources" {"cpu-millicores" 500})
                  (f/submit-body "resources" {"ephemeral_storage_mib" 1024})
                  (f/submit-body "resources" nil)]]
      (is (refused-as? :invalid-input (read-submit body)) (pr-str body)))))

(deftest ^{:stratum 1} test-unsupported-version-is-decided-first
  (testing "given an api_version this service does not accept → unsupported, even beside an unknown field"
    (is (refused-as? :unsupported (read-submit (f/submit-body "api_version" "1.1"))))
    (is (refused-as? :unsupported (read-submit (f/submit-body "api_version" "2.0" "added_in_2" true))))
    (is (refused-as? :unsupported (read-control (f/control-body "cancel" "api_version" "1.1"))))
    (is (refused-as? :unsupported (read-control (f/control-body "cancel" "api_version" "2.0" "added_in_2" true)))))
  (testing "given an api_version that is missing or not a string → invalid"
    (is (refused-as? :invalid-input (read-submit (f/submit-body "api_version" 1.0))))
    (is (refused-as? :invalid-input (read-control (dissoc (f/control-body "cancel") "api_version"))))
    (is (refused-as? :invalid-input (read-control (f/control-body "cancel" "api_version" 1.0))))))

(deftest ^{:stratum 1} test-submit-shape-refusals
  (testing "given no workflow, an unversioned or partly versioned one, a capital, a zero limit, no inputs → invalid"
    (doseq [body [(dissoc (f/submit-body) "workflow")
                  (f/submit-body "workflow" {"id" "widget-fix"})
                  (f/submit-body "workflow" {"id" "widget-fix" "version" "1.2"})
                  (f/submit-body "workflow" {"id" "widget-fix" "version" "01.2.0"})
                  (f/submit-body "workflow" {"id" "Widget-Fix" "version" "1.2.0"})
                  (f/submit-body "resources" {"cpu_millicores" 0})
                  (f/submit-body "inputs" ["Add a health check"])
                  (dissoc (f/submit-body) "inputs")]]
      (is (refused-as? :invalid-input (read-submit body)) (pr-str body)))))

(deftest ^{:stratum 1} test-each-control-kind-reads
  (testing "given a valid body of each kind → its EDN value"
    (doseq [[wire kind] {"cancel" :cancel "input" :input
                         "approval_decision" :approval-decision "acceptance_decision" :acceptance-decision}]
      (is (= kind (:kind (read-control (f/control-body wire)))) wire))))

(deftest ^{:stratum 1} test-control-must-fit-its-kind
  (testing "given a payload or binding the kind forbids, a misspelled kind or decision, a blank reason → invalid"
    (doseq [body [(f/control-body "cancel" "payload" {"decision" "approve"})
                  (f/control-body "cancel" "payload" {"reason" " \n\t "})
                  (f/control-body "input" "payload" {})
                  (f/control-body "approval_decision" "payload" {"decision" "approve" "value" 1})
                  (update (f/control-body "approval_decision") "expected" dissoc "approval_id")
                  (update (f/control-body "approval_decision") "expected" dissoc "policy_revision")
                  (update (f/control-body "acceptance_decision") "expected" dissoc "candidate_hash")
                  (f/control-body "approval-decision" "payload" {"decision" "approve"})
                  (f/control-body "approval_decision" "payload" {"decision" "approved"})]]
      (is (refused-as? :invalid-input (read-control body)) (pr-str body)))))
