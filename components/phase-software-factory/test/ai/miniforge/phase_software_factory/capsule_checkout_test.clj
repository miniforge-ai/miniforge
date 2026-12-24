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
(ns ai.miniforge.phase-software-factory.capsule-checkout-test
  "A governed run's phases read implement's files from the capsule's
   checkout, which the agent edited, not the host worktree, which holds the
   base. A local shell in a temporary directory stands in for the capsule."
  (:require
   [ai.miniforge.agent.interface :as agent]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.phase.interface :as phase]
   [ai.miniforge.phase-software-factory.capsule-checkout :as sut]
   [ai.miniforge.phase-software-factory.explore :as explore]
   [ai.miniforge.phase-software-factory.implement :as implement]
   [ai.miniforge.phase-software-factory.implement-context :as impl-context]
   [ai.miniforge.phase-software-factory.release-state :as release-state]
   [ai.miniforge.phase-software-factory.review :as review]
   [ai.miniforge.phase-software-factory.review-task :as review-task]
   [ai.miniforge.phase-software-factory.verify :as verify]
   [babashka.fs :as fs]
   [clojure.java.io :as io]
   [clojure.java.shell :as shell]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} local-sh
  "An execute! stand-in that records each command in `calls` and runs it
   with `sh -c` in the opts' workdir, as the OCI and Kubernetes executors
   do in a capsule."
  [calls]
  (fn [_executor _env-id command {:keys [workdir]}]
    (swap! calls conj command)
    (let [{:keys [exit out err]} (shell/sh "sh" "-c" command :dir workdir)]
      {:ok? true :data {:exit-code exit :stdout out :stderr err}})))

(defn- ^{:stratum 0} write!
  "Write `files` ({path content}) under `dir`."
  [dir files]
  (doseq [[path content] files]
    (io/make-parents (io/file dir path))
    (spit (io/file dir path) content)))

(def ^{:stratum 0} implement-artifact
  "Implement's paths-only artifact: an edit and a created file."
  {:code/file-paths   ["src/a.clj" "src/new.clj"]
   :code/file-actions [:modify :create]})

(def ^{:stratum 0} capsule-files
  "The files as the capsule holds them."
  [{:path "src/a.clj" :content "edited" :action :modify}
   {:path "src/new.clj" :content "created" :action :create}])

(deftest ^{:stratum 0} test-governed-verify-runs-the-tests-in-the-capsule-checkout
  (let [opts (atom nil)
        ctx  {:execution/id             (random-uuid)
              :execution/mode           :governed
              :execution/execute-fn     (fn [_ _ _ o] (reset! opts o) {:ok? true :data {:exit-code 0 :stdout ""}})
              :execution/executor       :executor
              :execution/environment-id "env-1"
              :execution/worktree-path  "/host/worktree"
              :execution/capsule-workdir "/workspace"
              :execution/input          {:description "d" :title "t"}
              :execution/metrics        {:tokens 0 :duration-ms 0}
              :phase-config             {:phase :verify}}]
    (verify/enter-verify ctx)
    (is (= "/workspace" (:workdir @opts)))))

(defn- ^{:stratum 0} implement-task
  "`build-implement-task`'s task for `ctx`, a context pack built from a
   worktree recorded in `built`."
  [ctx built]
  (with-redefs [impl-context/build-context-pack (fn [wt _] (swap! built conj wt) {:repo-map-text "built"})]
    (:task (implement/build-implement-task ctx))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} with-checkouts
  "Call `f` with a host worktree holding the base and a capsule checkout
   holding the agent's edit and a file it created, with links into the
   checkout and out of it."
  [f]
  (let [host    (str (fs/create-temp-dir {:prefix "host-worktree-"}))
        capsule (str (fs/create-temp-dir {:prefix "capsule-checkout-"}))]
    (try
      (write! host {"src/a.clj" "base"})
      (write! capsule {"src/a.clj" "edited" "src/new.clj" "created"})
      (fs/create-sym-link (fs/path capsule "src/in.clj") (fs/path capsule "src/a.clj"))
      (fs/create-sym-link (fs/path capsule "src/out.clj") (fs/path host "src/a.clj"))
      (f host capsule)
      (finally
        (fs/delete-tree host)
        (fs/delete-tree capsule)))))

(defn- ^{:stratum 1} governed-ctx
  "A governed run's context, its capsule a local shell in `capsule`."
  [host capsule calls]
  {:execution/mode             :governed
   :execution/execute-fn       (local-sh calls)
   :execution/executor         :executor
   :execution/environment-id   "env-1"
   :execution/worktree-path    host
   :execution/capsule-workdir  capsule})

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-capsule-target-is-only-a-governed-run-with-an-executor
  (with-checkouts
    (fn [host capsule]
      (let [ctx (governed-ctx host capsule (atom []))]
        (is (= capsule (:workdir (sut/capsule-target ctx host))))
        (is (= host (:workdir (sut/capsule-target (assoc ctx :execution/capsule-workdir nil) host)))
            "the runner sets the key nil without a capsule checkout")
        (doseq [k [:execution/execute-fn :execution/executor :execution/environment-id]]
          (is (nil? (sut/capsule-target (dissoc ctx k) host)) (str k)))
        (is (nil? (sut/capsule-target (assoc ctx :execution/mode :local) host)))))))

(deftest ^{:stratum 2} test-files-are-read-from-the-capsule-checkout
  (with-checkouts
    (fn [host capsule]
      (let [calls   (atom [])
            target  (sut/capsule-target (governed-ctx host capsule calls) host)]
        (write! capsule {"src/a b$x'.clj" "odd name" "-n.clj" "dash"})
        (testing "given implement's paths → the capsule's content, the action kept, a deletion empty"
          (is (= (conj capsule-files {:path "gone.clj" :content "" :action :delete})
                 (sut/rehydrate-files target (conj (:code/file-paths implement-artifact) "gone.clj")
                                      (conj (:code/file-actions implement-artifact) :delete)))))
        (testing "given no actions → :modify; names the shell would split or read as an option → read whole"
          (is (= [{:path "src/a b$x'.clj" :content "odd name" :action :modify}
                  {:path "-n.clj" :content "dash" :action :modify}
                  {:path "src/in.clj" :content "edited" :action :modify}]
                 (sut/rehydrate-files target ["src/a b$x'.clj" "-n.clj" "src/in.clj"] nil))
              "a link inside the checkout is followed"))
        ;; Links whose target's name ends in a line break: cut short there,
        ;; as `$(...)` would cut it, the name is src/t, a link out of the
        ;; checkout, or src/t2, a regular sibling. Neither may be read.
        (write! capsule {"src/t\n" "inside" "src/t2\n" "forbidden" "src/t2" "sibling"})
        (fs/create-sym-link (fs/path capsule "src/e.clj") (fs/path "t2\n"))
        (fs/create-sym-link (fs/path capsule "src/x.clj") (fs/path capsule "src/t\n"))
        (fs/create-sym-link (fs/path capsule "src/t") (fs/path host "src/a.clj"))
        (is (zero? (:exit (shell/sh "mkfifo" (str capsule "/src/pipe.clj")))))
        (testing "given a file it cannot read → the anomaly names it, and no partial change is returned"
          (doseq [path ["missing.clj" "src" "src/out.clj" "src/x.clj" "src/e.clj"]]
            (let [result (sut/rehydrate-files target ["src/a.clj" path] nil)]
              (is (= [:unavailable [path]] [(:anomaly/type result) (get-in result [:anomaly/data :paths])])
                  (str path " (a link out of the checkout is not followed)")))))
        (testing "given a FIFO → not opened: its writer stays blocked"
          (let [writer (.start (ProcessBuilder. ["sh" "-c" "echo piped > \"$0\"" (str capsule "/src/pipe.clj")]))]
            (try
              (is (= ["src/pipe.clj"] (get-in (sut/rehydrate-files target ["src/pipe.clj"] nil) [:anomaly/data :paths])))
              (finally (.destroy writer)))))
        (testing "given a path that leaves the checkout, or none → refused, nothing run"
          (reset! calls [])
          (doseq [path ["/etc/hosts" "../x.clj" "src/../../x" "src/a.clj\n" "" nil :src/a.clj]]
            (is (anomaly/anomaly? (sut/rehydrate-files target [path] nil)) (pr-str path)))
          (is (empty? @calls)))
        (testing "given a read → in the capsule's checkout, with a deadline"
          (let [opts (atom nil)]
            (sut/read-file (assoc target :execute-fn (fn [_ _ _ o] (reset! opts o) {:ok? true :data {:exit-code 0}}))
                           "src/a.clj")
            (is (= capsule (:workdir @opts)))
            (is (pos-int? (:timeout-ms @opts)))))
        (testing "given an executor error, an exit 0 not :ok?, or a throw → the file is not read; an Error is rethrown"
          (is (nil? (sut/read-file (assoc target :execute-fn (constantly {:ok? false :error {:message "gone"}}))
                                   "src/a.clj")))
          (is (nil? (sut/read-file (assoc target :execute-fn (constantly {:ok? false :data {:exit-code 0 :stdout "x"}}))
                                   "src/a.clj")))
          (is (nil? (sut/read-file (assoc target :execute-fn (fn [& _] (throw (ex-info "gone" {}))))
                                   "src/a.clj")))
          (is (thrown? AssertionError
                       (sut/read-file (assoc target :execute-fn (fn [& _] (throw (AssertionError. "bug"))))
                                      "src/a.clj"))))
        (testing "given an interrupted read → left out, and the thread still interrupted"
          (let [read (sut/read-file (assoc target :execute-fn (fn [& _] (throw (InterruptedException. "cancelled"))))
                                    "src/a.clj")
                ;; Read (and clear) the flag before `is`, which clears a pending interrupt.
                interrupted? (Thread/interrupted)]
            (is (nil? read))
            (is interrupted? "the flag is set again")))))))

(deftest ^{:stratum 2} test-a-governed-release-reads-committed-files-from-the-capsule
  (with-checkouts
    (fn [host capsule]
      (let [ctx (assoc (governed-ctx host capsule (atom []))
                       :execution/phase-results {:implement {:result {:status :success}
                                                             :artifact implement-artifact}})
            files (fn [ctx] (->> (release-state/build-workflow-state ctx nil)
                                 :workflow/artifacts
                                 (mapcat (comp :code/files :artifact/content))))]
        (is (= capsule-files (files ctx)))
        (testing "and a host run reads the host worktree"
          (is (= [{:path "src/a.clj" :content "base" :action :modify}]
                 (files (dissoc ctx :execution/mode)))))
        (testing "given a recorded file the capsule cannot read → no release is built"
          (fs/delete (fs/path capsule "src/new.clj"))
          (is (= {:paths ["src/new.clj"]}
                 (try (files ctx) nil (catch clojure.lang.ExceptionInfo e (ex-data e))))))))))

(deftest ^{:stratum 2} test-a-governed-review-reads-the-implement-artifact-from-the-capsule
  (with-checkouts
    (fn [host capsule]
      (let [ctx (governed-ctx host capsule (atom []))
            resolve #(#'review-task/resolve-implement-artifact % ctx)]
        (testing "given implement's paths-only artifact → the capsule's files"
          (is (= capsule-files (:code/files (resolve {:artifact implement-artifact})))))
        (testing "and a governed run with no host worktree path still reads the capsule"
          (is (= capsule-files (:code/files (#'review-task/resolve-implement-artifact
                                             {:artifact implement-artifact}
                                             (dissoc ctx :execution/worktree-path))))))
        (testing "given no recorded paths and no files → a refusal, and nothing from the host worktree"
          (with-redefs [agent/collect-worktree-files (fn [& _] (throw (ex-info "host read" {})))
                        agent/collect-written-files  (fn [& _] (throw (ex-info "host read" {})))]
            (is (= :not-found (:anomaly/type (resolve {:status :completed}))))
            (doseq [carried [{:artifact {:code/files []}} {:result {:artifact {:code/files []}}}
                             {:code/files []} {:result {:output {:code/files []}}}]]
              (is (= :not-found (:anomaly/type (resolve carried)))
                  (str "an empty carried :code/files is no files: " (pr-str carried))))
            (is (= {:status :completed :code/files capsule-files}
                   (resolve {:result {:artifact {:status :completed :code/files capsule-files}}}))
                "content implement carried is still used")))
        (testing "given a recorded file the capsule cannot read → its anomaly"
          (is (= ["missing.clj"]
                 (get-in (resolve {:artifact {:code/file-paths ["src/a.clj" "missing.clj"]}})
                         [:anomaly/data :paths]))))))))

(deftest ^{:stratum 2} test-a-governed-review-does-not-run-the-reviewer-on-part-of-the-change
  (with-checkouts
    (fn [host capsule]
      (let [invoked (atom false)
            ctx     (assoc (governed-ctx host capsule (atom []))
                           :phase-config {:phase :review}
                           :execution/input {:description "d" :title "t"}
                           :execution/metrics {:tokens 0 :duration-ms 0}
                           :execution/phase-results
                           {:implement {:artifact {:code/file-paths ["src/a.clj" "missing.clj"]}}})
            result  (with-redefs [agent/invoke (fn [& _] (reset! invoked true) {:status :success})]
                      (get-in (review/enter-review ctx) [:phase :result]))]
        (is (false? @invoked))
        (is (false? (:success result)))
        (is (re-find #"missing\.clj" (get-in result [:error :message])))))))

(deftest ^{:stratum 2} test-files-in-scope-are-loaded-from-the-capsule-checkout
  (with-checkouts
    (fn [host capsule]
      (let [calls  (atom [])
            target (sut/capsule-target (governed-ctx host capsule calls) host)
            entry  (fn [path content] {:path path :content content :truncated? false :lines 1})]
        (write! capsule {"src/long.clj" "1\n2\n3"})
        (testing "given paths in and out of the checkout → only the capsule's files inside it, others left out"
          (is (= [(entry "src/a.clj" "edited") (entry "src/new.clj" "created")]
                 (sut/load-files-in-scope target ["src/a.clj" "missing.clj" "src/out.clj" "../x.clj"
                                                  "/etc/hosts" "src/new.clj"] {}))))
        (testing "given limits → at most :max-files paths read, each cut to :max-lines-per-file"
          (reset! calls [])
          (is (= [{:path "src/long.clj" :content "1\n2" :truncated? true :lines 2}]
                 (sut/load-files-in-scope target ["src/long.clj" "src/a.clj"] {:max-files 1 :max-lines-per-file 2})))
          (is (= 1 (count @calls))))))))

(deftest ^{:stratum 2} test-a-governed-explore-and-implement-load-files-in-scope-from-the-capsule
  (with-checkouts
    (fn [host capsule]
      (let [ctx      (assoc (governed-ctx host capsule (atom []))
                            :execution/input {:files-in-scope ["src/a.clj" "src/out.clj"] :worktree-path host})
            explored #(with-redefs [phase/enter-context (fn [& args] (last args))]
                        (mapv (juxt :path :content) (get-in (explore/enter-explore %) [:output :exploration/files])))
            existing #(mapv (juxt :path :content)
                            (#'impl-context/resolve-existing-files % {:existing-files [{:path "src/a.clj" :content "pack"}]}
                                                                   host ["src/a.clj" "src/out.clj"]))]
        (testing "given a governed run → the capsule's file; the input's host path, the pack and the link out unread"
          (is (= [["src/a.clj" "edited"]] (explored ctx)))
          (is (= [["src/a.clj" "edited"]] (existing ctx))))
        (testing "given more paths than the limits → explore reads its configured :max-files, implement the default 25"
          (let [calls (atom [])
                ctx   (assoc ctx :execution/execute-fn (local-sh calls))
                many  (mapv #(str "src/f" % ".clj") (range 30))]
            (with-redefs [phase/enter-context (fn [& args] (last args))]
              (explore/enter-explore (-> ctx
                                         (assoc-in [:execution/input :files-in-scope] many)
                                         (assoc :phase-config {:max-files 2 :max-lines-per-file 500}))))
            (is (= 2 (count @calls)))
            (reset! calls [])
            (#'impl-context/resolve-existing-files ctx nil host many)
            (is (= 25 (count @calls)))))
        (testing "and a host run reads the host worktree and the pack, as before"
          (is (= [["src/a.clj" "base"]] (explored (dissoc ctx :execution/mode))))
          (is (= [["src/a.clj" "pack"]] (existing (dissoc ctx :execution/mode)))))))))

(deftest ^{:stratum 2} test-a-governed-implement-task-carries-no-context-pack-of-the-host-worktree
  (with-checkouts
    (fn [host capsule]
      (let [ctx   (assoc (governed-ctx host capsule (atom []))
                         :execution/input {:description "d" :title "t" :context {:files-in-scope ["src/a.clj"]}}
                         :execution/pack-context {:repo-map-text "host map"})
            built (atom [])
            task  #(implement-task % built)]
        (testing "given a governed run → no repo map, neither the context's pack nor one built on the host"
          (is (nil? (:task/repo-map (task ctx))))
          (is (= [] @built)))
        (testing "given a host run → the context's pack, else one built from the host worktree, as before"
          (is (= "host map" (:task/repo-map (task (dissoc ctx :execution/mode)))))
          (is (= "built" (:task/repo-map (task (dissoc ctx :execution/mode :execution/pack-context)))))
          (is (= [host] @built)))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  :leave-this-here)
