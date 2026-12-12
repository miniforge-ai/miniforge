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
(ns ai.miniforge.caller-identity.reference.directory-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.caller-identity.conformance-scenario :as s]
   [ai.miniforge.caller-identity.reference.directory :as directory]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.io File]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ghost (s/id "ghost"))

(def ^{:stratum 0} invalid-directory :anomalies.caller-identity/invalid-directory)

(def ^{:stratum 0} unreadable :anomalies.caller-identity/unreadable-directory)

(def ^{:stratum 0} schema-violations
  {"an unknown key" [assoc :directory/admins #{}]
   "an action miniforge does not define"
   [assoc-in [:directory/members (s/id "bob") :member/own-runs] #{:job/delete}]
   "a caller acting for a non-uuid" [assoc-in [:directory/callers "app-b"] #{"erin"}]
   "a member whose grants name no workflows" [update-in [:directory/members (s/id "bob")] dissoc :member/workflows]
   "a blank workflow id" [update-in [:directory/members (s/id "bob") :member/workflows] conj " "]})

(defn ^{:stratum 0} edited [[f & args]]
  (apply f s/scenario args))

(defn ^{:stratum 0} outcome [result] (if (anomaly/anomaly? result) (anomaly/subtype result) result))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} directory-files
  "A directory file's text, and the directory it reads as or the refusal it gives."
  (let [scenario (pr-str s/scenario)
        appended (pr-str (edited [update-in [:directory/members (s/id "bob") :member/tenant-runs]
                                  conj :run/control]))]
    {"the scenario" [scenario s/scenario]
     "an empty file" ["" unreadable]
     "a truncated directory" ["{:directory/tenants" unreadable]
     "the scenario, then whitespace and a comment" [(str scenario "\n  ; reviewed\n\n") s/scenario]
     "the scenario, then a second, edited directory" [(str scenario "\n" appended) unreadable]
     "the scenario, then a truncated form" [(str scenario "\n{:directory/members") unreadable]}))

(def ^{:stratum 1} broken-references
  "Edits the schema accepts, each with the problem validation names."
  {:tenant/key-not-id [assoc-in [:directory/tenants ghost] (s/tenant "tenant-a")]
   :member/key-not-id [assoc-in [:directory/members ghost] (s/member "alice" "tenant-a" #{} #{})]
   :member/undefined-tenant [assoc-in [:directory/members ghost] (s/member "ghost" "tenant-z" #{} #{})]
   :caller/undefined-principal [update-in [:directory/callers "app-a"] conj ghost]})

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-directory-file-holds-one-edn-value-or-is-refused
  (let [file (doto (File/createTempFile "directory" ".edn") (.deleteOnExit))]
    (doseq [[label [text expected]] directory-files]
      (testing (str "given " label " → " (if (keyword? expected) "refused" "read"))
        (spit file text)
        (is (= expected (outcome (directory/read-edn file)))))))
  (testing "given a file the reader stops in at a signing key → unreadable, without the key"
    (let [file (doto (File/createTempFile "directory" ".edn") (.deleteOnExit))
          signing-key (apply str (repeat 8 "5ec7e75e"))]
      (spit file (str "{:directory/signing-keys {\"app-a\" " signing-key "}}"))
      (is (= unreadable (outcome (directory/read-edn file))))
      (is (not (str/includes? (pr-str (directory/read-edn file)) (subs signing-key 0 16)))))))

(deftest ^{:stratum 2} test-a-directory-the-adapter-cannot-honour-is-refused
  (doseq [[problem edit] broken-references]
    (testing (str "given " problem " → refused naming it")
      (let [refused (directory/validate (edited edit))]
        (is (= invalid-directory (anomaly/subtype refused)))
        (is (contains? (get-in refused [:anomaly/data :problems]) problem)))))
  (doseq [[label edit] schema-violations]
    (testing (str "given " label " → refused")
      (is (= invalid-directory (anomaly/subtype (directory/validate (edited edit))))))))
