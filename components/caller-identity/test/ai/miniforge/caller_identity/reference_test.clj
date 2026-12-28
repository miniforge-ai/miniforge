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
(ns ai.miniforge.caller-identity.reference-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.caller-identity.conformance-scenario :as s]
   [ai.miniforge.caller-identity.interface :as ci]
   [ai.miniforge.caller-identity.reference.revision :as revision]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.io File]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} material [caller-id principal-id]
  {:material/caller-id caller-id :material/principal-id principal-id})

(def ^{:stratum 0} reasons
  "Actor, action, run owner and run tenant, and the reason the reference adapter gives."
  [["alice" :run/read "alice" "tenant-a" :granted/own-run]
   ["carol" :run/read "alice" "tenant-a" :granted/tenant-run]
   ["carol" :run/control "alice" "tenant-a" :denied/not-granted]
   ["erin" :run/read "alice" "tenant-a" :denied/cross-tenant]])

(defn ^{:stratum 0} every-workflow
  "`scenario` with every member's grants covering both of its workflows."
  [scenario]
  (update scenario :directory/members update-vals #(assoc % :member/workflows #{"implement" "deploy"})))

(deftest ^{:stratum 0} test-a-revision-hashes-the-tenant-id-and-grants-not-display-names
  (let [revision-of (fn [directory tenant] (revision/policy-revision directory (s/id tenant)))
        renamed (-> s/scenario
                    (assoc-in [:directory/tenants (s/id "tenant-a") :tenant/display-name] "Tenant A")
                    (assoc-in [:directory/members (s/id "alice") :member/principal :principal/display-name] "Al"))
        no-members (assoc s/scenario :directory/members {} :directory/callers {})]
    (testing "given display names edited → the same revision"
      (is (= (revision-of s/scenario "tenant-a") (revision-of renamed "tenant-a"))))
    (testing "given two tenants with the same grants → different revisions"
      (is (not= (revision-of no-members "tenant-a") (revision-of no-members "tenant-b"))))))

(deftest ^{:stratum 0} test-a-revision-ignores-the-callers-printer-settings
  (let [no-callers (assoc s/scenario :directory/callers {})
        revisions #(vec (for [directory [s/scenario no-callers] tenant ["tenant-a" "tenant-b"]]
                          (revision/policy-revision directory (s/id tenant))))
        plain (revisions)]
    (testing "given *print-length* 1, *print-level* 1 and *print-meta* → the same revisions as without them"
      (is (= plain (binding [*print-length* 1 *print-level* 1 *print-meta* true] (revisions)))))
    (testing "given each tenant, with and without its delegations → four revisions"
      (is (apply distinct? plain)))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} harness {:build ci/reference-adapter :material material})

(deftest ^{:stratum 1} test-a-directory-file-loads-as-an-adapter
  (let [file (doto (File/createTempFile "directory" ".edn") (.deleteOnExit))]
    (spit file (pr-str s/scenario))
    (is (= "app-a" (:identity/caller (ci/authenticate (ci/load-reference-adapter file)
                                                      (material "app-a" (s/id "alice"))))))
    (is (= :anomalies.caller-identity/unreadable-directory
           (anomaly/subtype (ci/load-reference-adapter (File. file "missing.edn")))))
    (is (= :anomalies.caller-identity/invalid-directory
           (anomaly/subtype (ci/reference-adapter (dissoc s/scenario :directory/callers)))))))

(deftest ^{:stratum 1} test-malformed-authentication-material-does-not-disclose-extra-keys
  (testing "given an extra credential-shaped key → invalid-input with empty data"
    (let [secret-shaped-key (apply str (repeat 8 "d0c0ffee"))
          adapter (ci/reference-adapter s/scenario)
          refused (ci/authenticate adapter (assoc (material "app-a" (s/id "alice")) secret-shaped-key true))]
      (is (= :anomalies.caller-identity/invalid-input (anomaly/subtype refused)))
      (is (= {} (:anomaly/data refused)))
      (is (not (str/includes? (pr-str refused) secret-shaped-key))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-the-reference-adapter-conforms
  (is (= [] (remove :check/passed? (ci/check-adapter harness)))))

(deftest ^{:stratum 2} test-the-reference-adapter-gives-its-reasons
  (let [adapter (ci/reference-adapter s/scenario)]
    (doseq [[actor action owner run-tenant reason] reasons]
      (testing (str "given " actor " " action " on " owner "'s run → " reason)
        (let [acting (s/acting adapter harness actor)]
          (is (= reason (:decision/reason (ci/authorize adapter acting action (s/run owner run-tenant))))))))
    (testing "given bob submitting a deploy run, a workflow his grants do not cover → workflow not granted"
      (is (= :denied/workflow-not-granted
             (:decision/reason (ci/authorize adapter (s/acting adapter harness "bob") :run/submit
                                             (s/run "bob" "tenant-a" "deploy"))))))
    (testing "given material without a caller id, or an unknown caller → invalid input, unknown caller"
      (is (= :anomalies.caller-identity/invalid-input
             (anomaly/subtype (ci/authenticate adapter {:material/principal-id (s/id "alice")}))))
      (is (= :anomalies.caller-identity/unknown-caller
             (anomaly/subtype (ci/authenticate adapter (material "app-z" (s/id "alice")))))))))

(deftest ^{:stratum 2} test-the-workflow-checks-catch-an-adapter-that-ignores-workflows
  (testing "given grants that cover every workflow → exactly the workflow denials and the workflow edit fail"
    (is (= #{:authorize/bob-submit-bob-deploy-run-in-tenant-a :authorize/carol-read-alice-deploy-run-in-tenant-a
             :revision/workflow-grant-edit}
           (set (map :check/id (remove :check/passed? (ci/check-adapter
                                                       (assoc harness :build
                                                              (comp ci/reference-adapter every-workflow))))))))))

(deftest ^{:stratum 2} test-an-acting-context-the-directory-no-longer-supports-is-refused
  (let [alice (s/acting (ci/reference-adapter s/scenario) harness "alice")
        erin (s/acting (ci/reference-adapter s/scenario) harness "erin")
        alice-tenant [:directory/members (s/id "alice") :member/principal :principal/tenant-id]
        moved (ci/reference-adapter (assoc-in s/scenario alice-tenant (s/id "tenant-b")))
        without-b (ci/reference-adapter
                   {:directory/tenants (dissoc (:directory/tenants s/scenario) (s/id "tenant-b"))
                    :directory/members (dissoc (:directory/members s/scenario) (s/id "erin"))
                    :directory/callers (dissoc s/callers "app-b")})]
    (testing "given alice moved to tenant-b after she authenticated → not a member"
      (is (= :denied/not-member
             (:decision/reason (ci/authorize moved alice :run/read (s/run "alice" "tenant-a"))))))
    (testing "given tenant-b removed after erin authenticated → unknown tenant"
      (is (= :anomalies.caller-identity/unknown-tenant
             (anomaly/subtype
              (ci/authorize without-b erin :run/read (s/run "erin" "tenant-b"))))))))
