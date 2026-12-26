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
(ns ai.miniforge.gate.policy-pack-partial-quote-integration-test
  "The verify policy gate on a judge finding whose quote stops inside a
   token, with a real repository: it is about the change when a line the
   change wrote holds that part, though the finding cites another form."
  (:require [ai.miniforge.gate.judge-fixtures :refer [check-change]]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private path
  "The source file every test changes."
  "src/demo/core.clj")

(defn- ^{:stratum 0} source
  "The file with LAST-CALL on line 10: `lookup` is on lines 3-5 and
   `remove-account` on lines 7-10."
  [last-call]
  (str "(ns demo.core)\n"
       "\n"
       "(defn lookup\n"
       "  [id]\n"
       "  (get-account id))\n"
       "\n"
       "(defn remove-account\n"
       "  [user id]\n"
       "  (check-quota! user)\n"
       "  " last-call ")\n"))

(def ^{:stratum 0} ^:private in-untouched-form
  "A line of `lookup`, which the change leaves alone."
  5)

(def ^{:stratum 0} ^:private on-untouched-line
  "The line of `remove-account` that calls `check-quota!`, which the change
   leaves alone."
  9)

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} check
  "The verify policy gate on a change to line 10, which calls
   `purge-files!` in place of `delete-account!`, with the judge citing LINE
   and quoting QUOTE, under FINDING-SCOPE, :edited-lines unless given."
  ([line quote] (check line quote :edited-lines))
  ([line quote finding-scope]
   (check-change path (source "(delete-account! id)") (source "(purge-files! id)")
                 {:line line :current quote} finding-scope)))

(deftest ^{:stratum 1} part-of-a-token-in-a-form-that-only-gained-a-label-warns-test
  (let [unlabelled "(ns demo.core)\n\n(defn lookup [id] (get-account id))\n\n(defn remove-account [id] (purge-files! id))\n"
        labelled   (str/replace unlabelled "defn remove" "defn ^{:stratum 0} remove")]
    (doseq [line          [3 5]
            finding-scope [:edited-lines :edited-forms]]
      (testing (str "given a one-line function that gained its label, quoted from line " line " under " finding-scope " → it warns")
        (is (:passed? (check-change path unlabelled labelled {:line line :current "(purge"} finding-scope)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} part-of-a-token-the-change-wrote-blocks-test
  (doseq [part ["(purge" "files! id)" "(check-quota! user)\n  (purge"]]
    (testing (str "given " (pr-str part) ", cited in a form the change left alone → the finding blocks")
      (is (not (:passed? (check in-untouched-form part)))))))

(deftest ^{:stratum 2} part-of-a-token-the-change-left-alone-test
  (testing "given a finding cited in a form the change left alone → it warns"
    (let [result (check in-untouched-form "(check-quo")]
      (is (:passed? result))
      (is (str/includes? (str (-> result :warnings first :message)) "Outside the forms this change edits"))))
  (testing "given :edited-forms, where every line of an edited form counts → it blocks"
    (is (not (:passed? (check in-untouched-form "(check-quo" :edited-forms)))))
  (testing "given a finding cited in the form the change edits → it blocks"
    (is (not (:passed? (check on-untouched-line "(check-quo"))))))

(deftest ^{:stratum 2} a-quote-the-file-does-not-hold-warns-outside-the-change-test
  (is (:passed? (check in-untouched-form "(purge-accounts!"))))
