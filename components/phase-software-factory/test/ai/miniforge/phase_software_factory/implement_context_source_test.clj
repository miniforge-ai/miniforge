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
   map, index and search. Its host worktree is a placeholder cut on the
   host, so implement builds the pack there only when both are clean at
   the same commit, uses it only when its files' bytes are the capsule's,
   and checks both again before reusing it on a later pass. The capsule is a fake `:execution/execute-fn`
   that answers git and the capsule reader's `head -c` script, and the
   host worktree's git a stub of `host-git`; the integration test in
   projects/miniforge reads a real host repository and runs the reader's
   script."
  (:require
   [clojure.java.shell :as shell]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing use-fixtures]]
   [ai.miniforge.agent.interface :as agent]
   [ai.miniforge.logging.interface :as log]
   [ai.miniforge.phase-software-factory.implement :as implement]
   [ai.miniforge.phase-software-factory.implement-context :as impl-context]
   [ai.miniforge.phase-software-factory.implement-probes-config :as probes-config]
   [ai.miniforge.phase.interface :as phase]
   [ai.miniforge.phase.loader :as loader]
   [ai.miniforge.release-executor.interface :as release-executor]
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

(def ^{:stratum 0} ^:private blob-changed
  "The id for other bytes at src/a.clj, as a host checkout filter leaves."
  (apply str (repeat 40 "d")))

(defn- ^{:stratum 0} host-git-at
  "A stub of `host-git` for a host worktree checked out at HEAD, whose pack
   files hash to BLOBS and whose porcelain status is STATUS, clean by
   default. A nil for any is a git that fails."
  [head blobs & {:keys [status] :or {status ""}}]
  (fn [_worktree-path & args]
    (case (first args)
      "rev-parse"   head
      "hash-object" blobs
      "status"      status
      nil)))

(defn- ^{:stratum 0} capsule
  "A fake capsule exec at commit `head`, with `status` its porcelain status
   and `blobs` the ids its files hash to, src/a.clj's by default. A nil
   `head` makes rev-parse fail, and a nil `blobs` hash-object. Records
   each command in `calls`. It answers as `dag-executor/execute!` does:
   an ok result with the exit code and output."
  [calls head status & {:keys [blobs] :or {blobs blob-a}}]
  (fn [_executor _env-id command _opts]
    (swap! calls conj command)
    (cond
      (= command "git rev-parse HEAD")
      (if head
        {:ok? true :data {:exit-code 0 :stdout (str head "\n")}}
        {:ok? true :data {:exit-code 128 :stdout ""}})

      (= command "git status --porcelain")
      {:ok? true :data {:exit-code 0 :stdout status}}

      (str/starts-with? command "git hash-object --no-filters -- ")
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

(def ^{:stratum 0} ^:private host-pack
  "A context pack of src/a.clj, in the shape `context-pack/->pack-context`
   gives it."
  (let [file {:path "src/a.clj" :content "(ns a) ;; host"}]
    {:repo-index    {:files [{:path "src/a.clj"}]}
     :repo-map-text "src/a.clj"
     :context-pack  {:files [file] :search-results [] :repo-map "src/a.clj"}
     :existing-files [file]}))

(defn- ^{:stratum 0} pack-fields
  "The host pack's fields in `task`: its context pack, repository map and
   index, each nil when absent."
  [task]
  ((juxt :task/context-pack :task/repo-map :task/repo-index) task))

(deftest ^{:stratum 0} test-a-local-run-uses-its-worktree
  (testing "given no capsule → the worktree, which is the workspace, and no git runs"
    (with-redefs [impl-context/host-head (fn [_] (throw (ex-info "no host git expected" {})))]
      (is (= :worktree (impl-context/context-source {:execution/worktree-path "/w"} "/w"))))))

(deftest ^{:stratum 0} test-the-pack-s-files-include-its-search-results
  (testing "given a pack with files and search results → each file once, files first"
    (is (= ["src/a.clj" "src/b.clj"]
           (impl-context/pack-paths {:context-pack {:files [{:path "src/a.clj"}]
                                                    :search-results [{:path "src/b.clj"} {:path "src/a.clj"}]}})))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} build-task
  "build-implement-task over `ctx` with the host worktree at `host`, its
   pack files hashing to `host-blobs` (src/a.clj's by default), and its
   context pack faked as `pack`. Returns its result and whether the host
   pack was built."
  [ctx host & {:keys [host-blobs pack] :or {host-blobs blob-a pack host-pack}}]
  (let [built? (atom false)]
    (with-redefs [impl-context/host-git (host-git-at host host-blobs)
                  impl-context/build-context-pack
                  (fn [_ _]
                    (reset! built? true)
                    pack)]
      (assoc (implement/build-implement-task ctx) :host-pack-built? @built?))))

(defn- ^{:stratum 1} source
  "context-source for a host worktree at `host` and the capsule `execute-fn`."
  [host execute-fn]
  (with-redefs [impl-context/host-git (host-git-at host nil)]
    (impl-context/context-source (governed-ctx "/host/worktree" execute-fn) "/host/worktree")))

(deftest ^{:stratum 1} test-implement-records-and-reports-its-context-source
  (let [logged (atom [])
        enter (fn [ctx]
                (with-redefs [impl-context/host-git (host-git-at host-sha nil)
                              agent/create-implementer (fn [_] {:type :mock-implementer})
                              agent/invoke (fn [_ _ _]
                                             (response/success {:code/files []} {:tokens 1 :duration-ms 1}))
                              agent/curate-implement-output (fn [{:keys [implementer-result]}]
                                                              (response/success (:output implementer-result)
                                                                                {:metrics (:metrics implementer-result)}))
                              log/warn (fn [_ _ event data]
                                         (when (= :implement/context-from-capsule event)
                                           (swap! logged conj data)))]
                  ((:enter (phase/get-phase-interceptor {:phase :implement}))
                   (assoc ctx :phase-config {:phase :implement}))))
        first-entry (enter (governed-ctx "/host/worktree" (capsule (atom []) task-a-sha "")))]
    (testing "given a capsule source → it is carried for later attempts and travels with the result"
      (is (= :capsule (:execution/context-source first-entry)))
      (is (= :capsule (get-in first-entry [:phase :result :output :code/context-source]))))
    (testing "given no repository index → one warning, from the catalog, and none on a later attempt"
      (is (= 1 (count @logged)))
      (is (not (str/blank? (:message (first @logged)))))
      (enter (assoc (governed-ctx "/host/worktree" (capsule (atom []) task-a-sha ""))
                    :execution/context-source :capsule))
      (is (= 1 (count @logged)) "a later attempt reuses the decision without a second warning"))
    (testing "given a later pass whose cached pack the capsule moved past → a second
              warning, the capsule recorded, and the pack dropped"
      (let [entry (enter (assoc (governed-ctx "/host/worktree" (capsule (atom []) task-a-sha ""))
                                :execution/context-source :worktree
                                :execution/pack-context host-pack))]
        (is (= 2 (count @logged)))
        (is (= :capsule (:execution/context-source entry)))
        (is (not (contains? entry :execution/pack-context)))))))

(deftest ^{:stratum 1} test-the-host-git-runs-without-the-hook-s-repository
  (testing "given a git hook's GIT_DIR in the environment → host git runs with
            `release-executor/local-git-env`, which drops it"
    (let [seen (atom nil)]
      (with-redefs [release-executor/local-git-env (constantly {"PATH" "/usr/bin"})
                    shell/sh (fn [& args]
                               (reset! seen args)
                               {:exit 0 :out (if (some #{"status"} args) "" (str host-sha "\n"))})]
        (is (= host-sha (impl-context/host-head "/host/worktree")))
        (is (= {"PATH" "/usr/bin"} (second (drop-while #(not= :env %) @seen))))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-chained-task-reads-its-files-from-the-capsule
  (testing "given task B's placeholder at the host's commit and its capsule
            at task A's → no host pack, and B's files come from the capsule"
    (let [calls (atom [])
          ctx (governed-ctx "/host/worktree" (capsule calls task-a-sha ""))
          {:keys [task context-source host-pack-built?]} (build-task ctx host-sha)]
      (is (= :capsule context-source))
      (is (not host-pack-built?))
      (is (= [nil nil nil] (pack-fields task)))
      (is (some #(str/includes? % "head -c") @calls))
      (is (= ["(ns a) ;; capsule"] (map :content (:task/existing-files task)))))))

(deftest ^{:stratum 2} test-a-placeholder-at-the-capsule-s-commit-gives-the-host-pack
  (let [ctx (governed-ctx "/host/worktree" (capsule (atom []) host-sha ""))]
    (testing "given a placeholder at the clean capsule's commit → the worktree,
              since it holds what the capsule holds"
      (is (= :worktree (source host-sha (capsule (atom []) host-sha "")))))
    (testing "given the same → implement builds its context pack there"
      (let [{:keys [task context-source host-pack-built?]} (build-task ctx host-sha)]
        (is (= :worktree context-source))
        (is host-pack-built?)
        (is (every? some? (pack-fields task)))))))

(deftest ^{:stratum 2} test-a-commit-either-side-cannot-read-is-not-equal
  (testing "given a host worktree git cannot read, as a placeholder with no base commit → the capsule"
    (is (= :capsule (source nil (capsule (atom []) host-sha "")))))
  (testing "given a capsule whose rev-parse fails → the capsule"
    (is (= :capsule (source host-sha (capsule (atom []) nil "")))))
  (testing "given a capsule with uncommitted changes, which holds more than its commit → the capsule"
    (is (= :capsule (source host-sha (capsule (atom []) host-sha " M src/a.clj\n")))))
  (testing "given a capsule exec that throws → the capsule"
    (is (= :capsule (source host-sha (fn [& _] (throw (ex-info "exec failed" {})))))))
  (testing "given a host worktree with a tracked file changed, which its map and
            index would count → the capsule"
    (with-redefs [impl-context/host-git (host-git-at host-sha nil :status " M src/b.clj")]
      (is (= :capsule (impl-context/context-source
                       (governed-ctx "/host/worktree" (capsule (atom []) host-sha "")) "/host/worktree"))))))

(deftest ^{:stratum 2} test-a-capsule-git-probe-runs-within-its-configured-deadline
  (let [opts (atom [])
        exec (fn [_executor _env-id _command o]
               (swap! opts conj o)
               {:ok? true :data {:exit-code 124 :stdout ""} :timed-out? true})]
    (testing "given probes stopped at their deadline → the capsule, so implement goes on without a pack"
      (is (= :capsule (source host-sha exec))))
    (testing "given the same → each probe asked for implement-probes.edn's deadline"
      (is (seq @opts))
      (is (every? #(= (:implement/capsule-git-timeout-ms probes-config/probes) (:timeout-ms %)) @opts)))))

(deftest ^{:stratum 2} test-a-governed-pack-is-checked-again-before-reuse
  (let [cached #(assoc (governed-ctx "/host/worktree" %)
                       :execution/pack-context host-pack
                       :execution/context-source :worktree)]
    (testing "given a cached pack, the capsule still clean at the host's commit
              with the same bytes → the pack, not rebuilt"
      (let [{:keys [task context-source host-pack-built?]}
            (build-task (cached (capsule (atom []) host-sha "")) host-sha)]
        (is (= :worktree context-source))
        (is (not host-pack-built?))
        (is (every? some? (pack-fields task)))))
    (testing "given a cached pack after an earlier pass committed in the capsule → the capsule, no pack"
      (let [{:keys [task context-source host-pack-built?]}
            (build-task (cached (capsule (atom []) task-a-sha "")) host-sha)]
        (is (= :capsule context-source))
        (is (not host-pack-built?))
        (is (= [nil nil nil] (pack-fields task)))))
    (testing "given a cached pack and the capsule clean at the host's commit with
              its file's bytes changed → the capsule, no pack"
      (let [{:keys [task context-source]}
            (build-task (cached (capsule (atom []) host-sha "" :blobs blob-changed)) host-sha)]
        (is (= :capsule context-source))
        (is (= [nil nil nil] (pack-fields task)))))))

(deftest ^{:stratum 2} test-a-pack-whose-files-differ-from-the-capsule-s-is-not-used
  (let [calls (atom [])
        ctx   (governed-ctx "/host/worktree" (capsule calls host-sha ""))]
    (testing "given a placeholder at the capsule's commit whose file's bytes
              differ, as a checkout filter or hook leaves them → the pack is
              built but not used, and the file comes from the capsule"
      (let [{:keys [task context-source host-pack-built?]} (build-task ctx host-sha :host-blobs blob-changed)]
        (is host-pack-built?)
        (is (= :capsule context-source))
        (is (= [nil nil nil] (pack-fields task)))
        (is (some #{"git hash-object --no-filters -- 'src/a.clj'"} @calls))))
    (testing "given a hash-object that fails on the host, in the capsule, or on
              both → no match, so the pack is not used"
      (doseq [[capsule-blobs host-blobs] [[blob-a nil] [nil blob-a] [nil nil]]]
        (with-redefs [impl-context/host-git (host-git-at host-sha host-blobs)]
          (is (false? (impl-context/pack-matches-capsule?
                       (governed-ctx "/host/worktree" (capsule (atom []) host-sha "" :blobs capsule-blobs))
                       "/host/worktree" host-pack))
              (pr-str [capsule-blobs host-blobs])))))
    (testing "given a pack that could not be built → the capsule, recorded as such"
      (let [{:keys [task context-source]} (build-task ctx host-sha :pack nil)]
        (is (= :capsule context-source))
        (is (= [nil nil nil] (pack-fields task)))))))

(deftest ^{:stratum 2} test-a-run-the-capsule-reader-reads-as-local-uses-its-worktree
  (testing "given an execute-fn but no governed mode, a run whose files
            `capsule-checkout/capsule-target` reads from the host → the
            worktree, its pack used, and no git in the capsule"
    (let [calls (atom [])
          ctx   (dissoc (governed-ctx "/host/worktree" (capsule calls host-sha "")) :execution/mode)
          {:keys [task context-source host-pack-built?]} (build-task ctx host-sha :host-blobs blob-changed)]
      (is (= :worktree context-source))
      (is host-pack-built?)
      (is (every? some? (pack-fields task)))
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
             (outcome #(with-redefs [shell/sh (fn [& _] (interrupt))]
                         (impl-context/host-head "/host/worktree"))))))
    (testing "given a capsule exec that returns a result with the thread's interrupt
              flag set, as the command transport does → the interrupt propagates"
      (is (= [:interrupted true]
             (outcome #(source host-sha (fn [& _]
                                          (.interrupt (Thread/currentThread))
                                          {:ok? false :error {:message "interrupted"}}))))))
    (testing "given a capsule exec or a host git that throws an Error → it propagates"
      (is (thrown? StackOverflowError (source host-sha (fn [& _] (throw (StackOverflowError.))))))
      (is (thrown? StackOverflowError (with-redefs [shell/sh (fn [& _] (throw (StackOverflowError.)))]
                                        (impl-context/host-head "/host/worktree")))))
    (testing "given a host git that throws an ordinary exception → none"
      (is (nil? (with-redefs [shell/sh (fn [& _] (throw (ex-info "no git" {})))]
                  (impl-context/host-head "/host/worktree")))))))

(use-fixtures :each
  (fn [f]
    (phase/reset-phase-loader!)
    (try
      (binding [loader/phase-loader-config-resource "config/phase/test-support-namespaces.edn"]
        (f))
      (finally
        (phase/reset-phase-loader!)))))
