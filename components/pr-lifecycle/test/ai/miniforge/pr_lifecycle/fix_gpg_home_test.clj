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
(ns ai.miniforge.pr-lifecycle.fix-gpg-home-test
  "Finding the gpg home from an environment, and refusing a home or a
   gpg configuration file the worktree or a git dir can change. No gpg
   runs: the rows build directories and links."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.fix-gpg-home :as sut]
   [ai.miniforge.pr-lifecycle.fix-helper-paths :as helper-paths]
   [babashka.fs :as fs]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-the-gpg-home-is-found-as-gpg-finds-it
  (testing "given GNUPGHOME, an empty or unset GNUPGHOME, a ~/ GNUPGHOME and a relative GNUPGHOME → GNUPGHOME, HOME/.gnupg, HOME joined, the relative path; given no GNUPGHOME and an empty or unset HOME, or a ~/ GNUPGHOME and no HOME → nil, whatever user.home says"
    (is (= "/g" (sut/home {"GNUPGHOME" "/g" "HOME" "/h"})))
    (is (= ["/h/.gnupg" "/h/.gnupg"] (map sut/home [{"GNUPGHOME" "" "HOME" "/h"} {"HOME" "/h"}])))
    (is (= "/h/g" (sut/home {"GNUPGHOME" "~/g" "HOME" "/h"})))
    (is (= "g" (sut/home {"GNUPGHOME" "g" "HOME" "/h"})))
    (is (= "/g" (sut/home {"GNUPGHOME" "/g"})))
    (is (= [nil nil nil] (map sut/home [{"HOME" ""} {} {"GNUPGHOME" "~/g"}])))))

(defn ^{:stratum 0} with-dirs
  "Call `f` with {:at :ctx}: `at` joins a name to a new temp dir holding
   wt (the worktree), gd (its git dir) and out, and `ctx` is the
   `fix-helper-paths/context` for wt and gd. The temp dir is deleted after."
  [f]
  (let [base (fs/create-temp-dir {:prefix "fix-gpg-home-"})
        at #(str (fs/path base %))]
    (try
      (doseq [d ["wt" "gd" "out/h"]] (fs/create-dirs (at d)))
      (f {:at at :ctx (helper-paths/context (at "wt") [(at "gd")] {"PATH" "/usr/bin"} "/usr/libexec" 40)})
      (finally (fs/delete-tree base)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-gpg-home-or-conf-file-the-worktree-can-change-is-refused
  (testing "given a home in the worktree, existing or not, HOME in the worktree, a relative home, a home linked into the worktree, and each conf file of a home outside, the legacy options file included, linked into the worktree or the git dir → refused, naming the path from the worktree and none of the file's content; given a home outside with plain conf files, a missing home outside, and a linked file that is no conf file → passes"
    (with-dirs
      (fn [{:keys [at ctx]}]
        (let [why #(let [r (sut/check ctx (at "wt") %)]
                     (if (dag/ok? r) :ok (get-in r [:error :data :path])))]
          (spit (at "wt/x") "s3cr3t")
          (fs/create-dirs (at "wt/.gh"))
          (fs/create-sym-link (at "out/linked") (at "wt/.gh"))
          (is (= [".gh" "missing" ".gnupg" "rel" "../out/linked"]
                 (map why [{"GNUPGHOME" (at "wt/.gh")} {"GNUPGHOME" (at "wt/missing")} {"HOME" (at "wt")}
                           {"GNUPGHOME" "rel"} {"GNUPGHOME" (at "out/linked")}])))
          (doseq [n ["common.conf" "gpg.conf" "gpgsm.conf" "gpg-agent.conf" "dirmngr.conf" "scdaemon.conf"
                     "keyboxd.conf" "tpm2daemon.conf" "gpg.conf-2.4" "common.conf-2" "GPG.CONF" "Common.Conf-2"
                     "options" "OPTIONS"]
                  target ["wt/x" "gd"]]
            (fs/create-sym-link (at (str "out/h/" n)) (at target))
            (is (= (str "../out/h/" n) (why {"GNUPGHOME" (at "out/h")})) (pr-str [n target]))
            (fs/delete (at (str "out/h/" n))))
          (spit (at "out/h/gpg.conf") "keyserver x\n")
          (fs/create-sym-link (at "out/h/pubring.kbx") (at "wt/x"))
          (is (= [:ok :ok] (map why [{"GNUPGHOME" (at "out/h")} {"GNUPGHOME" (at "out/none")}])))
          (is (= (at "out/h") (:data (sut/check ctx (at "wt") {"GNUPGHOME" (at "out/h")}))))
          (let [msg (get-in (sut/check ctx (at "wt") {"GNUPGHOME" (at "wt/.gh")}) [:error :message])]
            (is (str/includes? msg ".gh"))
            (is (not (str/includes? msg "s3cr3t")))))))))

(deftest ^{:stratum 1
           :doc "The :unlisted row asserts nothing when the process runs as root, which can list an execute-only directory; the :no-home row runs as any user."}
  test-a-gpg-home-the-check-cannot-know-or-list-is-refused
  (testing "given no GNUPGHOME and no HOME → refused as :no-home; given a home outside that this user cannot list (skipped when the process runs as root, which lists it) → refused as :unlisted, naming it"
    (with-dirs
      (fn [{:keys [at ctx]}]
        (let [problem #(get-in (sut/check ctx (at "wt") %) [:error :data (if %2 %2 :problem)])]
          (is (= :no-home (problem {} nil)))
          (fs/create-sym-link (at "out/h/gpg.conf-2") (at "wt/x"))
          (fs/set-posix-file-permissions (at "out/h") "--x------")
          (try
            (when-not (= "root" (System/getProperty "user.name"))
              (is (= [:unlisted "../out/h"] (map #(problem {"GNUPGHOME" (at "out/h")} %) [:problem :path]))))
            (finally (fs/set-posix-file-permissions (at "out/h") "rwx------"))))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
