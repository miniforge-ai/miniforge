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
(ns ai.miniforge.release-executor.recorded-pr-base-test
  "A PR an earlier attempt recorded as opened is reused only when its base,
   read back with `gh pr view`, is the release's base
   (`pipeline/step-create-pr`, `git/pr-base!`, `sandbox/pr-base!`)."
  (:require
   [ai.miniforge.release-executor.effects :as effects]
   [ai.miniforge.release-executor.git :as git]
   [ai.miniforge.release-executor.pipeline :as pipeline]
   [ai.miniforge.release-executor.sandbox :as sandbox]
   [ai.miniforge.release-executor.sandbox.commands :as commands]
   [ai.miniforge.release-executor.shell :as shell]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private recorded
  "The PR the creation record names."
  "https://github.com/me/r/pull/7")

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private view-args
  "The `gh pr view` arguments after the repository `-R` gives, if any."
  ["--json" "baseRefName" "--jq" ".baseRefName" "--" recorded])

(defn- ^{:stratum 1} resumed
  "The PR step of a release of feat/x into BASE (none when nil), on the
   host unless SANDBOX?, whose lookup lists no PR and whose creation record
   names `recorded`, with each gh call answering REPLY, {:exit :out :err}:
   [the state, each gh argv]."
  [base reply sandbox?]
  (let [calls (atom [])]
    (with-redefs [git/find-pr!      (fn [& _] {:success? true :pr nil})
                  sandbox/find-pr!  (fn [& _] {:success? true :pr nil})
                  effects/transact! (fn [& _] {:outcome :done :ran? false
                                               :observed {:pr/number 7 :pr/url recorded}})
                  shell/run-bounded (fn [argv _] (swap! calls conj argv) reply)
                  commands/exec!    (fn [_ _ argv & _]
                                      (swap! calls conj argv)
                                      (if (zero? (:exit reply))
                                        {:success? true :output (str/trim (:out reply))}
                                        {:success? false :output "" :error (:err reply)}))]
      [(pipeline/step-create-pr (cond-> {:host-mode? (not sandbox?) :create-pr? true :worktree-path "/tmp/wt"
                                         :branch "feat/x" :base-branch base :release-meta {}
                                         :provenance {:origin "run-1"}
                                         :context {:effect-store-dir "/tmp/effects"}}
                                  (not sandbox?) (assoc :pr-repository "github.com/me/r")))
       @calls])))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-recorded-pr-is-reused-only-into-the-release-s-base
  (doseq [sandbox? [false true]
          :let [side     (if sandbox? "sandbox" "host")
                expected (into ["gh" "pr" "view"] (concat (when-not sandbox? ["-R" "github.com/me/r"]) view-args))
                main     {:exit 0 :out "main\n" :err ""}]]
    (testing (str side ": given the recorded PR's base read back as the release's base → it is reused, after one
                  gh pr view of that PR")
      (let [[state calls] (resumed "main" main sandbox?)]
        (is (= 7 (:pr-number state)))
        (is (:pr-reused? state))
        (is (= [expected] calls))))
    (testing (str side ": given a release into feat/parent whose recorded PR GitHub has since retargeted to main →
                  the release fails as :pr-unconfirmed naming both bases, and keeps no PR")
      (let [[state] (resumed "feat/parent" main sandbox?)
            message (get-in state [:failure :message])]
        (is (= :pr-unconfirmed (get-in state [:failure :type])))
        (is (str/includes? message "\"main\""))
        (is (str/includes? message "\"feat/parent\""))
        (is (nil? (:pr-number state)))))
    (testing (str side ": given gh failing to read the recorded PR's base → :pr-unconfirmed naming gh's error, and
                  no PR is kept")
      (let [[state] (resumed "main" {:exit 1 :out "" :err "HTTP 502"} sandbox?)]
        (is (= :pr-unconfirmed (get-in state [:failure :type])))
        (is (str/includes? (get-in state [:failure :message]) "HTTP 502"))
        (is (nil? (:pr-number state)))))
    (testing (str side ": given a release that names no base and a recorded PR into main → it is reused")
      (is (= 7 (:pr-number (first (resumed nil main sandbox?))))))))
