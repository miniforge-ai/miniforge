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
(ns ai.miniforge.phase-software-factory.implement-context-source-test
  "Where implement takes its context pack from. A governed run reads its
   files from the capsule either way; the pack gives it the repository
   map. Its host worktree is a placeholder cut on the host, so implement
   builds the pack there only when both are clean at the same commit,
   uses it only when the capsule's bytes for its files are the blobs it
   was read from, and decides again on every entry. The capsule is a fake
   `:execution/execute-fn` that answers git and the capsule reader's
   `head -c` script, and the host worktree's git a stub of `host-git`; the
   integration test in projects/miniforge reads a real host repository and
   runs the reader's script."
  (:require
   [clojure.java.shell :as shell]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing use-fixtures]]
   [ai.miniforge.agent.interface :as agent]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.logging.interface :as log]
   [ai.miniforge.phase-software-factory.implement :as implement]
   [ai.miniforge.phase-software-factory.implement-context :as impl-context]
   [ai.miniforge.phase-software-factory.implement-probes-config :as probes-config]
   [ai.miniforge.phase.interface :as phase]
   [ai.miniforge.phase.loader :as loader]
   [ai.miniforge.release-executor.interface :as release-executor]
   [ai.miniforge.repo-index.interface :as repo-index]
   [ai.miniforge.response.interface :as response]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private host-sha
  "The commit the host placeholder is checked out at."
  (apply str (repeat 40 "b")))

(def ^{:stratum 0} ^:private task-a-sha
  "The commit of the parent task's branch the capsule was cloned at."
  (apply str (repeat 40 "a")))

(def ^{:stratum 0} ^:private blob-a
  "The id `git hash-object --no-filters` gives for src/a.clj's bytes."
  (apply str (repeat 40 "c")))

(def ^{:stratum 0} ^:private tree-sha
  "The tree of `host-sha`, as the host's git and repo-index read it."
  (apply str (repeat 40 "e")))

(def ^{:stratum 0} ^:private blob-changed
  "The id for other bytes at src/a.clj, as a capsule checkout filter leaves."
  (apply str (repeat 40 "d")))

(defn- ^{:stratum 0} status-at
  "`git status --porcelain=v2 --branch` output for a checkout at `head`
   whose changed entries are `entries`, a string, empty when clean."
  [head entries]
  (str "# branch.oid " head "\n# branch.head main" (when (seq entries) (str "\n" entries))))

(defn- ^{:stratum 0} host-git-at
  "A stub of `host-git` for a host worktree checked out at HEAD, whose
   status lists ENTRIES (`status-at`), clean by default, whose `ls-files
   -v` prints INDEX, and whose commits' tree is TREE, `tree-sha` by
   default. A nil HEAD, and any other command, is a git that fails."
  [head & {:keys [entries index tree]
           :or {entries "" index "H src/a.clj" tree tree-sha}}]
  (fn [_worktree-path _deadline-ms & args]
    (cond
      (some #{"ls-files"} args)      index
      (some #{"rev-parse"} args)     tree
      (some #{"status"} args)        (when head
                                       (str "# branch.oid " head "\n# branch.head main"
                                            (when (seq entries) (str "\n" entries))))
      :else                          nil)))

(defn- ^{:stratum 0} capsule
  "A fake capsule exec at commit `head`, whose status lists `entries`
   (`status-at`), whose `ls-files -v` would print `index`, and `blobs` the
   ids its files hash to, src/a.clj's by default. Its index probe prints
   what `impl-context/hidden-count-command` prints for that listing: the
   number of its entries the index hides. A nil `head` makes status fail,
   and a nil `blobs` hash-object. Records each command in `calls`. It
   answers as `dag-executor/execute!` does: an ok result with the exit
   code and output."
  [calls head entries & {:keys [blobs index] :or {blobs blob-a index "H src/a.clj"}}]
  (fn [_executor _env-id command _opts]
    (swap! calls conj command)
    (cond
      (str/includes? command "'ls-files'")
      {:ok? true :data {:exit-code 0 :stdout (str (count (re-seq #"(?m)^[a-zS] " index)) "\n")}}

      (str/includes? command "'status'")
      (if head
        {:ok? true :data {:exit-code 0 :stdout (str "# branch.oid " head "\n# branch.head main\n" entries)}}
        {:ok? true :data {:exit-code 128 :stdout ""}})

      (str/includes? command "'hash-object'")
      (if blobs
        {:ok? true :data {:exit-code 0 :stdout (str blobs "\n")}}
        {:ok? true :data {:exit-code 128 :stdout ""}})

      ;; The capsule reader: `gate/capsule-file-head`'s quoted `sh -c`
      ;; script, which reads the file with `head -c`.
      (str/includes? command "head -c")
      {:ok? true :data {:exit-code 0 :stdout "(ns a) ;; capsule"}}

      :else {:ok? true :data {:exit-code 1 :stdout ""}})))

(defn- ^{:stratum 0} governed-ctx
  [worktree-path execute-fn]
  {:execution/id (random-uuid)
   :execution/mode :governed
   :execution/environment-id "capsule-env"
   :execution/executor ::capsule
   :execution/execute-fn execute-fn
   :execution/capsule-workdir "/workspace"
   :execution/worktree-path worktree-path
   :execution/input {:description "Change a" :title "Change a" :intent "testing"
                     :context {:files-in-scope ["src/a.clj"]}}
   :execution/metrics {:tokens 0 :duration-ms 0}})

(deftest ^{:stratum 0} test-a-local-run-uses-its-worktree
  (testing "given no capsule → the worktree, which is the workspace, and no git runs"
    (with-redefs [impl-context/host-head (fn [_ _] (throw (ex-info "no host git expected" {})))]
      (is (= :worktree (impl-context/context-source {:execution/worktree-path "/w"} "/w"))))))

(deftest ^{:stratum 0} test-the-pack-s-files-include-its-search-results
  (testing "given a pack with files and search results → each file once, files first"
    (is (= ["src/a.clj" "src/b.clj"]
           (impl-context/pack-paths {:context-pack {:files [{:path "src/a.clj"}]
                                                    :search-results [{:path "src/b.clj"} {:path "src/a.clj"}]}})))))

(deftest ^{:stratum 0} test-a-listing-that-fails-mid-line-is-counted
  (testing "given the index probe's command, run by `sh -c` as the capsule runs it, over a
            listing that prints part of an `ls-files -v` line and exits 1 → a count above 0"
    (let [listing (str "sh -c " (agent/shell-quote "printf 'H src/pa'; exit 1"))]
      (is (= {:exit 0 :out "1"} (-> (shell/sh "sh" "-c" (impl-context/hidden-count-command listing))
                                    (select-keys [:exit :out])
                                    (update :out str/trim)))))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private host-pack
  "A context pack of src/a.clj, in the shape `context-pack/->pack-context`
   gives it."
  (let [file {:path "src/a.clj" :content "(ns a) ;; host"}]
    {:repo-index    {:files [{:path "src/a.clj" :blob-sha blob-a}] :tree-sha tree-sha}
     :repo-map-text "src/a.clj"
     :context-pack  {:files [file] :search-results [] :repo-map "src/a.clj"}
     :existing-files [file]}))

(defn- ^{:stratum 1} build-task
  "build-implement-task over `ctx` with the host worktree at `host` and
   its context pack faked as `pack`. Returns its result, whether the host
   pack was built, and the index options it was built with."
  [ctx host & {:keys [pack] :or {pack host-pack}}]
  (let [built (atom ::not-built)]
    ;; The guidance addendum parses the standards pack on every entry,
    ;; about 20 ms; these tests do not read it.
    (with-redefs [impl-context/host-git (host-git-at host)
                  phase/load-guidance-addendum (constantly nil)
                  impl-context/build-context-pack
                  (fn [_ _ index-opts]
                    (reset! built index-opts)
                    pack)]
      (assoc (implement/build-implement-task ctx)
             :host-pack-built? (not= ::not-built @built)
             :index-opts @built))))

(defn- ^{:stratum 1} source
  "context-source for a host worktree at `host` and the capsule `execute-fn`."
  [host execute-fn]
  (with-redefs [impl-context/host-git (host-git-at host)]
    (impl-context/context-source (governed-ctx "/host/worktree" execute-fn) "/host/worktree")))

(deftest ^{:stratum 1} test-implement-records-and-reports-its-context-source
  (let [logged (atom [])
        unbuilt-logged (atom [])
        enter (fn [ctx & {:keys [pack]}]
                (with-redefs [impl-context/host-git (host-git-at host-sha)
                              impl-context/build-context-pack (fn [_ _ _] pack)
                              phase/load-guidance-addendum (constantly nil)
                              agent/create-implementer (fn [_] {:type :mock-implementer})
                              agent/invoke (fn [_ _ _]
                                             (response/success {:code/files []} {:tokens 1 :duration-ms 1}))
                              agent/curate-implement-output (fn [{:keys [implementer-result]}]
                                                              (response/success (:output implementer-result)
                                                                                {:metrics (:metrics implementer-result)}))
                              log/warn (fn [_ _ event data]
                                         (case event
                                           :implement/context-from-capsule (swap! logged conj data)
                                           :implement/context-pack-unbuilt (swap! unbuilt-logged conj data)
                                           nil))]
                  ((:enter (phase/get-phase-interceptor {:phase :implement}))
                   (assoc ctx :phase-config {:phase :implement}))))
        first-entry (enter (governed-ctx "/host/worktree" (capsule (atom []) task-a-sha "")))]
    (testing "given a capsule source → it is carried for later attempts and travels with the result"
      (is (= :capsule (:execution/context-source first-entry)))
      (is (= :capsule (get-in first-entry [:phase :result :output :code/context-source]))))
    (testing "given the phase completing → its artifact, which replaces the result's output, carries the source"
      (let [left ((:leave (phase/get-phase-interceptor {:phase :implement})) first-entry)]
        (is (= :completed (get-in left [:phase :status])))
        (is (= :capsule (get-in left [:phase :artifact :code/context-source])))))
    (testing "given no repository map → one warning, from the catalog, and none on a later attempt"
      (is (= 1 (count @logged)))
      (is (= :no-common-commit (:implement/cause (first @logged))))
      (is (str/includes? (:message (first @logged)) "(no-common-commit)"))
      (enter (assoc (governed-ctx "/host/worktree" (capsule (atom []) task-a-sha ""))
                    :execution/context-source :capsule))
      (is (= 1 (count @logged)) "a later attempt reuses the decision without a second warning"))
    (testing "given a later pass recorded as the worktree, after the capsule moved
              past the host's commit → a second warning and the capsule recorded"
      (let [entry (enter (assoc (governed-ctx "/host/worktree" (capsule (atom []) task-a-sha ""))
                                :execution/context-source :worktree))]
        (is (= 2 (count @logged)))
        (is (= :capsule (:execution/context-source entry)))))
    (testing "given a local run whose pack cannot be built → a warning naming the cause, from the catalog, on
              each round, since each round builds the pack again"
      (let [unbuilt (with-redefs [repo-index/build-index (constantly nil)]
                      (impl-context/build-context-pack "/host/worktree" ["src/a.clj"] nil))
            local   (dissoc (governed-ctx "/host/worktree" (capsule (atom []) host-sha "")) :execution/mode)]
        (enter local :pack unbuilt)
        (is (= [{:message (:anomaly/message unbuilt) :implement/cause :scan-failed}] @unbuilt-logged))
        (is (str/includes? (:message (first @unbuilt-logged)) "(scan-failed)"))
        (enter local :pack unbuilt)
        (is (= 2 (count @unbuilt-logged)))
        (is (= 2 (count @logged)) "and no warning that the capsule is the source")))))

(deftest ^{:stratum 1} test-a-status-gives-its-commit-only-when-clean
  (testing "given a clean status → its commit"
    (is (= host-sha (impl-context/clean-commit (status-at host-sha "")))))
  (testing "given a changed entry, a repository with no commit, no branch.oid line, or no status → none"
    (doseq [status [(status-at host-sha "1 .M N... 100644 100644 100644 c c src/a.clj")
                    "# branch.oid (initial)\n# branch.head main" "# branch.head main" "" nil]]
      (is (nil? (impl-context/clean-commit status)) (pr-str status)))))

(deftest ^{:stratum 1} test-the-host-git-runs-without-the-hook-s-repository
  (let [seen (atom nil)]
    (with-redefs [release-executor/local-git-env (constantly {"PATH" "/usr/bin"})
                  release-executor/run-bounded (fn [args opts]
                                                 (reset! seen [args opts])
                                                 {:exit 0 :out (str (status-at host-sha "") "\n")})]
      (is (= host-sha (impl-context/host-head "/host/worktree" nil)))
      (testing "given a git hook's GIT_DIR in the environment → host git runs with
                `release-executor/local-git-env`, which drops it"
        (is (= {"PATH" "/usr/bin"} (:env (second @seen)))))
      (testing "given the worktree's shared config → fsmonitor off, so status starts no program it
                names, and the worktree's own files, whatever core.worktree names"
        (is (= ["git" "-C" "/host/worktree" "-c" "core.fsmonitor=false" "--work-tree=."] (take 6 (first @seen)))))
      (testing "given a replacement ref → --no-replace-objects, so status compares the commit's own
                tree, which repo-index lists"
        (is (= "--no-replace-objects" (nth (first @seen) 6))))
      (testing "given a config that hides a file mode or a submodule's commit → status
                lists both, and leaves untracked files out"
        (let [argv (vec (first @seen))]
          (is (some #{"status"} argv))
          (is (some #{["-c" "core.fileMode=true"]} (partition 2 1 argv)))
          (is (some #{"--ignore-submodules=none"} argv))
          (is (some #{"--untracked-files=no"} argv))
          (is (not-any? #{"--untracked-files=normal"} argv))))
      (testing "given core.symlinks=false, core.trustctime=false or core.checkStat=minimal →
                status forces each back, so a link kept as a file, or an edit that keeps a
                file's size and time, counts as a change"
        (let [pairs (set (partition 2 1 (first @seen)))]
          (doseq [option ["core.symlinks=true" "core.trustctime=true" "core.checkStat=default"]]
            (is (contains? pairs ["-c" option]) option))))
      (testing "given a status that refreshes the index → GIT_OPTIONAL_LOCKS=0, so it
                writes no index and runs no index hook"
        (is (= {"GIT_OPTIONAL_LOCKS" "0"} (:extra-env (second @seen)))))
      (testing "given the same → implement-probes.edn's host deadline"
        (is (= (:implement/host-git-timeout-ms probes-config/probes) (:timeout-ms (second @seen))))))))

(deftest ^{:stratum 1} test-the-host-is-probed-only-when-the-capsule-gives-a-commit
  (testing "given a capsule whose probe gives no commit → the capsule, and no host git runs"
    (let [host-calls (atom 0)]
      (with-redefs [impl-context/host-git (fn [& _] (swap! host-calls inc) nil)]
        (is (= :capsule (impl-context/context-source
                         (governed-ctx "/host/worktree" (capsule (atom []) nil "")) "/host/worktree")))
        (is (zero? @host-calls))))))

(deftest ^{:stratum 1} test-a-pack-that-cannot-be-built-is-an-anomaly-naming-its-cause
  (let [index   {:repo-root "/host/worktree" :files [] :tree-sha tree-sha :source :commit}
        build   (fn [build-index search-index]
                  (let [asked (atom nil)]
                    (with-redefs [repo-index/build-index        (fn [_ opts] (reset! asked opts) (build-index))
                                  repo-index/build-search-index (fn [_] (search-index))]
                      [(impl-context/build-context-pack "/host/worktree" ["src/a.clj"] {:source :commit}) @asked])))
        cause   #(get-in % [:anomaly/data :implement/cause])
        unread  #(anomaly/sub-anomaly :unavailable :anomalies.repo-index/search-commit-unreadable "unread" {})
        flag!   #(.interrupt (Thread/currentThread))
        ;; The result, or :interrupted, and the thread's flag, read before any `is` and then cleared.
        flagged (fn [build-index search-index]
                  (try
                    [(try+ (build build-index search-index) (catch InterruptedException _ :interrupted))
                     (.isInterrupted (Thread/currentThread))]
                    (finally (Thread/interrupted))))]
    (testing "given a search index that is an anomaly → no pack, and the cause
              :search-index-failed with catalog text"
      (let [[built asked] (build (constantly index) unread)]
        (is (= {:source :commit} asked))
        (is (anomaly/anomaly? built))
        (is (= :search-index-failed (cause built)))
        (is (str/includes? (:anomaly/message built) "(search-index-failed)"))))
    (testing "given a scan that gives no index → :scan-failed"
      (is (= :scan-failed (cause (first (build (constantly nil) unread))))))
    (testing "given a step that throws → :pack-build-failed"
      (is (= :pack-build-failed (cause (first (build #(throw (ex-info "scan failed" {})) unread))))))
    (testing "given a step that throws an Error → it propagates"
      (is (thrown? StackOverflowError (build #(throw (StackOverflowError.)) unread))))
    (testing "given a scan or a search index cancelled with the thread's flag set and no throw, as
              read-blobs! leaves it → the interrupt propagates and the flag stays set"
      (is (= [:interrupted true] (flagged #(do (flag!) nil) unread)) "the scan")
      (is (= [:interrupted true] (flagged (constantly index) #(do (flag!) (unread)))) "the search index"))
    (testing "given the flag clear and a scan that gives no index → still :scan-failed, and the flag clear"
      (let [[[built] flag?] (flagged (constantly nil) unread)]
        (is (= [:scan-failed false] [(cause built) flag?]))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-each-capsule-probe-takes-no-optional-lock-and-no-replacement
  (testing "given a governed run's probes → every capsule git runs with
            --no-optional-locks, so status writes no index and runs no index
            hook, --no-replace-objects, so it reads the objects the ids name,
            and --work-tree=., so status reads the checkout whatever core.worktree names"
    (let [calls (atom [])
          ctx   (governed-ctx "/host/worktree" (capsule calls host-sha ""))]
      (with-redefs [impl-context/host-git (host-git-at host-sha)]
        (is (= :worktree (impl-context/context-source ctx "/host/worktree")))
        (is (= [] (impl-context/pack-differences ctx "/host/worktree" host-pack))))
      (is (= 3 (count @calls)))
      (is (every? #(re-find #"^(\{ )?git '--no-optional-locks' '--no-replace-objects' '--work-tree=.' " %) @calls)
          (pr-str @calls))
      (testing "given the index probe → the listing is counted in the capsule, so one number comes back"
        (is (str/starts-with? (first @calls) "{ git "))
        (is (str/includes? (first @calls) " | LC_ALL=C grep -c ")))
      (testing "given the capsule's config → its status forces the host's options"
        (let [status (first (filter #(str/includes? % "'status'") @calls))]
          (doseq [option ["core.symlinks=true" "core.trustctime=true" "core.checkStat=default"]]
            (is (str/includes? status (str "'-c' '" option "'")) option)))))))

(deftest ^{:stratum 2} test-a-chained-task-reads-its-files-from-the-capsule
  (testing "given task B's placeholder at the host's commit and its capsule
            at task A's → no host pack, and B's files come from the capsule"
    (let [calls (atom [])
          ctx (governed-ctx "/host/worktree" (capsule calls task-a-sha ""))
          {:keys [task context-source host-pack-built?]} (build-task ctx host-sha)]
      (is (= :capsule context-source))
      (is (not host-pack-built?))
      (is (nil? (:task/repo-map task)))
      (is (some #(str/includes? % "head -c") @calls))
      (is (= ["(ns a) ;; capsule"] (map :content (:task/existing-files task)))))))

(deftest ^{:stratum 2} test-a-placeholder-at-the-capsule-s-commit-gives-the-host-pack
  (let [ctx (governed-ctx "/host/worktree" (capsule (atom []) host-sha ""))]
    (testing "given a placeholder at the clean capsule's commit → the worktree,
              since it holds what the capsule holds"
      (is (= :worktree (source host-sha (capsule (atom []) host-sha "")))))
    (testing "given the same → implement builds its context pack there, from the commit's blobs"
      (let [{:keys [task context-source host-pack-built? index-opts]} (build-task ctx host-sha)]
        (is (= :worktree context-source))
        (is host-pack-built?)
        (is (= {:source :commit} index-opts))
        (is (some? (:task/repo-map task)))))))

(deftest ^{:stratum 2} test-a-commit-either-side-cannot-read-is-not-equal
  (testing "given a host worktree git cannot read, as a placeholder with no base commit → the capsule"
    (is (= :capsule (source nil (capsule (atom []) host-sha "")))))
  (testing "given a capsule whose status fails → the capsule"
    (is (= :capsule (source host-sha (capsule (atom []) nil "")))))
  (testing "given a capsule with uncommitted changes, which holds more than its commit → the capsule"
    (is (= :capsule (source host-sha (capsule (atom []) host-sha "1 .M N... 100644 100644 100644 c c src/a.clj"))))
    (is (= :capsule (source host-sha (capsule (atom []) host-sha "? src/new.clj")))))
  (testing "given the capsule's status → its options list untracked files whatever its config sets"
    (let [calls (atom [])]
      (source host-sha (capsule calls host-sha ""))
      (is (some #(str/includes? % "'--untracked-files=normal'") @calls))))
  (testing "given a capsule exec that throws → the capsule"
    (is (= :capsule (source host-sha (fn [& _] (throw (ex-info "exec failed" {})))))))
  (testing "given a host worktree with a tracked file changed, which its map would
            count → the capsule"
    (with-redefs [impl-context/host-git (host-git-at host-sha :entries "1 .M N... 100644 100644 100644 c c src/b.clj")]
      (is (= :capsule (impl-context/context-source
                       (governed-ctx "/host/worktree" (capsule (atom []) host-sha "")) "/host/worktree"))))))

(deftest ^{:stratum 2} test-a-file-the-index-hides-counts-as-a-change
  (testing "given a capsule file marked skip-worktree or assume-unchanged, whose
            edits its status does not list → the capsule"
    (doseq [index ["S src/a.clj" "h src/a.clj"]]
      (is (= :capsule (source host-sha (capsule (atom []) host-sha "" :index index))) index)))
  (testing "given the same on the host, or a host index listing that fails → the capsule"
    (doseq [index ["S src/b.clj" nil]]
      (with-redefs [impl-context/host-git (host-git-at host-sha :index index)]
        (is (= :capsule (impl-context/context-source
                         (governed-ctx "/host/worktree" (capsule (atom []) host-sha "")) "/host/worktree"))
            (pr-str index))))))

(deftest ^{:stratum 2} test-a-capsule-git-probe-runs-within-its-configured-deadline
  (let [opts (atom [])
        exec (fn [_executor _env-id _command o]
               (swap! opts conj o)
               {:ok? true :data {:exit-code 124 :stdout ""} :timed-out? true})]
    (testing "given probes stopped at their deadline → the capsule, so implement goes on without a pack"
      (is (= :capsule (source host-sha exec))))
    (testing "given the same → each probe asked for implement-probes.edn's deadline"
      (is (seq @opts))
      (is (every? #(= (:implement/capsule-git-timeout-ms probes-config/probes) (:timeout-ms %)) @opts)))
    (testing "given a host git stopped at its deadline, as a stalled checkout filter is → no match"
      (with-redefs [release-executor/run-bounded (constantly {:exit 124 :out "" :timed-out? true})]
        (is (nil? (impl-context/host-head "/host/worktree" nil)))))
    (testing "given a host git that exits non-zero, whatever it printed → no commit"
      (with-redefs [release-executor/run-bounded (constantly {:exit 128 :out (status-at host-sha "")})]
        (is (nil? (impl-context/host-head "/host/worktree" nil)))))))

(deftest ^{:stratum 2} test-each-probe-s-deadline-is-cut-to-the-run-s
  (let [grace release-executor/drain-grace-ms
        run   (fn [deadline-ms]
                (let [timeouts (atom [])
                      exec     (capsule (atom []) host-sha "")
                      host     (host-git-at host-sha)
                      ctx      (assoc (governed-ctx "/host/worktree"
                                                    (fn [e i c o] (swap! timeouts conj [:capsule (:timeout-ms o)]) (exec e i c o)))
                                      :execution/time-limit {:deadline-ms deadline-ms})]
                  (with-redefs [release-executor/run-bounded
                                (fn [argv o]
                                  (swap! timeouts conj [:host (:timeout-ms o)])
                                  (if-let [out (apply host nil nil (drop 7 argv))] {:exit 0 :out out} {:exit 128 :out ""}))]
                    [(impl-context/context-source ctx "/host/worktree") @timeouts])))]
    (testing "given a run 5 s from its deadline after the drain grace → each probe, in the capsule and
              on the host, gets at most those 5 s"
      (let [[source timeouts] (run (+ (System/currentTimeMillis) grace 5000))]
        (is (= :worktree source))
        (is (= #{:capsule :host} (set (map first timeouts))))
        (is (every? #(< 4000 (second %) 5001) timeouts) (pr-str timeouts))))
    (testing "given a run with less time left than the drain grace → no probe starts, and the capsule"
      (is (= [:capsule []] (run (+ (System/currentTimeMillis) (quot grace 2))))))
    (testing "given a run past its deadline → the capsule, with no pack, and no capsule probe ran"
      (let [calls (atom [])
            ctx   (assoc (governed-ctx "/host/worktree" (capsule calls host-sha ""))
                         :execution/time-limit {:deadline-ms (- (System/currentTimeMillis) 1000)})
            {:keys [context-source host-pack-built?]} (build-task ctx host-sha)]
        (is (= [:capsule false] [context-source host-pack-built?]))
        (is (not-any? #(str/includes? % "'--no-optional-locks'") @calls) (pr-str @calls))))))

(deftest ^{:stratum 2} test-a-recorded-source-is-decided-again-on-every-entry
  (let [recorded #(assoc (governed-ctx "/host/worktree" %1) :execution/context-source %2)]
    (testing "given a recorded worktree source after an earlier pass committed in
              the capsule → the capsule, no pack"
      (let [{:keys [task context-source host-pack-built?]}
            (build-task (recorded (capsule (atom []) task-a-sha "") :worktree) host-sha)]
        (is (= :capsule context-source))
        (is (not host-pack-built?))
        (is (nil? (:task/repo-map task)))))
    (testing "given a recorded capsule source, from a probe that failed on an
              earlier pass, and both sides now clean at one commit → the host pack"
      (let [{:keys [task context-source host-pack-built?]}
            (build-task (recorded (capsule (atom []) host-sha "") :capsule) host-sha)]
        (is (= :worktree context-source))
        (is host-pack-built?)
        (is (some? (:task/repo-map task)))))
    (testing "given a recorded worktree source and the capsule clean at the host's
              commit with its file's bytes changed → the capsule, no pack"
      (let [{:keys [task context-source]}
            (build-task (recorded (capsule (atom []) host-sha "" :blobs blob-changed) :worktree) host-sha)]
        (is (= :capsule context-source))
        (is (nil? (:task/repo-map task)))))))

(deftest ^{:stratum 2} test-a-checkout-that-changes-while-the-pack-is-built-gives-no-pack
  (let [changed "1 .M N... 100644 100644 100644 c c src/a.clj"]
    (doseq [[label host-after capsule-after pack]
            [["the host moves to another commit" (host-git-at task-a-sha) (capsule (atom []) host-sha "") host-pack]
             ["a host file changes" (host-git-at host-sha :entries changed) (capsule (atom []) host-sha "") host-pack]
             ["the capsule moves to another commit" (host-git-at host-sha) (capsule (atom []) task-a-sha "") host-pack]
             ["the capsule's file changes" (host-git-at host-sha) (capsule (atom []) host-sha changed) host-pack]
             ["the scan reads another tree" (host-git-at host-sha) (capsule (atom []) host-sha "")
              (assoc-in host-pack [:repo-index :tree-sha] (apply str (repeat 40 "f")))]]]
      (testing (str "given both clean at one commit, and then " label " while the pack is built → the
                pack is built and not used")
        (let [built? (atom false)
              before (capsule (atom []) host-sha "")
              ctx    (governed-ctx "/host/worktree" (fn [& args] (apply (if @built? capsule-after before) args)))
              host   (host-git-at host-sha)]
          (with-redefs [impl-context/host-git            (fn [& args] (apply (if @built? host-after host) args))
                        phase/load-guidance-addendum     (constantly nil)
                        impl-context/build-context-pack  (fn [_ _ _] (reset! built? true) pack)]
            (let [{:keys [task context-source context-cause]} (implement/build-implement-task ctx)]
              (is @built?)
              (is (= [:capsule :checkout-changed] [context-source context-cause]))
              (is (nil? (:task/repo-map task))))))))))

(deftest ^{:stratum 2} test-a-pack-whose-files-differ-from-the-capsule-s-is-not-used
  (let [two-files (update-in host-pack [:context-pack :search-results] conj {:path "src/b.clj"})]
    (testing "given a placeholder at the capsule's commit and a capsule whose bytes
              for the pack's file are not the blob the pack was read from, as a
              capsule checkout filter leaves them → the pack is built but not used,
              and the warning names the file"
      (let [calls (atom [])
            ctx   (governed-ctx "/host/worktree" (capsule calls host-sha "" :blobs blob-changed))
            {:keys [task context-source host-pack-built? context-cause context-differences]} (build-task ctx host-sha)
            warning (impl-context/no-pack-warning context-cause context-differences)]
        (is host-pack-built?)
        (is (= [:capsule :files-differ ["src/a.clj"]] [context-source context-cause context-differences]))
        (is (nil? (:task/repo-map task)))
        (is (some #{"git '--no-optional-locks' '--no-replace-objects' '--work-tree=.' 'hash-object' '--no-filters' '--' 'src/a.clj'"}
                  @calls))
        (is (= {:implement/cause :files-differ :implement/differing-paths ["src/a.clj"] :implement/differing-count 1}
               (dissoc warning :message)))
        (is (str/includes? (:message warning) "\"src/a.clj\" (1 in all)"))))
    (testing "given capsule ids that are the blobs the pack's index lists → none
              differ, and no host git runs"
      (let [host-calls (atom 0)]
        (with-redefs [impl-context/host-git (fn [& _] (swap! host-calls inc) nil)]
          (is (= [] (impl-context/pack-differences (governed-ctx "/host/worktree" (capsule (atom []) host-sha ""))
                                                   "/host/worktree" host-pack)))
          (is (zero? @host-calls)))))
    (testing "given a pack file the index does not list → it differs"
      (is (= ["src/b.clj"] (impl-context/pack-differences
                            (governed-ctx "/host/worktree" (capsule (atom []) host-sha "" :blobs (str blob-a "\n" blob-a)))
                            "/host/worktree" two-files))))
    (testing "given a capsule that prints fewer ids than the pack has files → no answer"
      (is (nil? (impl-context/pack-differences (governed-ctx "/host/worktree" (capsule (atom []) host-sha ""))
                                               "/host/worktree" (assoc-in two-files [:repo-index :files 1]
                                                                          {:path "src/b.clj" :blob-sha blob-a})))))
    (testing "given a capsule whose hash-object fails → no answer, so the pack is
              not used, and the warning gives that cause"
      (let [{:keys [context-source context-cause context-differences]}
            (build-task (governed-ctx "/host/worktree" (capsule (atom []) host-sha "" :blobs nil)) host-sha)]
        (is (= [:capsule :capsule-hash-failed nil] [context-source context-cause context-differences]))
        (is (= {:implement/cause :capsule-hash-failed}
               (dissoc (impl-context/no-pack-warning context-cause context-differences) :message)))))
    (testing "given a pack that could not be built → the capsule, with the cause the anomaly names"
      (let [unbuilt (anomaly/sub-anomaly :unavailable :anomalies.phase/context-pack-unbuilt "unbuilt"
                                         {:implement/cause :search-index-failed})
            {:keys [task context-source context-cause]}
            (build-task (governed-ctx "/host/worktree" (capsule (atom []) host-sha "")) host-sha :pack unbuilt)]
        (is (= [:capsule :search-index-failed] [context-source context-cause]))
        (is (nil? (:task/repo-map task)))))
    (testing "given more differing files than a warning names → the first ten and the count"
      (let [paths   (mapv #(str "src/f" % ".clj") (range 12))
            warning (impl-context/no-pack-warning :files-differ paths)]
        (is (= [(subvec paths 0 10) 12]
               [(:implement/differing-paths warning) (:implement/differing-count warning)]))
        (is (str/includes? (:message warning) "\"src/f9.clj\" (12 in all)"))
        (is (not (str/includes? (:message warning) "src/f10.clj")))))))

(deftest ^{:stratum 2} test-a-run-the-capsule-reader-reads-as-local-uses-its-worktree
  (testing "given an execute-fn but no governed mode, a run whose files
            `capsule-checkout/capsule-target` reads from the host → the
            worktree, its pack used, and no git in the capsule"
    (let [calls (atom [])
          ctx   (dissoc (governed-ctx "/host/worktree" (capsule calls host-sha "")) :execution/mode)
          {:keys [task context-source host-pack-built? index-opts]} (build-task ctx host-sha)]
      (is (= :worktree context-source))
      (is host-pack-built?)
      (is (nil? index-opts) "a local pack is read from its worktree")
      (is (some? (:task/repo-map task)))
      (is (empty? @calls)))))

(deftest ^{:stratum 2} test-an-interrupt-or-an-error-from-git-propagates
  (let [interrupt  #(throw (ex-info "exec stopped" {} (InterruptedException. "run cancelled")))
        outcome    (fn [f] (let [o (try+ (f) :returned
                                         (catch InterruptedException _ :interrupted))]
                             ;; Read before any `is`, which clears the flag.
                             [o (Thread/interrupted)]))]
    (testing "given a capsule exec that throws an ex-info caused by an interrupt →
              the interrupt propagates, with the thread's flag set"
      (is (= [:interrupted true] (outcome #(source host-sha (fn [& _] (interrupt)))))))
    (testing "given a host git that throws an ex-info caused by an interrupt → the same"
      (is (= [:interrupted true]
             (outcome #(with-redefs [release-executor/run-bounded (fn [& _] (interrupt))]
                         (impl-context/host-head "/host/worktree" nil))))))
    (testing "given a host git that `run-bounded` ended at an interrupt, the
              thread's flag set → the interrupt propagates, not a failed probe"
      (is (= [:interrupted true]
             (outcome #(with-redefs [release-executor/run-bounded
                                     (fn [& _]
                                       (.interrupt (Thread/currentThread))
                                       {:exit release-executor/interrupted-exit-code :out "" :interrupted? true})]
                         (impl-context/host-head "/host/worktree" nil))))))
    (testing "given a host git `run-bounded` stopped at its deadline, the thread's
              flag set by an interrupt during its cleanup → the interrupt propagates"
      (is (= [:interrupted true]
             (outcome #(with-redefs [release-executor/run-bounded
                                     (fn [& _]
                                       (.interrupt (Thread/currentThread))
                                       {:exit 124 :out "" :timed-out? true})]
                         (impl-context/host-head "/host/worktree" nil))))))
    (testing "given a capsule exec that returns a result with the thread's interrupt
              flag set, as the command transport does → the interrupt propagates"
      (is (= [:interrupted true]
             (outcome #(source host-sha (fn [& _]
                                          (.interrupt (Thread/currentThread))
                                          {:ok? false :error {:message "interrupted"}}))))))
    (testing "given a capsule exec or a host git that throws an Error → it propagates"
      (is (thrown? StackOverflowError (source host-sha (fn [& _] (throw (StackOverflowError.))))))
      (is (thrown? StackOverflowError (with-redefs [release-executor/run-bounded
                                                    (fn [& _] (throw (StackOverflowError.)))]
                                        (impl-context/host-head "/host/worktree" nil)))))
    (testing "given a host git that throws an ordinary exception → none"
      (is (nil? (with-redefs [release-executor/run-bounded (fn [& _] (throw (ex-info "no git" {})))]
                  (impl-context/host-head "/host/worktree" nil)))))))

(use-fixtures :each
  (fn [f]
    (phase/reset-phase-loader!)
    (try
      (binding [loader/phase-loader-config-resource "config/phase/test-support-namespaces.edn"]
        (f))
      (finally
        (phase/reset-phase-loader!)))))
