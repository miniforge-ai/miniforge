;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester (christopher@miniforge.ai)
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
(ns ai.miniforge.job-service.thin-client-integration-test
  (:require
   [ai.miniforge.caller-identity.interface :as caller]
   [ai.miniforge.job-contract.interface :as contract]
   [ai.miniforge.job-service.http-fixture :as http]
   [clojure.java.shell :as shell]
   [clojure.string :as string]
   [clojure.test :refer [deftest is]])
  (:import
   [java.net.http HttpClient]
   [java.nio.file Files]
   [java.nio.file.attribute FileAttribute PosixFilePermissions]
   [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} retry-key "generated-client-retry")

(defn- ^{:stratum 0} alice-id []
  (some (fn [{:member/keys [principal]}]
          (when (= "alice" (:principal/display-name principal))
            (:principal/id principal)))
        (vals (:directory/members caller/conformance-scenario))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} run-client [port principal key request]
  (shell/sh "python3" "../job-client-example/job_client.py"
            "--origin" (str "http://127.0.0.1:" port)
            "--caller" "app-a"
            "--principal" (str principal)
            "--key-file" key
            "--request" request
            "--idempotency-key" retry-key))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-thin-client-submits-and-inspects-one-durable-run
  (let [root (Files/createTempDirectory "thin-job-client" (make-array FileAttribute 0))
        ledger (str (.resolve root "ledger"))
        principal (alice-id)
        private-permissions (PosixFilePermissions/asFileAttribute (PosixFilePermissions/fromString "rw-------"))
        key (str (Files/createFile (.resolve root "fixture.key") (into-array FileAttribute [private-permissions])))
        request (str (.resolve root "submit.json"))
        body (http/submit-body "thin-client")
        calls (atom [])
        started (promise)]
    (add-watch calls ::worker-started (fn [_ _ _ entries] (deliver started (ffirst entries))))
    (try
      (spit key (http/fixture-keys "app-a"))
      (spit request body)
      (with-redefs [http/fixture-time (Instant/now)]
        (http/with-service ledger calls
          (fn [port _]
            (with-open [client (-> (HttpClient/newBuilder) (.connectTimeout http/timeout) (.build))]
              (is (= {:status 201 :body nil}
                     (http/send! client port "alice" "/v1/jobs" body
                                 {:idempotency-key retry-key :discard-body? true}))))
            (is (uuid? (deref started (.toMillis http/timeout) nil)))))
        (http/with-service ledger calls
          (fn [port _]
            (let [{:keys [out exit]} (run-client port principal key request)
                  job (contract/read-value contract/Job out)]
              (is (zero? exit))
              (is (= (deref started 0 ::not-started) (:run-id job)))
              (is (= {:state :completed :attempt 1} (:execution job)))
              (is (= [[(:run-id job) {"task" "thin-client"}]] @calls)))
            (spit request (http/submit-body "different"))
            (let [{:keys [exit err]} (run-client port principal key request)]
              (is (= 1 exit))
              (is (= "Job service returned HTTP 409." (string/trim err)))))))
      (is (= 1 (count @calls)))
      (finally (http/remove-fixture! (str root))))))

(comment
  (test-thin-client-submits-and-inspects-one-durable-run))
