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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.capsule-merge-test
  "`capsule-merge/merge-parents!` against a fake container: the commands it
   runs, in order, with what env, and the error each git outcome gives;
   and `bootstrap-workspace!` running it after the clone and git identity.
   The git output in the fakes is what git 2.54 prints in each case."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.descriptor :as descriptor]
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.capsule-git :as capsule-git]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.capsule-merge :as sut]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.container :as oci-ctr]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.git-credentials :as oci-git]
   [ai.miniforge.dag-executor.result :as result]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} sha [c] (apply str (repeat 40 c)))

(def ^{:stratum 0} ^:private octopus-conflict-output
  ;; git 2.54, octopus, a conflict on a head before the last: exit 2 and no
  ;; unmerged index entries.
  (str "Trying simple merge with p2\nSimple merge did not work, trying automatic merge.\n"
       "Auto-merging f\nERROR: content conflict in f\nfatal: merge program failed\n"
       "Automated merge did not work.\nShould not be doing an octopus.\n"
       "Merge with strategy octopus failed.\n"))

(defn- ^{:stratum 0} ok [exit stdout & [stderr]]
  (result/ok {:exit-code exit :stdout stdout :stderr (or stderr "")}))

(defn- ^{:stratum 0} run-merge
  "merge-parents! with env-config `config` in a fake container answering
   with `git`. Returns {:result :calls}, each call [cmd opts]."
  [config git]
  (let [calls (atom [])]
    (with-redefs [oci-ctr/exec-in-container (fn [_d _c cmd opts _started]
                                              (swap! calls conj [cmd opts])
                                              (git cmd))]
      {:result (sut/merge-parents! (descriptor/make-descriptor {}) "c1" "/workspace"
                                   (merge {:branch "task/p1"} config))
       :calls  @calls})))

(defn- ^{:stratum 0} merge-call [calls]
  (first (filter (fn [[cmd _]] (some #{"merge"} cmd)) calls)))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private p1 {:branch "task/p1" :commit-sha (sha "a")})

(def ^{:stratum 1} ^:private p2 {:branch "task/p2" :commit-sha (sha "b")})

(def ^{:stratum 1} ^:private p3 {:branch "task/p3" :commit-sha (sha "c")})

(defn- ^{:stratum 1} fake-git
  "A container whose HEAD is at `head` and whose remote-tracking refs are
   `remote`, by default where p1, p2 and p3 say; its merge gives `merge-result`
   and its ls-files `unmerged`. Its `git --version` gives `version`, and a
   rev-parse of a ref in `failed` gives that ref's result there."
  [& {:keys [head remote merge-result unmerged version failed]
      :or {head (:commit-sha p1)
           remote {"refs/remotes/origin/task/p2" (:commit-sha p2)
                   "refs/remotes/origin/task/p3" (:commit-sha p3)}
           merge-result (result/ok {:exit-code 0 :stdout "" :stderr ""})
           unmerged ""
           version (ok 0 "git version 2.54.0\n")
           failed {}}}]
  (fn [cmd]
    (cond
      (= ["git" "--version"] cmd) version

      (= "rev-parse" (second cmd))
      (let [ref (str/replace (last cmd) #"\^\{commit\}$" "")]
        (if-let [found (if (= "HEAD" ref) head (get remote ref))]
          (get failed ref (ok 0 (str found "\n")))
          (ok 1 "")))
      (some #{"merge"} cmd) merge-result
      (some #{"ls-files"} cmd) (ok 0 unmerged)
      :else (ok 127 "" "unexpected command"))))

(defn- ^{:stratum 1} bootstrap-fake
  "exec-in-container for a bootstrap: clone and config succeed, the
   lookup of the checked-out branch prints `default` (main unless given),
   the branch a clone with no --branch checks out, the workspace's
   `rev-parse HEAD` gives `head-after`, and the rest is `git`'s."
  [calls git head-after & {:keys [default] :or {default "main"}}]
  (fn [_d _c cmd _opts _started]
    (swap! calls conj cmd)
    (cond
      (some #{"clone" "config"} cmd) (ok 0 "")
      (some #{"for-each-ref"} cmd) (ok 0 (str default "\n"))
      (= ["rev-parse" "HEAD"] (take-last 2 cmd)) (ok 0 (str head-after "\n"))
      :else (git cmd))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-one-other-parent-is-merged-with-ort-by-commit
  (testing "given two parents → the second parent's commit is merged with
            ort, hooks off, in the workspace, with LC_ALL=C and no other
            env, and the message names each parent and its commit"
    (let [{:keys [result calls]} (run-merge {:workspace/merge-parents [p1 p2]
                                             :workspace/merge-message "Merge for task t"}
                                            (fake-git))
          [cmd] (merge-call calls)
          message (nth cmd (inc (.indexOf ^java.util.List cmd "-m")))]
      (is (= {:merged-parents [p1 p2]} (:data result)))
      (is (= ["git" "-c" "core.hooksPath=/dev/null" "merge" "-s" "ort"] (take 6 cmd)))
      (is (every? (set cmd) ["--no-edit" "--no-gpg-sign" "--no-verify" "--no-verify-signatures" "--no-ff"]))
      (is (= (:commit-sha p2) (last cmd)))
      (is (str/starts-with? message "Merge for task t\n"))
      (is (str/includes? message (str "Parent 1: task/p1 at " (:commit-sha p1))))
      (is (str/includes? message (str "Parent 2: task/p2 at " (:commit-sha p2))))
      (is (every? (fn [[_ o]] (and (= "/workspace" (:workdir o)) (= {"LC_ALL" "C"} (:env o)))) calls)
          "no credential reaches any command"))))

(deftest ^{:stratum 2} test-two-other-parents-are-merged-with-octopus
  (testing "given three parents → octopus merges both other commits"
    (let [{:keys [result calls]} (run-merge {:workspace/merge-parents [p1 p2 p3]} (fake-git))
          [cmd] (merge-call calls)]
      (is (result/ok? result))
      (is (= "octopus" (nth cmd 5)))
      (is (= [(:commit-sha p2) (:commit-sha p3)] (take-last 2 cmd))))))

(deftest ^{:stratum 2} test-no-parent-runs-nothing
  (testing "given no parents, nil or empty → ok nil, and no command runs"
    (doseq [parents [nil []]]
      (let [{:keys [result calls]} (run-merge {:workspace/merge-parents parents} (fake-git))]
        (is (= (result/ok nil) result))
        (is (empty? calls))))))

(deftest ^{:stratum 2} test-a-parent-list-it-cannot-use-is-refused
  (testing "given parents that are not a list, one parent, a branch with
            revision syntax, an option or a path trick, a commit that is not a
            full id, a parent that is not a map (a seq of keys and values
            included), or a first parent that is not the checked-out branch →
            each is refused before any command runs, and none throws"
    (doseq [parents (concat [:task 5 "task/p2" p2 #{p1 p2} [p1] [p2 p1] [p1 "task/p2"]
                             [p1 (list :branch "task/p2" :commit-sha (sha "b"))]
                             [p1 (list :branch "task/p2" :commit-sha)] [p1 (list p2)]]
                            (for [bad ["main~1" "task/p2^" "a:b" "-x" "a..b" "@{-1}" "a b" "/a" "a/" "a.lock" "" nil :task
                                       "HEAD" "@" ".hidden" "task/.hidden" "task.lock/child"]]
                              [p1 (assoc p2 :branch bad)])
                            (for [bad [nil "" "abc123" (str/upper-case (sha "b")) (subs (sha "b") 1) (str (sha "b") "\n")]]
                              [p1 (assoc p2 :commit-sha bad)]))]
      (let [{:keys [result calls]} (run-merge {:workspace/merge-parents parents} (fake-git))]
        (is (= :merge-parent-invalid (get-in result [:error :code])) (pr-str parents))
        (is (empty? calls) (pr-str parents))))))

(deftest ^{:stratum 2} test-a-parent-not-on-the-remote-is-unresolvable
  (testing "given a parent whose task never pushed → an error naming it,
            and nothing is merged"
    (let [{:keys [result calls]} (run-merge {:workspace/merge-parents [p1 p2 p3]}
                                            (fake-git :remote {"refs/remotes/origin/task/p2" (:commit-sha p2)}))]
      (is (= :merge-parent-unresolvable (get-in result [:error :code])))
      (is (= "task/p3" (get-in result [:error :data :merge/branch])))
      (is (str/includes? (get-in result [:error :message]) "task/p3"))
      (is (nil? (merge-call calls)) "nothing is merged"))))

(deftest ^{:stratum 2} test-a-parent-at-another-commit-is-stale
  (testing "given a parent whose ref is not at the commit its task pushed,
            as when its last push failed after an earlier one landed, or a
            checked-out first parent at another commit → an error naming
            the branch and both commits, and nothing is merged"
    (doseq [[git branch actual] [[(fake-git :remote {"refs/remotes/origin/task/p2" (sha "d")}) "task/p2" (sha "d")]
                                 [(fake-git :head (sha "e")) "task/p1" (sha "e")]]]
      (let [{:keys [result calls]} (run-merge {:workspace/merge-parents [p1 p2]} git)
            error (:error result)
            expected (:commit-sha (if (= "task/p1" branch) p1 p2))]
        (is (= :merge-parent-stale (:code error)) branch)
        (is (= {:merge/branch branch :merge/expected-sha expected :merge/actual-sha actual}
               (select-keys (:data error) [:merge/branch :merge/expected-sha :merge/actual-sha])))
        (is (every? #(str/includes? (:message error) %) [branch expected actual]))
        (is (nil? (merge-call calls)) "nothing is merged")))))

(deftest ^{:stratum 2} test-a-git-older-than-the-merge-s-floor-is-refused
  (testing "given a capsule git older than 2.33 → :merge-git-too-old naming
            its version, and no parent check or merge runs"
    (let [{:keys [result calls]} (run-merge {:workspace/merge-parents [p1 p2]}
                                            (fake-git :version (ok 0 "git version 2.32.7\n")))]
      (is (= :merge-git-too-old (get-in result [:error :code])))
      (is (= (messages/t :oci/merge-git-too-old {:version "git version 2.32.7" :floor "2.33"})
             (get-in result [:error :message])))
      (is (= [["git" "--version"]] (map first calls)))))
  (testing "given git 2.33, a newer one, or output it cannot parse → the merge runs"
    (doseq [v ["git version 2.33.0\n" "git version 3.0.1\n" "not a version\n"]]
      (let [{:keys [result calls]} (run-merge {:workspace/merge-parents [p1 p2]} (fake-git :version (ok 0 v)))]
        (is (result/ok? result) v)
        (is (merge-call calls) v)))))

(deftest ^{:stratum 2} test-a-check-that-does-not-run-is-not-a-missing-parent
  (testing "given a git --version, or a rev-parse of HEAD or of a parent, that
            fails as an exec into a stopped container does, or a rev-parse
            that exits 1 with stderr → :merge-parent-check-failed with the
            command, its exit and its stderr, credentials masked, and nothing
            is merged"
    (let [stopped   (ok 125 "" "Error: can only create exec sessions on running containers (x-access-token:s3cret@h)\n")
          not-commit (ok 1 "" "error: refs/remotes/origin/task/p2^{commit}: expected commit type\n")
          p2-ref    "refs/remotes/origin/task/p2"]
      (doseq [[git command exit] [[(fake-git :version stopped) ["git" "--version"] 125]
                                  [(fake-git :failed {"HEAD" stopped})
                                   ["git" "rev-parse" "--verify" "--quiet" "HEAD^{commit}"] 125]
                                  [(fake-git :failed {p2-ref stopped})
                                   ["git" "rev-parse" "--verify" "--quiet" (str p2-ref "^{commit}")] 125]
                                  [(fake-git :failed {p2-ref not-commit})
                                   ["git" "rev-parse" "--verify" "--quiet" (str p2-ref "^{commit}")] 1]]]
        (let [{:keys [result calls]} (run-merge {:workspace/merge-parents [p1 p2]} git)
              error  (:error result)
              stderr (get-in error [:data :git/stderr])]
          (is (= :merge-parent-check-failed (:code error)) (pr-str command))
          (is (= {:git/command command :git/exit exit} (select-keys (:data error) [:git/command :git/exit])))
          (is (= (messages/t :oci/merge-parent-check-failed {:command (str/join " " command) :exit exit})
                 (:message error)))
          (is (not (str/blank? stderr)))
          (is (not (str/includes? stderr "s3cret")))
          (is (nil? (merge-call calls)) "nothing is merged"))))))

(deftest ^{:stratum 2} test-each-git-failure-has-its-own-error
  (testing "given an ort conflict, an octopus conflict without unmerged
            entries, an octopus conflict on the last head, unrelated
            histories, or any other failure → its own error code, the
            conflict paths and the parents"
    (doseq [[parents merge unmerged code conflicts]
            [[[p1 p2] (ok 1 "CONFLICT (content): Merge conflict in f\n") "100644 x 1\tf\u0000100644 y 2\tf\u0000100644 z 3\tf\u0000"
              :merge-conflict ["f"]]
             [[p1 p2 p3] (ok 2 octopus-conflict-output) "" :merge-conflict ["f"]]
             [[p1 p2 p3] (ok 1 "Automatic merge failed\n") "100644 x 1\tg\u0000" :merge-conflict ["g"]]
             [[p1 p2] (ok 2 octopus-conflict-output) "" :merge-failed nil]
             [[p1 p2 p3] (ok 2 "Merge with strategy octopus failed.\n") "" :merge-failed nil]
             [[p1 p2] (ok 128 "" "fatal: refusing to merge unrelated histories\n") "" :merge-unrelated-histories nil]
             [[p1 p2] (ok 128 "" "fatal: unable to write new index file\n") "" :merge-failed nil]]]
      (let [{:keys [result]} (run-merge {:workspace/merge-parents parents}
                                        (fake-git :merge-result merge :unmerged unmerged))
            error (:error result)]
        (is (= code (:code error)) (pr-str [(map :branch parents) (get-in merge [:data :exit-code])]))
        (is (= conflicts (get-in error [:data :merge/conflicts])))
        (is (= parents (get-in error [:data :merge/parents])))))))

(deftest ^{:stratum 2} test-a-failed-merge-masks-credentials-in-its-output
  (testing "given a merge that fails as an exec into a stopped container
            does, its diagnostic naming a credential → :merge-failed, its
            output kept with the credential masked"
    (let [stopped (ok 125 "" "Error: can only create exec sessions on running containers (x-access-token:s3cret@h)\n")
          {:keys [result]} (run-merge {:workspace/merge-parents [p1 p2]} (fake-git :merge-result stopped))
          output (get-in result [:error :data :git/output])]
      (is (= :merge-failed (get-in result [:error :code])))
      (is (str/includes? output "x-access-token:***"))
      (is (not (str/includes? output "s3cret"))))))

(deftest ^{:stratum 2} test-bootstrap-merges-the-other-parents-after-the-git-identity
  (testing "given a repo-url and two parents → the clone fetches every
            branch, so each parent has a remote-tracking ref; the merge runs
            after the clone and both identity commands, so the merge commit
            has the workspace's own author; :base-sha is the merge commit"
    (let [calls (atom [])
          merge-sha (sha "f")]
      (with-redefs [oci-git/resolve-git-token   (fn [_url _opts] nil)
                    oci-ctr/container-git-count (fn [_ _ _] 0)
                    oci-ctr/exec-in-container   (bootstrap-fake calls (fake-git) merge-sha)]
        (let [r     (capsule-git/bootstrap-workspace! (descriptor/make-descriptor {}) "c1" "/workspace"
                                                      {:repo-url "https://github.com/o/r.git"
                                                       :branch "task/p1"
                                                       :workspace/merge-parents [p1 p2]})
              index (fn [pred] (first (keep-indexed (fn [i c] (when (pred c) i)) @calls)))
              clone (first (filter #(some #{"clone"} %) @calls))]
          (is (not-any? #(re-find #"^--(depth|single-branch|shallow-|filter)" %) clone)
              "a shallow or single-branch clone has no ref for the other parents")
          (is (= merge-sha (get-in r [:data :base-sha])))
          (is (= [p1 p2] (get-in r [:data :merged-parents])))
          (is (= "task/p1" (get-in r [:data :base-branch])))
          (is (< (index #(some #{"clone"} %))
                 (index #(= "user.email" (nth % 4 nil)))
                 (index #(= "user.name" (nth % 4 nil)))
                 (index #(some #{"merge"} %)))))))))

(deftest ^{:stratum 2} test-bootstrap-merges-into-its-default-branch
  (testing "given no :branch and a first parent on main, the clone's default
            → the merge takes main as the checked-out branch"
    (let [main {:branch "main" :commit-sha (sha "a")}]
      (with-redefs [oci-git/resolve-git-token   (fn [_url _opts] nil)
                    oci-ctr/container-git-count (fn [_ _ _] 0)
                    oci-ctr/exec-in-container   (bootstrap-fake (atom []) (fake-git) (sha "f"))]
        (let [r (capsule-git/bootstrap-workspace! (descriptor/make-descriptor {}) "c1" "/workspace"
                                                  {:repo-url "https://github.com/o/r.git"
                                                   :workspace/merge-parents [main p2]})]
          (is (= [main p2] (get-in r [:data :merged-parents])))
          (is (= "main" (get-in r [:data :base-branch]))))))))

(deftest ^{:stratum 2} test-a-bootstrap-naming-no-branch-merges-into-the-remote-s-default
  (let [develop {:branch "develop" :commit-sha (sha "a")}
        boot    (fn [calls parents]
                  (with-redefs [oci-git/resolve-git-token   (fn [_url _opts] nil)
                                oci-ctr/container-git-count (fn [_ _ _] 0)
                                oci-ctr/exec-in-container   (bootstrap-fake calls (fake-git) (sha "f")
                                                                            :default "develop")]
                    (capsule-git/bootstrap-workspace! (descriptor/make-descriptor {}) "c1" "/workspace"
                                                      {:repo-url "https://github.com/o/r.git"
                                                       :workspace/merge-parents parents})))]
    (testing "given no :branch, a remote whose default is develop, and develop
              as the first parent → the merge runs into develop, the
              :base-branch"
      (let [r (boot (atom []) [develop p2])]
        (is (= [develop p2] (get-in r [:data :merged-parents])) (pr-str r))
        (is (= "develop" (get-in r [:data :base-branch])))))
    (testing "given no :branch, a default of develop, and another first parent
              → :merge-parent-invalid naming develop as the checked-out
              branch, and no merge"
      (let [calls (atom [])
            r     (boot calls [p1 p2])]
        (is (= :merge-parent-invalid (get-in r [:error :code])))
        (is (= (messages/t :oci/merge-first-parent-mismatch {:first "task/p1" :branch "develop"})
               (get-in r [:error :message])))
        (is (not-any? #(some #{"merge"} %) @calls))))))

(deftest ^{:stratum 2} test-bootstrap-returns-the-merge-s-error
  (testing "given a merge that conflicts → the bootstrap's error is the
            conflict, with its paths"
    (with-redefs [oci-git/resolve-git-token   (fn [_url _opts] nil)
                  oci-ctr/container-git-count (fn [_ _ _] 0)
                  oci-ctr/exec-in-container   (bootstrap-fake (atom [])
                                                              (fake-git :merge-result (ok 1 "CONFLICT\n") :unmerged "100644 x 1\tf\u0000")
                                                              (sha "f"))]
      (let [r (capsule-git/bootstrap-workspace! (descriptor/make-descriptor {}) "c1" "/workspace"
                                                {:repo-url "https://github.com/o/r.git" :branch "task/p1"
                                                 :workspace/merge-parents [p1 p2]})]
        (is (= :merge-conflict (get-in r [:error :code])))
        (is (= ["f"] (get-in r [:error :data :merge/conflicts])))))))

(deftest ^{:stratum 2} test-parents-to-merge-with-no-repository-are-an-error
  (testing "given parents, or a value that is not a list of them, and no
            repo-url → an error with the value as given, not the no-op a
            workspace with nothing to clone gets, since there is no clone to
            merge into"
    (let [calls (atom [])]
      (with-redefs [oci-ctr/exec-in-container (fn [_d _c cmd _opts _started] (swap! calls conj cmd) (ok 0 ""))]
        (doseq [parents [[p1 p2] :task]]
          (let [r (capsule-git/bootstrap-workspace! (descriptor/make-descriptor {}) "c1" "/workspace"
                                                    {:workspace/merge-parents parents})]
            (is (= :merge-parents-without-repo (get-in r [:error :code])) (pr-str parents))
            (is (= parents (get-in r [:error :data :merge/parents])))))
        (is (empty? @calls))))))
