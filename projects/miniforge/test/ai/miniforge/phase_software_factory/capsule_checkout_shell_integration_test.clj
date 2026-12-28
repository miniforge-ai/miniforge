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
(ns ai.miniforge.phase-software-factory.capsule-checkout-shell-integration-test
  "A governed run's phases read implement's files from the capsule's
   checkout, which the agent edited, not the host worktree, which holds the
   base. A local shell in a temporary directory stands in for the capsule.
   Each test spawns a shell per file read, so it sits with the project's
   tests; `capsule_checkout_test` covers the same reader with its shell
   stubbed."
  (:require
   [ai.miniforge.agent.interface :as agent]
   [ai.miniforge.phase-software-factory.capsule-checkout :as sut]
   [ai.miniforge.phase-software-factory.capsule-reads-config :as capsule-reads]
   [ai.miniforge.phase-software-factory.release-state :as release-state]
   [ai.miniforge.phase-software-factory.release-worktree :as release-worktree]
   [ai.miniforge.phase-software-factory.review :as review]
   [ai.miniforge.phase-software-factory.review-task :as review-task]
   [ai.miniforge.release-executor.interface :as release-executor]
   [babashka.fs :as fs]
   [clojure.java.io :as io]
   [clojure.java.shell :as shell]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [slingshot.slingshot :refer [try+]]))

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

(deftest ^{:stratum 0} test-a-release-scan-reads-the-capsule-in-bytes-within-its-limits
  (let [dir  (str (fs/create-temp-dir {:prefix "release-scan-capsule-"}))
        bin  (str (fs/create-temp-dir {:prefix "failing-head-"}))
        raw  (byte-array [-1 -2 0 97])
        env  (release-executor/local-git-env)
        git  #(apply shell/sh "git" "-c" "user.name=t" "-c" "user.email=t@example.invalid"
                     "-c" "commit.gpgsign=false" (concat %& [:dir dir :env env]))
        ;; Runs each command with `sh -c` in the checkout, `prefix` first.
        exec (fn [prefix]
               (fn [_executor _env-id command {:keys [workdir]}]
                 (let [{:keys [exit out err]} (shell/sh "sh" "-c" (str prefix command) :dir workdir :env env)]
                   {:ok? true :data {:exit-code exit :stdout out :stderr err}})))
        scan #(#'release-worktree/git-dirty-files-capsule % :executor "env-1" dir)
        capsule {:execute-fn (exec "") :executor :executor :env-id "env-1" :workdir dir}]
    (try+
      (git "init" "-q")
      (git "commit" "-q" "--allow-empty" "-m" "base")
      (fs/write-bytes (fs/path dir "b.bin") raw)
      (spit (str bin "/head") "#!/bin/sh\nprintf ab\nexit 1\n")
      (fs/set-posix-file-permissions (str bin "/head") "rwx------")
      (with-redefs [capsule-reads/reads (assoc capsule-reads/reads :capsule/max-file-bytes 4)]
        (testing "given bytes that are not UTF-8, at a 4-byte cap → read whole through the real script"
          (is (= [{:path "b.bin" :content (String. raw "UTF-8") :action :create}] (scan (exec "")))))
        (testing "given a head that writes part of the file, then fails → the scan fails, not a shorter file"
          (is (= :release/git-status-failed
                 (get-in (scan (exec (str "PATH='" bin "':\"$PATH\"; "))) [:anomaly/data :type]))))
        (testing "given a committed file past the cap → the capsule's committed scan refuses it; the host's reads it"
          (let [ctx {:execution/environment-metadata {:base-sha (str/trim (:out (git "rev-parse" "HEAD")))}}]
            (spit (str dir "/big.clj") "abcde")
            (git "add" "-A")
            (git "commit" "-q" "-m" "work")
            (is (= {:limit :capsule/max-file-bytes :paths ["big.clj"] :max-bytes 4}
                   (:anomaly/data (release-worktree/committed-since-base ctx dir capsule))))
            (is (= ["b.bin" "big.clj"] (mapv :path (release-worktree/committed-since-base ctx dir nil)))))))
      (finally
        (fs/delete-tree dir)
        (fs/delete-tree bin)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} with-checkouts
  "Call `f` with a host worktree holding the base and a capsule checkout
   holding the agent's edit and a file it created, with links into the
   checkout and out of it."
  [f]
  (let [host    (str (fs/create-temp-dir {:prefix "host-worktree-"}))
        capsule (str (fs/create-temp-dir {:prefix "capsule-checkout-"}))]
    (try+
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

(deftest ^{:stratum 2} test-a-governed-change-is-read-whole-from-the-capsule-checkout
  (with-checkouts
    (fn [host capsule]
      (let [target (sut/capsule-target (governed-ctx host capsule (atom [])) host)]
        (write! capsule {"src/a b$x'.clj" "odd name" "-n.clj" "dash"})
        (testing "given implement's paths → the capsule's content, the action kept, a deletion empty"
          (is (= (conj capsule-files {:path "gone.clj" :content "" :action :delete})
                 (sut/rehydrate-files target (conj (:code/file-paths implement-artifact) "gone.clj")
                                      (conj (:code/file-actions implement-artifact) :delete)))))
        (testing "given names the shell would split or read as an option, and a link inside → read whole"
          (is (= ["odd name" "dash" "edited"]
                 (mapv :content (sut/rehydrate-files target ["src/a b$x'.clj" "-n.clj" "src/in.clj"] nil)))))
        (testing "given a link out of the checkout, or a missing file → refused, naming it"
          (doseq [path ["src/out.clj" "missing.clj"]]
            (is (= [:unavailable [path]]
                   ((juxt :anomaly/type (comp :paths :anomaly/data)) (sut/rehydrate-files target ["src/a.clj" path] nil))))))
        (testing "given a file over the cap → refused; one at the cap → read whole"
          (with-redefs [capsule-reads/reads (assoc capsule-reads/reads :capsule/max-file-bytes 6)]
            (is (= [:exhausted ["src/new.clj"]]
                   ((juxt :anomaly/type (comp :paths :anomaly/data)) (sut/rehydrate-files target ["src/new.clj"] nil))))
            (is (= ["edited"] (mapv :content (sut/rehydrate-files target ["src/a.clj"] nil))))))
        (testing "given bytes that are not UTF-8, at the cap → read whole, counted at their length"
          (let [raw (byte-array [-1 -2 0 97])]
            (fs/write-bytes (fs/path capsule "src/bin.dat") raw)
            (with-redefs [capsule-reads/reads (assoc capsule-reads/reads :capsule/max-file-bytes 4)]
              (is (= [(String. raw "UTF-8")] (mapv :content (sut/rehydrate-files target ["src/bin.dat"] nil)))))))))))

(deftest ^{:stratum 2} test-a-read-whose-head-fails-is-refused-not-taken-as-a-shorter-file
  (with-checkouts
    (fn [host capsule]
      (let [bin (str (fs/create-temp-dir {:prefix "failing-head-"}))]
        (try+
          (spit (str bin "/head") "#!/bin/sh\nprintf ed\nexit 1\n")
          (fs/set-posix-file-permissions (str bin "/head") "rwx------")
          (let [run    (local-sh (atom []))
                ;; `bin`'s head comes first on the PATH the capsule's script runs with.
                exec   (fn [executor env-id command opts]
                         (run executor env-id (str "PATH='" bin "':\"$PATH\"; " command) opts))
                target (sut/capsule-target (assoc (governed-ctx host capsule (atom [])) :execution/execute-fn exec) host)]
            (testing "given a head that writes part of the file, then fails → refused, naming the file"
              (is (= [:unavailable ["src/a.clj"]]
                     ((juxt :anomaly/type (comp :paths :anomaly/data)) (sut/rehydrate-files target ["src/a.clj"] nil))))))
          (finally (fs/delete-tree bin)))))))

(deftest ^{:stratum 2} test-a-governed-review-reads-the-implement-artifact-from-the-capsule
  (with-checkouts
    (fn [host capsule]
      (let [ctx              (governed-ctx host capsule (atom []))
            resolve-artifact #(#'review-task/resolve-implement-artifact % ctx)]
        (testing "given implement's paths-only artifact → the capsule's files"
          (is (= capsule-files (:code/files (resolve-artifact {:artifact implement-artifact})))))
        (testing "given a governed run with no host worktree path → the capsule's files still"
          (is (= capsule-files (:code/files (#'review-task/resolve-implement-artifact
                                             {:artifact implement-artifact}
                                             (dissoc ctx :execution/worktree-path))))))
        (testing "given no recorded paths and no files → a :not-found refusal, and nothing read from the host worktree"
          (with-redefs [agent/collect-worktree-files (fn [& _] (throw (ex-info "host read" {})))
                        agent/collect-written-files  (fn [& _] (throw (ex-info "host read" {})))]
            (is (= :not-found (:anomaly/type (resolve-artifact {:status :completed}))))
            (doseq [carried [{:artifact {:code/files []}} {:result {:artifact {:code/files []}}}
                             {:code/files []} {:result {:output {:code/files []}}}]]
              (is (= :not-found (:anomaly/type (resolve-artifact carried)))
                  (str "an empty carried :code/files is no files: " (pr-str carried))))
            (is (= {:status :completed :code/files capsule-files}
                   (resolve-artifact {:result {:artifact {:status :completed :code/files capsule-files}}}))
                "content implement carried is still used")))
        (testing "given a recorded file the capsule cannot read → its anomaly"
          (is (= ["missing.clj"]
                 (get-in (resolve-artifact {:artifact {:code/file-paths ["src/a.clj" "missing.clj"]}})
                         [:anomaly/data :paths]))))))))

(deftest ^{:stratum 2} test-a-governed-review-does-not-run-the-reviewer-on-part-of-the-change
  (with-checkouts
    (fn [host capsule]
      (doseq [[paths cap named] [[["src/a.clj" "missing.clj"] 16 #"missing\.clj"]
                                 [["src/a.clj" "src/new.clj"] 6 #"6 bytes.*src/new\.clj"]]]
        (let [invoked (atom false)
              ctx     (assoc (governed-ctx host capsule (atom []))
                             :phase-config {:phase :review}
                             :execution/input {:description "d" :title "t"}
                             :execution/metrics {:tokens 0 :duration-ms 0}
                             :execution/phase-results {:implement {:artifact {:code/file-paths paths}}})
              result  (with-redefs [capsule-reads/reads (assoc capsule-reads/reads :capsule/max-file-bytes cap)
                                    agent/invoke (fn [& _] (reset! invoked true) {:status :success})]
                        (get-in (review/enter-review ctx) [:phase :result]))]
          (testing (str "given " (pr-str paths) " under a " cap "-byte cap → refused; the reviewer not run")
            (is (false? @invoked))
            (is (false? (:success result)))
            (is (re-find named (get-in result [:error :message])))))))))

(deftest ^{:stratum 2} test-a-governed-release-reads-committed-files-from-the-capsule
  (with-checkouts
    (fn [host capsule]
      (let [ctx   (assoc (governed-ctx host capsule (atom []))
                         :execution/phase-results {:implement {:result {:status :success}
                                                               :artifact implement-artifact}})
            files (fn [ctx] (->> (release-state/build-workflow-state ctx nil)
                                 :workflow/artifacts
                                 (mapcat (comp :code/files :artifact/content))))]
        (testing "given a governed run → the capsule's files"
          (is (= capsule-files (files ctx))))
        (testing "given a host run → the host worktree's"
          (is (= [{:path "src/a.clj" :content "base" :action :modify}]
                 (files (dissoc ctx :execution/mode)))))
        (testing "given a file over the cap → no release is built"
          (is (= {:limit :capsule/max-file-bytes :paths ["src/new.clj"] :max-bytes 6}
                 (with-redefs [capsule-reads/reads (assoc capsule-reads/reads :capsule/max-file-bytes 6)]
                   (try+ (files ctx) nil (catch map? data data))))))
        (testing "given a recorded file the capsule cannot read → no release is built"
          (fs/delete (fs/path capsule "src/new.clj"))
          (is (= {:paths ["src/new.clj"]}
                 (try+ (files ctx) nil (catch map? data data)))))))))
