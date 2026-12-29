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
(ns ai.miniforge.release-executor.pr-redaction-test
  "PR title and body are redacted before gh publishes them, on the host
   (git.clj) and sandbox backends."
  (:require
   [ai.miniforge.redaction.interface :as redaction]
   [ai.miniforge.release-executor.git :as git]
   [ai.miniforge.release-executor.sandbox :as sandbox]
   [ai.miniforge.release-executor.sandbox.commands :as commands]
   [babashka.process :as process]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} fake-token
  "Shaped like a GitHub classic token; not a real credential. Built from
   parts so the source holds no token-shaped literal."
  (str "ghp" "_" "abcdefghijklmnopqrstuvwxyz0123456789"))

(defn- ^{:stratum 0} capture-host-gh
  "Call `f` with the host backend's gh process captured; returns each argv.
   gh and create-pr!'s git lookups start through shell/run-bounded, which
   uses process/process. git prints no branch here and is not returned, so
   create-pr! runs gh without --head."
  [f]
  (let [calls (atom [])
        reply (fn [out] (delay {:exit 0 :out out :err ""}))]
    (with-redefs [process/process (fn [_opts & args]
                                    (if (= "git" (first args))
                                      (reply "")
                                      (do (swap! calls conj (vec args))
                                          (reply "https://github.com/o/r/pull/7\n"))))]
      (f))
    @calls))

(defn- ^{:stratum 0} capture-sandbox-cmds
  "Call `f` with commands/exec! (which the sandbox operations call) captured;
   returns each gh argv. A git argv is create-pr!'s lookup of the head: it
   prints no branch and is not returned, so create-pr! runs gh without
   --head."
  [f]
  (let [cmds (atom [])]
    (with-redefs [commands/exec! (fn [_executor _env-id cmd & _]
                                   (if (= "git" (first cmd))
                                     {:success? true :output ""}
                                     (do (swap! cmds conj cmd)
                                         {:success? true :output "https://github.com/o/r/pull/7"})))]
      (f))
    @cmds))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} host-backend-redacts-pr-text-test
  (let [title (str "Fix push with " fake-token)
        body  (str "Pushed using " fake-token " as GH_TOKEN.")]
    (testing "git/create-pr! passes neither the title's nor the body's token to gh"
      (let [argv (first (capture-host-gh
                         #(git/create-pr! "/tmp/wt" {:title title :body body :base-branch "main"} "tok")))]
        (is (= ["gh" "pr" "create"] (subvec argv 0 3)))
        (is (not-any? #(str/includes? % fake-token) argv))
        (is (some #{(str "Fix push with " (redaction/marker))} argv))
        (is (some #{(str "Pushed using " (redaction/marker) " as GH_TOKEN.")} argv))))
    (testing "git/edit-pr-body! passes no token to gh"
      (let [argv (first (capture-host-gh #(git/edit-pr-body! "/tmp/wt" 7 body "tok" nil)))]
        (is (= ["gh" "pr" "edit" "7"] (subvec argv 0 4)))
        (is (not-any? #(str/includes? % fake-token) argv))
        (is (some #{(str "Pushed using " (redaction/marker) " as GH_TOKEN.")} argv))))))

(deftest ^{:stratum 1} sandbox-backend-redacts-pr-text-test
  (let [title (str "Fix push with " fake-token)
        body  (str "Pushed using " fake-token " as GH_TOKEN.")]
    (testing "sandbox/create-pr! puts no token in the gh command"
      (let [argv (first (capture-sandbox-cmds
                         #(sandbox/create-pr! :executor "env-1"
                                              {:title title :body body :base-branch "main"
                                               :repository "github.com/o/r"})))]
        (is (= ["gh" "pr" "create" "-R" "github.com/o/r"] (subvec argv 0 5)))
        (is (not-any? #(str/includes? % fake-token) argv))
        (is (some #{(str "Fix push with " (redaction/marker))} argv))
        (is (some #{(str "Pushed using " (redaction/marker) " as GH_TOKEN.")} argv))))
    (testing "sandbox/edit-pr-body! puts no token in the gh command"
      (let [argv (first (capture-sandbox-cmds #(sandbox/edit-pr-body! :executor "env-1" 7 body "github.com/o/r" {})))]
        (is (= ["gh" "pr" "edit" "-R" "github.com/o/r" "7"] (subvec argv 0 6)))
        (is (not-any? #(str/includes? % fake-token) argv))
        (is (some #{(str "Pushed using " (redaction/marker) " as GH_TOKEN.")} argv))))))
