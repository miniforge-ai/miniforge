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
(ns ai.miniforge.cli.scan-execute-test
  "Pins the order of `scan --execute`. The policy fixes run first, each
   committed on its own branch from origin/main, and the repo returns to
   the branch the scan started on. The linter fixes run after, so their
   edits stay on that branch uncommitted, as `--fix` leaves them, and never
   reach a policy PR.

   When `execute!` reports that the repo is not back where it started, the
   linter fixes are not run, so they never land on a rule's branch.

   `scan-cmd` runs on a throwaway repository with a bare origin. The policy
   scan, the linters and `gh` are stubbed; git runs with a HOME and global
   config under the temp root and no other variable."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.cli.main.commands.scan :as sut]
   [ai.miniforge.cli.main.commands.shared :as shared]
   [ai.miniforge.compliance-scanner.interface :as compliance-scanner]
   [ai.miniforge.connector-linter.interface :as linter]
   [clojure.java.shell :as shell]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]])
  (:import [java.io File]
           [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private target-file "src/sample.clj")

(def ^{:stratum 0} ^:private original-content
  "(ns sample)\n\n(defn timeout [m] (or (:timeout m) 5000))\n")

(def ^{:stratum 0} ^:private policy-fixed-content
  "(ns sample)\n\n(defn timeout [m] (get m :timeout 5000))\n")

(def ^{:stratum 0} ^:private linter-line
  "What the stubbed linter fix appends to `target-file`."
  ";; linted\n")

(defn- ^{:stratum 0} delete-tree!
  "Delete `f` and, when it is a real directory, everything under it. A
   symbolic link is deleted as a link, never entered."
  [^File f]
  (when (and (.isDirectory f) (not (Files/isSymbolicLink (.toPath f))))
    (doseq [child (.listFiles f)] (delete-tree! child)))
  (.delete f))

(defn- ^{:stratum 0} git!
  "Run git in `dir` with exactly `env`; throw on a non-zero exit."
  [env dir & args]
  (let [{:keys [exit err] :as result}
        (apply shell/sh "git" "-C" (str dir) (concat args [:env env]))]
    (when-not (zero? exit)
      (throw (ex-info "sandbox git command failed" {:args (vec args) :exit exit :err err})))
    result))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} call-with-repo
  "Call `f` with `{:env :origin :repo :standards}`: a throwaway repository
   on branch `work`, whose `main` holds `original-content` and a repo
   config naming Clojure, and is pushed to a bare origin, and a standards
   directory beside it holding one rule, since a scan with no rule refuses
   to run. Deleted afterwards."
  [f]
  (let [root   (str (Files/createTempDirectory "scan-execute" (make-array FileAttribute 0)))
        env    {"PATH"                (System/getenv "PATH")
                "HOME"                root
                "GIT_CONFIG_GLOBAL"   (str root "/.gitconfig")
                "GIT_CONFIG_NOSYSTEM" "1"}
        origin    (str root "/origin.git")
        repo      (str root "/repo")
        standards (str root "/standards")]
    (try
      (spit (get env "GIT_CONFIG_GLOBAL") "[user]\n\tname = Scan Test\n\temail = scan-test@example.invalid\n")
      (git! env root "init" "--quiet" "--bare" "-b" "main" origin)
      (git! env root "init" "--quiet" "-b" "main" repo)
      (.mkdirs (File. repo "src"))
      (.mkdirs (File. repo ".miniforge"))
      (spit (File. repo target-file) original-content)
      (spit (File. repo ".miniforge/config.edn") "{:repo/technologies #{:clojure}}\n")
      (.mkdirs (File. standards))
      (spit (File. standards "sample.mdc") "---\ndewey: \"210\"\n---\nSample rule")
      (git! env repo "add" ".")
      (git! env repo "commit" "--quiet" "-m" "seed")
      (git! env repo "remote" "add" "origin" origin)
      (git! env repo "push" "--quiet" "origin" "main")
      (git! env repo "switch" "--quiet" "-c" "work")
      (f {:env env :origin origin :repo repo :standards standards})
      (finally
        (delete-tree! (File. root))))))

(defn- ^{:stratum 1} scan!
  "Run `scan --execute` on `repo` with `standards`, git in `env`, with
   `execute` as `execute!`. The policy scan reports one auto-fixable violation in
   `target-file`, the linter fix appends `linter-line` to it, and `gh`
   prints a PR URL without running. Returns the PR count, the exit codes
   and, as `:out`, what the scan printed, errors included."
  [env repo standards execute]
  (let [sh    shell/sh
        prs   (atom 0)
        exits (atom [])
        found (compliance-scanner/->violation :std/clojure "210" "Sample rule" target-file 3
                                              "(or (:timeout m) 5000)" "(get m :timeout 5000)"
                                              true "Literal default")
        out   (with-out-str
                (binding [*err* *out*]
                  (with-redefs [shell/sh                    (fn [& args]
                                                                (case (first args)
                                                                  "git" (apply sh (concat args [:env env]))
                                                                  "gh"  (do (swap! prs inc)
                                                                            {:exit 0 :out "https://example.invalid/pull/1\n" :err ""})
                                                                  (apply sh args)))
                                compliance-scanner/scan     (fn [& _] {:violations [found] :files-scanned 1 :scan-duration-ms 0})
                                compliance-scanner/execute! execute
                                linter/run-all              (fn [& _] {:linter-results [] :violations []})
                                linter/run-fixes            (fn [& _]
                                                              (spit (File. (str repo) target-file) linter-line :append true)
                                                              {:fixed [{:tech :clojure :exit 0}]})
                                shared/exit!                (fn [code] (swap! exits conj code) nil)]
                    (sut/scan-cmd {:repo repo :standards standards :execute true}))))]
    {:prs @prs :exits @exits :out out}))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} scan-execute-runs-the-linter-fixes-after-the-policy-prs-test
  (call-with-repo
   (fn [{:keys [env origin repo standards]}]
     (let [result (scan! env repo standards compliance-scanner/execute!)]
       (testing "given a policy fix and a linter fix → the policy PR opens holding only the policy fix"
         (is (= {:prs 1 :exits []} (select-keys result [:prs :exits])))
         (is (= policy-fixed-content
                (:out (git! env origin "show" (str "fix/compliance-210-sample-rule:" target-file))))))
       (testing "given a policy fix and a linter fix → the repo is back on work, the linter edit uncommitted"
         (is (= "work" (str/trim (:out (git! env repo "rev-parse" "--abbrev-ref" "HEAD")))))
         (is (= (str original-content linter-line) (slurp (File. (str repo) target-file))))
         (is (= (str " M " target-file "\n") (:out (git! env repo "status" "--porcelain")))))))))

(deftest ^{:stratum 2} scan-execute-runs-no-linter-fix-off-the-start-branch-test
  (call-with-repo
   (fn [{:keys [env repo standards]}]
     (let [refused (anomaly/anomaly :fault "stranded on rule branch" {:file "." :reason :return-failed})
           result  (scan! env repo standards (fn [& _] {:prs [] :violations-fixed 0 :files-changed 0
                                                        :files-refused [refused]}))]
       (testing "given an execute! that could not return to the start branch → no linter fix runs"
         (is (= original-content (slurp (File. (str repo) target-file)))))
       (testing "given an execute! that could not return to the start branch → the scan exits 1"
         (is (= {:prs 0 :exits [1]} (select-keys result [:prs :exits]))))
       (testing "given an execute! that could not return to the start branch → its message prints once"
         (is (= 1 (count (re-seq #"stranded on rule branch" (:out result))))))))))
