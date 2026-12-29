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
(ns ai.miniforge.gate.checkout-below-top-integration-test
  "The gates that read a checkout, as registered, over a real repository
   whose checkout is one of its subdirectories, on the host and in a
   capsule: each is refused, naming the prefix, and none passes; over a
   directory in no repository, each denies as unfinished. The
   persist step's scan, `gate/outgoing-secrets`, stages the whole tree, so
   from such a checkout it finds a secret anywhere in the repository."
  (:require [ai.miniforge.gate.git-fixtures :refer [capsule-ctx head-of persist-attempt! temp-git-repo]]
            [ai.miniforge.gate.interface :as gate]
            [babashka.fs :as fs]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} gates
  "The gates whose checks read the checkout through `git-change/checked`."
  [:lint :format :stale-references :syntax :no-secrets])

(deftest ^{:stratum 0} test-the-persist-scan-from-a-checkout-below-the-top-reads-the-whole-tree
  (testing "given a checkout at src/ on the host or in a capsule, and a secret committed in src/, committed at the top, or in an untracked file at the top → secrets detected in the files to be staged, the file named from the top"
    (doseq [[label files untracked expected] [["committed in src/" {"src/creds.env" "DB_PASSWORD=opaqueVALUE123\n"} nil "src/creds.env"]
                                              ["committed at the top" {"deploy.env" "DB_PASSWORD=opaqueVALUE123\n"} nil "deploy.env"]
                                              ["untracked at the top" {} ["notes.env" "DB_PASSWORD=opaqueVALUE123\n"] "notes.env"]]
            place ["host" "capsule"]]
      (let [dir (temp-git-repo {"src/a.clj" "(ns a)\n" "README.md" "x\n"})
            base (head-of dir)
            sub (str dir "/src")
            ctx (assoc (if (= "capsule" place) (capsule-ctx sub) {:execution/worktree-path sub})
                       :execution/task-base-refs [base])]
        (try
          (when (seq files) (persist-attempt! dir files))
          (when-let [[path text] untracked] (spit (str dir "/" path) text))
          (let [{:keys [errors]} (gate/outgoing-secrets ctx)]
            (is (= [:secrets-detected] (mapv :type errors)) (str place ", " label))
            (is (= #{[expected 1]} (set (map (juxt :file :line) (:locations (first errors))))) (str place ", " label))
            (is (some (comp nil? :commit) (:locations (first errors))) (str place ", " label)))
          (finally (fs/delete-tree dir)))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-checkout-in-no-repository-denies-each-gate-as-unfinished
  (testing "given a local run whose worktree path is a directory in no repository → each gate denied as unfinished, by its own unfinished error"
    (let [dir (str (fs/create-temp-dir {:prefix "mf-no-repository-"}))]
      (try
        (spit (str dir "/a.clj") "(ns a)\n")
        (is (= (into {} (for [g gates] [g [false (keyword (str (name g) "-git-unfinished")) true]]))
               (into {} (for [g gates
                              :let [{:keys [passed? errors]} (gate/check-gate g {} {:execution/worktree-path dir})]]
                          [g [passed? (:type (first errors)) (string? (:check/unfinished (first errors)))]]))))
        (finally (fs/delete-tree dir))))))

(defn- ^{:stratum 1} refusals
  "{gate [error-type marked? names-prefix?]} for each of `gates` on CTX."
  [ctx]
  (into {} (for [g gates
                 :let [{:keys [passed? errors]} (gate/check-gate g {} ctx)
                       e (first errors)]]
             [g [passed? (:type e) (string? (:check/unfinished e)) (str/includes? (str (:message e)) "src/")]])))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-checkout-below-the-repository-top-is-refused-by-each-gate
  (let [dir (temp-git-repo {"src/a.clj" "(ns a)\n" "README.md" "x\n"})
        sub (str dir "/src")
        base (head-of dir)]
    (try
      (spit (str sub "/a.clj") "(ns a")
      (let [expected (zipmap gates (repeat [false :checkout-below-top true true]))]
        (testing "given a local run whose worktree path is the repository's src/ → each gate refused, marked unfinished, naming src/"
          (is (= expected (refusals {:execution/worktree-path sub :execution/task-base-refs [base]}))))
        (testing "given a governed run whose capsule checkout is src/ → each gate refused alike"
          (is (= expected (refusals (assoc (capsule-ctx sub) :execution/task-base-refs [base])))))
        (testing "given a governed run whose capsule checkout is the repository's top and whose host worktree path, which the stale-references gate reads, is src/ → that gate refused, marked unfinished, naming src/"
          (is (= [false :checkout-below-top true true]
                 (get (refusals (assoc (capsule-ctx dir) :execution/worktree-path sub :execution/task-base-refs [base]))
                      :stale-references))))
        (testing "given the repository's top as the checkout → the syntax gate reads the change and finds src/a.clj's error"
          (is (= [:syntax-error] (mapv :type (:errors (gate/check-gate :syntax {} {:execution/worktree-path dir
                                                                                   :execution/task-base-refs [base]})))))))
      (finally (fs/delete-tree dir)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
