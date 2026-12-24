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
(ns ai.miniforge.cli.main.commands.pr-respond-test
  "`pr respond` checks, before it checks anything out, that the PR's branch
   is in this repository: a fork's PR, or one gh cannot answer for, is
   refused, and a PR from this repository goes on to the checkout."
  (:require
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.cli.main.commands.pr :as pr]
   [ai.miniforge.cli.main.commands.shared :as shared]
   [ai.miniforge.cli.main.display :as display]
   [ai.miniforge.config.interface :as config-interface]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} respond
  "Run `pr respond` on PR 7 with gh answering `cross-repository` (the
   `gh pr view` result) and every other command failing. Returns
   {:calls [argv ...] :errors [text ...] :exits [code ...]}; the first exit
   ends the run."
  [cross-repository]
  (let [calls (atom []) errors (atom []) exits (atom [])]
    (with-redefs [pr/sh!                (fn [& argv]
                                          (swap! calls conj (vec argv))
                                          (if (some #{"isCrossRepository"} argv) cross-repository {:exit 1 :out ""}))
                  shared/exit!           (fn [code] (swap! exits conj code) (throw (ex-info "exit" {::exit code})))
                  display/print-error    #(swap! errors conj %)
                  display/print-info     (constantly nil)
                  config-interface/user-config-requires-governed? (constantly false)]
      (try (pr/pr-respond-cmd {:url "https://github.com/o/r/pull/7" :execution-mode :local})
           (catch clojure.lang.ExceptionInfo e
             (when-not (::exit (ex-data e)) (throw e)))))
    {:calls @calls :errors @errors :exits @exits}))

(defn- ^{:stratum 0} checked-out?
  [calls]
  (boolean (some #(= ["gh" "pr" "checkout" "7"] %) calls)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} a-fork-pr-is-refused-before-checkout-test
  (testing "a PR whose branch is in a fork is refused and nothing is checked out"
    (let [{:keys [calls errors exits]} (respond {:exit 0 :out "true\n"})]
      (is (not (checked-out? calls)))
      (is (= [1] exits))
      (is (str/includes? (first errors) "comes from a fork"))))
  (testing "when gh cannot tell, the PR is refused and nothing is checked out"
    (doseq [answer [{:exit 1 :out ""} {:exit 0 :out "null\n"}]]
      (let [{:keys [calls errors exits]} (respond answer)]
        (is (not (checked-out? calls)) (pr-str answer))
        (is (= [1] exits))
        (is (str/includes? (first errors) "could not tell")))))
  (testing "a PR from this repository goes on to the checkout"
    (let [{:keys [calls errors]} (respond {:exit 0 :out "false\n"})]
      (is (checked-out? calls))
      (is (not-any? #(str/includes? % "fork") errors)))))
