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
(ns ai.miniforge.pr-lifecycle.fix-helpers-test
  "Reading `git config --list -z` output, the refusals a listing gives,
   and the refusal's message."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.bounded-git :as bounded-git]
   [ai.miniforge.pr-lifecycle.fix-helper-paths :as helper-paths]
   [ai.miniforge.pr-lifecycle.fix-helper-rules :as rules]
   [ai.miniforge.pr-lifecycle.fix-helpers :as sut]
   [ai.miniforge.release-executor.interface :as release]
   [babashka.fs :as fs]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} entry
  "A `parse-listing` entry: key `k` with value `v` in `scope`, from
   `origin`."
  [scope origin k v]
  {:scope scope :origin origin :key k :value v})

(defn- ^{:stratum 0} refusal
  "A `refusals` item: key `k` in `scope`, from `origin`, refused for
   `reason`."
  [k scope origin reason]
  {:key k :scope scope :origin origin :reason reason})

(deftest ^{:stratum 0} test-git-output-is-read-only-from-a-run-that-succeeds
  (testing "given a run that exits 0 → its stdout; given one that exits 1 or throws → nil"
    (doseq [[run expected] [[(constantly {:exit 0 :out "y" :err ""}) "y"]
                            [(constantly {:exit 1 :out "y" :err ""}) nil]
                            [(fn [& _] (throw (ex-info "no git" {}))) nil]]]
      (with-redefs [bounded-git/run run]
        (is (= expected (sut/git-out "/w" {} ["config" "--list"])))))))

(defn- ^{:stratum 0} ended-run
  "`bounded-git/run`'s result for a git that `outcome`, :interrupted? or
   :timed-out?, stopped, the thread's flag set when `flag?`."
  [outcome flag?]
  (when flag? (.interrupt (Thread/currentThread)))
  {:exit (if (= :interrupted? outcome) release/interrupted-exit-code 124) :out "" :err "" outcome true})

(deftest ^{:stratum 0} test-the-exec-path-keeps-each-character-but-the-newline
  (testing "given an exec path ending in a space that links into the worktree, beside the same path without the space outside it → refused; given the path without the space → accepted"
    (let [base (str (fs/create-temp-dir {:prefix "fix-helpers-exec-"}))
          at #(str base "/" %)
          roots (str (at "repo") "\n" (at "repo") "\n" (at "repo") "\n")
          listing "local\u0000file:.git/config\u0000filter.lfs.process\ngit-lfs filter-process\u0000"
          env {"PATH" (at "bin")}
          answers (fn [exec] (fn [_ _ args] (case (first args) "--exec-path" exec "rev-parse" roots "config" listing)))]
      (try
        (io/make-parents (io/file base "bin/git-lfs"))
        (spit (at "bin/git-lfs") "")
        (.setExecutable (io/file (at "bin/git-lfs")) true)
        (fs/create-dirs (at "repo/exec"))
        (fs/create-dirs (at "opt/exec"))
        (fs/create-sym-link (fs/path (at "opt/exec ")) (fs/path (at "repo/exec")))
        (with-redefs [sut/git-out (answers (str (at "opt/exec ") "\n"))]
          (is (= [:program-unresolved] (mapv :reason (get-in (sut/check (at "repo") env :local) [:error :data :refused])))))
        (with-redefs [sut/git-out (answers (str (at "opt/exec") "\n"))]
          (is (dag/ok? (sut/check (at "repo") env :local))))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 0} test-a-root-keeps-a-carriage-return-git-prints
  (testing "given a git dir whose path ends in a carriage return, beside the same path without it, and a PATH entry in the first → refused"
    (let [base (str (fs/create-temp-dir {:prefix "fix-helpers-cr-"}))
          at #(str base "/" %)
          roots (str (at "repo") "\n" (at "gd\r") "\n" (at "gd\r") "\n")
          listing "local\u0000file:.git/config\u0000filter.lfs.process\ngit-lfs filter-process\u0000"]
      (try
        (io/make-parents (io/file base "gd\r/bin/git-lfs"))
        (spit (at "gd\r/bin/git-lfs") "")
        (.setExecutable (io/file (at "gd\r/bin/git-lfs")) true)
        (fs/create-dirs (at "gd"))
        (fs/create-dirs (at "repo"))
        (fs/create-dirs (at "exec"))
        (with-redefs [sut/git-out (fn [_ _ args] (case (first args) "--exec-path" (str (at "exec") "\n") "rev-parse" roots "config" listing))]
          (is (= [:program-unresolved]
                 (mapv :reason (get-in (sut/check (at "repo") {"PATH" (at "gd\r/bin")} :local) [:error :data :refused])))))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 0} test-a-relative-worktree-path-is-judged-from-where-it-points
  (testing "given the worktree path . and an approved helper on a PATH outside it → accepted"
    (let [base (str (fs/create-temp-dir {:prefix "fix-helpers-relative-"}))
          at #(str base "/" %)
          roots (str (at "repo") "\n" (at "repo") "\n" (at "repo") "\n")
          listing "local\u0000file:.git/config\u0000filter.lfs.process\ngit-lfs filter-process\u0000"]
      (try
        (io/make-parents (io/file base "bin/git-lfs"))
        (spit (at "bin/git-lfs") "")
        (.setExecutable (io/file (at "bin/git-lfs")) true)
        (fs/create-dirs (at "repo"))
        (fs/create-dirs (at "exec"))
        (with-redefs [sut/git-out (fn [_ _ args]
                                    (case (first args) "--exec-path" (str (at "exec") "\n") "rev-parse" roots "config" listing))]
          (is (dag/ok? (sut/check "." {"PATH" (at "bin")} :local))))
        (finally (fs/delete-tree base))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-the-check-reads-git-and-judges-with-its-roots
  (testing "given git's answers, as git-out returns them: a PATH entry in a git dir the worktree's git names → refused; given it outside them → ok with the listing, its context and the exec path; given no exec path, roots not three, or no listing → unreadable"
    (let [base (str (fs/create-temp-dir {:prefix "fix-helpers-check-"}))
          at #(str base "/" %)
          answers (fn [exec roots listing]
                    (fn [_ _ args] (case (first args) "--exec-path" exec "rev-parse" roots "config" listing)))
          listing "local\u0000file:.git/config\u0000filter.lfs.process\ngit-lfs filter-process\u0000"
          env {"PATH" (at "gitdir/bin")}]
      (try
        (io/make-parents (io/file base "gitdir/bin/git-lfs"))
        (spit (at "gitdir/bin/git-lfs") "")
        (.setExecutable (io/file (at "gitdir/bin/git-lfs")) true)
        (fs/create-dirs (at "repo"))
        (fs/create-dirs (at "exec"))
        (with-redefs [sut/git-out (answers (str (at "exec") "\n") (str (at "repo") "\n" (at "gitdir") "\n" (at "gitdir") "\n") listing)]
          (is (= [:program-unresolved] (mapv :reason (get-in (sut/check (at "repo") env :local) [:error :data :refused])))))
        (with-redefs [sut/git-out (answers (str (at "exec") "\n") (str (at "repo") "\n" (at "repo") "\n" (at "repo") "\n") listing)]
          (let [{parsed :listing :keys [context exec-path]} (:data (sut/check (at "repo") env :local))]
            (is (= [(entry "local" "file:.git/config" "filter.lfs.process" "git-lfs filter-process")] parsed))
            (is (= [[(at "gitdir/bin")] (at "exec")] [(:path context) exec-path]))))
        (doseq [[exec roots out] [[nil (str (at "repo") "\n" (at "repo") "\n" (at "repo") "\n") listing]
                                  [(at "exec") (str (at "repo") "\n" (at "repo") "\n") listing]
                                  [(at "exec") (str (at "repo") "\n" (at "repo") "\n" (at "repo") "\n") nil]]]
          (with-redefs [sut/git-out (answers exec roots out)]
            (is (= :fix-helper-unreadable (get-in (sut/check (at "repo") env :local) [:error :code])) (pr-str [exec roots out]))))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 1} test-an-interrupt-of-a-git-read-is-rethrown-with-the-flag-set
  (testing "given git's run interrupted, with the flag set or not, past the deadline with the flag set, or an InterruptedException thrown as an ex-info's cause → check throws InterruptedException with the flag set; given an Error → rethrown"
    (doseq [run [(fn [& _] (ended-run :interrupted? true)) (fn [& _] (ended-run :interrupted? false))
                 (fn [& _] (ended-run :timed-out? true))
                 (fn [& _] (throw (ex-info "exec stopped" {} (InterruptedException. "cancelled"))))]]
      (let [[thrown flag] (with-redefs [bounded-git/run run]
                            [(try+ (sut/check "/w" {} :local) (catch InterruptedException e e)) (Thread/interrupted)])]
        (is (instance? InterruptedException thrown))
        (is (true? flag))))
    (with-redefs [bounded-git/run (fn [& _] (throw (AssertionError. "fatal")))]
      (is (thrown? AssertionError (sut/check "/w" {} :local))))))

(deftest ^{:stratum 1} test-a-listing-is-read-as-scope-origin-key-and-value
  (testing "given -z output with a value holding a newline, an empty value and a key without one → each entry; given nothing → none; given fields not in threes or not ended → nil"
    (is (= [(entry "local" "file:.git/config" "alias.l" "log\n--oneline")
            (entry "global" "file:/h/.gitconfig" "credential.helper" "")
            (entry "command" "command line:" "core.bare" nil)]
           (sut/parse-listing (str "local\u0000file:.git/config\u0000alias.l\nlog\n--oneline\u0000"
                                   "global\u0000file:/h/.gitconfig\u0000credential.helper\n\u0000"
                                   "command\u0000command line:\u0000core.bare\u0000"))))
    (is (= [] (sut/parse-listing "")))
    (doseq [bad ["local\u0000file:x\u0000" "local\u0000file:x\u0000a.b\nc" "local\u0000file:x\u0000a.b\nc\u0000local"]]
      (is (nil? (sut/parse-listing bad)) bad))))

(deftest ^{:stratum 1} test-a-listing-refuses-each-judged-value-the-allowlist-does-not-approve
  (testing "given judged keys with values the allowlist lacks, an exempt key and a key outside the registry → a refusal for each judged one, by key, scope, origin and reason, without its value, and a message naming them"
    (let [c (helper-paths/context "/nonexistent-worktree" [] {"PATH" "/nonexistent-bin"} "/nonexistent-exec" 40)
          listing [(entry "global" "file:/h/.gitconfig" "core.sshcommand" "ssh-x")
                   (entry "local" "file:.git/config" "filter.lfs.process" "git-lfs filter-process")
                   (entry "local" "file:.git/config" "alias.st" "status")
                   (entry "local" "file:.git/config" "user.name" "x")]
          refused (sut/refusals c rules/rules dag/command-config-keys listing)
          err (sut/refused-error "/w" "/x/git-core" refused)
          text (get-in err [:error :message])]
      (is (= [(refusal "core.sshcommand" "global" "file:/h/.gitconfig" :not-allowed)
              (refusal "filter.lfs.process" "local" "file:.git/config" :program-unresolved)]
             refused))
      (is (= [:fix-helper-refused refused] [(get-in err [:error :code]) (get-in err [:error :data :refused])]))
      (doseq [s ["/w" "core.sshcommand (global config, file:/h/.gitconfig)" "not on the helper allowlist"
                 "filter.lfs.process (local config, file:.git/config)" "its program is not found"]]
        (is (str/includes? text s) s))
      (is (not (str/includes? text "ssh-x")))))
  (testing "given a refused credential helper key whose URL holds a user and a token → named without them in the refusals and the message"
    (let [c (helper-paths/context "/nonexistent-worktree" [] {"PATH" "/nonexistent-bin"} "/nonexistent-exec" 40)
          refused (sut/refusals c rules/rules dag/command-config-keys
                                [(entry "local" "file:.git/config" "credential.https://u:SECRET-TOKEN@example.com.helper" "x")])
          err (sut/refused-error "/w" "/x/git-core" refused)]
      (is (= ["credential.https://example.com.helper"] (mapv :key refused)))
      (is (str/includes? (get-in err [:error :message]) "credential.https://example.com.helper (local config"))
      (is (not (str/includes? (pr-str err) "SECRET-TOKEN"))))))

(deftest ^{:stratum 1} test-a-command-git-lfs-runs-is-refused
  (testing (str "given a git-lfs extension's clean and smudge commands and a custom transfer agent's path and "
                "args, also with İ for i or ſ for s → each refused as not on the allowlist")
    (let [c (helper-paths/context "/nonexistent-worktree" [] {"PATH" "/nonexistent-bin"} "/nonexistent-exec" 40)
          ks ["lfs.extension.x.clean" "lfs.extension.x.smudge" "lfs.customtransfer.x.path" "lfs.customtransfer.x.args"
              "lfs.extens\u0130on.x.clean" "lfs.cu\u017Ftomtran\u017Ffer.x.path"]
          refused (sut/refusals c rules/rules dag/command-config-keys
                                (mapv #(entry "local" "file:.git/config" % "./run.sh") ks))]
      (is (= (mapv #(refusal % "local" "file:.git/config" :not-allowed) ks) refused)))))

(deftest ^{:stratum 1} test-a-value-one-reading-of-a-key-approves-is-refused-under-another
  (testing (str "given a key that the credential helper and custom transfer entries both match, and one that the "
                "alias and custom transfer entries match, each with a value the first reading approves or exempts "
                "→ both refused as not on the allowlist; the credential helper value under credential.helper → "
                "not refused")
    (let [c (helper-paths/context "/nonexistent-worktree" [] {"PATH" "/nonexistent-bin"} "/nonexistent-exec" 40)
          refused (sut/refusals c rules/rules dag/command-config-keys
                                [(entry "local" "file:.git/config" "credential.lfs.customtransfer.agent.path.helper" "")
                                 (entry "local" "file:.git/config" "alias.lfs.customtransfer.agent.path" "./run.sh")
                                 (entry "local" "file:.git/config" "credential.helper" "")])]
      (is (= [(refusal "credential.lfs.customtransfer.agent.path.helper" "local" "file:.git/config" :not-allowed)
              (refusal "alias.lfs.customtransfer.agent.path" "local" "file:.git/config" :not-allowed)]
             refused))))
  (testing (str "given a registry with a second regex for credential.x.helper, which concerns no git-lfs key → an "
                "empty helper there is refused, and with the shipped registry it is not")
    (let [c (helper-paths/context "/nonexistent-worktree" [] {"PATH" "/nonexistent-bin"} "/nonexistent-exec" 40)
          listing [(entry "local" "file:.git/config" "credential.x.helper" "")]]
      (is (= [(refusal "credential.x.helper" "local" "file:.git/config" :not-allowed)]
             (sut/refusals c rules/rules (conj dag/command-config-keys "credential\\.x\\.helper") listing)))
      (is (= [] (sut/refusals c rules/rules dag/command-config-keys listing))))))

(deftest ^{:stratum 1} test-a-program-found-at-a-path-the-check-does-not-accept-is-named
  (testing "given a judged value naming its program at a path with a space, where that program is found → a refusal naming the path, and a message saying it is found there"
    (let [base (str (fs/create-temp-dir {:prefix "mf-fix-helpers-path-"}))
          f (str (io/file base "bin x" "git-lfs"))]
      (try
        (fs/create-dirs (fs/path base "repo" ".git"))
        (io/make-parents f)
        (spit f "")
        (.setExecutable (io/file f) true)
        (let [c (helper-paths/context (str base "/repo") [(str base "/repo/.git")] {"PATH" (str base "/bin x")} base 40)
              refused (sut/refusals c rules/rules dag/command-config-keys
                                    [(entry "global" "file:/h/.gitconfig" "filter.lfs.process" (str f " filter-process"))])
              text (get-in (sut/refused-error "/w" "/x/git-core" refused) [:error :message])]
          (is (= [(assoc (refusal "filter.lfs.process" "global" "file:/h/.gitconfig" :program-path-not-literal) :path f)]
                 refused))
          (doseq [s [(str "is found, at " f) "a character the check does not accept"]]
            (is (str/includes? text s) s))
          (is (not (str/includes? text "is not found"))))
        (finally (fs/delete-tree base))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
