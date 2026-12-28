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
(ns ai.miniforge.sandbox-cli.output-test
  (:require
   [ai.miniforge.sandbox-cli.output :as output]
   [cheshire.core :as json]
   [clojure.string :as str]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} distinguish-operation-results
  (let [id (str (random-uuid))
        data {"operationId" id "operationUrl" (str "/v1/operations/" id)}]
    (doseq [outcome [:accepted :pending :verified :read]]
      (let [{:keys [exit stdout]} (output/render {:outcome outcome :value data})]
        (is (zero? exit))
        (is (= {"outcome" (name outcome) "result" data} (json/parse-string stdout)))
        (is (= 1 (count (str/split-lines stdout))))
        (is (str/ends-with? stdout "\n"))))
    (doseq [problem [:failed :uncertain :conflict]]
      (let [result (output/render {:outcome problem :operation-id (parse-uuid id) :body "private"})]
        (is (= 1 (:exit result)))
        (is (= id (get-in (json/parse-string (:stdout result)) ["error" "details" "operationId"])))
        (is (not (str/includes? (:stdout result) "private")))))))

(deftest ^{:stratum 0} stable-machine-readable-failures
  (doseq [[code status] [[:invalid 2] [:configuration 3] [:refused 4] [:unauthenticated 4]
                         [:missing 5] [:failed 1] [:uncertain 1] [:unavailable 1] [:interrupted 130]]]
    (let [result (output/render {:outcome code :exception "private" :debug "private"})
          error (get (json/parse-string (:stdout result)) "error")]
      (is (= status (:exit result)))
      (is (= (name code) (get error "code")))
      (is (not (str/blank? (get error "message"))))
      (is (not (str/includes? (:stdout result) "private"))))))

(deftest ^{:stratum 0} refuse-an-unrecognized-outcome
  (doseq [bad [nil {} (sorted-map "x" "private") {:outcome :success} {:outcome :read}
               {:outcome :verified :value "private"} {:outcome :failed :operation-id "private"}]]
    (let [result (output/render bad)]
      (is (= 1 (:exit result)))
      (is (not (str/includes? (:stdout result) "private"))))))

(deftest ^{:stratum 0} internal-errors-cannot-be-success-results
  (doseq [value [{:anomaly/message "private"} {"events" [{:debug "private"}]}]]
    (let [result (output/render {:outcome :read :value value})]
      (is (= 1 (:exit result)))
      (is (not (str/includes? (:stdout result) "private"))))))

(deftest ^{:stratum 0} preserve-finite-wire-values
  (doseq [n [0.25M 0.25 ##NaN ##Inf ##-Inf]]
    (let [result (output/render {:outcome :read :value {"sample" n}})]
      (if (Double/isFinite (double n))
        (is (= 0.25 (get-in (json/parse-string (:stdout result)) ["result" "sample"])))
        (is (= 1 (:exit result)))))))

(deftest ^{:stratum 0} retain-authorized-recovery-coordinates
  (let [id (random-uuid)
        recovery {:operation-id id :cursor "--status" :position 7}
        info #(get-in (json/parse-string (:stdout (output/render %))) ["error" "details"])]
    (doseq [code [:failed :uncertain]]
      (is (= {"operationId" (str id) "cursor" "--status" "position" 7}
             (info (assoc recovery :outcome code))))
      (doseq [bad [{:cursor "bad data"} {:position nil} {:position 9007199254740992}
                   {:position -1} {:cursor (apply str (repeat 257 "x"))}]]
        (is (= {"operationId" (str id)} (info (merge recovery bad {:outcome code}))))))
    (is (= {"operationId" (str id)} (info (assoc recovery :outcome :resync))))
    (is (= "resync" (get-in (json/parse-string (:stdout (output/render {:outcome :resync}))) ["error" "code"])))
    (doseq [code [:missing :refused :unauthenticated :invalid :unexpected]]
      (is (nil? (info (assoc recovery :outcome code)))))))

(deftest ^{:stratum 0} preserve-null-optional-fields
  (let [page {"environments" [] "nextCursor" nil}
        result (output/render {:outcome :read :value page})]
    (is (zero? (:exit result)))
    (is (= page (get (json/parse-string (:stdout result)) "result")))
    (is (= 1 (:exit (output/render {:outcome :read :value nil}))))))
