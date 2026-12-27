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
(ns ai.miniforge.agent.artifact-session-restore-test
  "Session cleanup puts the role files back, and the role links from
   before the session; it never writes or deletes through a link the
   session put on a role file's path, nor restores a moved worktree."
  (:require
   [ai.miniforge.agent.artifact-session :as session]
   [ai.miniforge.agent.artifact-session.readers :as readers]
   [babashka.fs :as fs]
   [clojure.java.shell :as shell]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} layout!
  "A temp dir holding a worktree `wt` and a directory `outside` with
   `outside/implement.edn`. Returns {:base :worktree :outside :outside-file}."
  []
  (let [base    (fs/create-temp-dir {:prefix "role-restore-"})
        outside (fs/create-dirs (fs/path base "outside"))
        file    (fs/path outside "implement.edn")]
    (spit (str file) "outside\n")
    {:base base :worktree (str (fs/create-dirs (fs/path base "wt"))) :outside outside :outside-file file}))

(def ^{:stratum 0} saved
  "The role file's bytes from before the session."
  (.getBytes "{:status :saved}\n"))

(deftest ^{:stratum 0} a-session-without-a-worktree-records-no-role-files-test
  (testing "no worktree: no role files recorded, so cleanup touches none in the process's working directory"
    (let [s (session/create-session!)]
      (try
        (is (nil? (:pre-session-role-bytes s)))
        (finally (session/cleanup-session! s))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} role-files-are-put-back-test
  (let [{:keys [base worktree]} (layout!)
        role (fn [r] (fs/path worktree ".miniforge" (str (name r) ".edn")))]
    (try
      (fs/create-dirs (fs/path worktree ".miniforge"))
      (spit (str (role :implement)) "rewritten\n")
      (spit (str (role :plan)) "created\n")
      (testing "a rewritten role file gets its bytes back, a created one is deleted"
        (is (= [] (readers/restore-role-files! worktree {:implement saved})))
        (is (= (String. ^bytes saved) (slurp (str (role :implement)))))
        (is (not (fs/exists? (role :plan))))
        (is (= ["implement.edn"] (mapv (comp str fs/file-name) (fs/list-dir (fs/path worktree ".miniforge"))))))
      (finally (fs/delete-tree base)))))

(deftest ^{:stratum 1} a-session-role-file-is-read-before-it-is-put-back-test
  (testing "a session that rewrites an earlier role file: run-session returns the new file, then cleanup puts the old bytes back"
    (let [{:keys [base worktree]} (layout!)
          f (fs/file worktree ".miniforge" "implement.edn")]
      (try
        (fs/create-dirs (fs/parent f))
        (spit f "{:status :old}\n")
        (let [result (session/with-session {:execution/worktree-path (str worktree)}
                       (fn [_] (spit f "{:status :new}\n") :done))]
          (is (= :new (get-in result [:worktree-artifacts :implement :status])))
          (is (= "{:status :old}\n" (slurp f))))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 1} a-linked-role-file-is-left-alone-test
  (testing "implement.edn replaced by a link to an outside file: nothing is written through it"
    (let [{:keys [base worktree outside-file]} (layout!)
          link (fs/path worktree ".miniforge" "implement.edn")]
      (try
        (fs/create-dirs (fs/parent link))
        (fs/create-sym-link link outside-file)
        (is (= [(str link)] (readers/restore-role-files! worktree {:implement saved})))
        (is (= "outside\n" (slurp (str outside-file))))
        (is (fs/sym-link? link))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 1} a-linked-role-directory-is-left-alone-test
  (testing ".miniforge replaced by a link to an outside directory: its file is neither deleted nor rewritten"
    (let [{:keys [base worktree outside outside-file]} (layout!)
          link (fs/path worktree ".miniforge")]
      (try
        (fs/create-sym-link link outside)
        (is (= [(str link)] (readers/restore-role-files! worktree {})))
        (is (= "outside\n" (slurp (str outside-file))))
        (is (= [(str link)] (readers/restore-role-files! worktree {:implement saved})))
        (is (= "outside\n" (slurp (str outside-file))))
        (is (= [(str link)] (readers/restore-role-files! worktree {:implement {:link (str link "/implement.edn") :target "x"}})))
        (is (= "outside\n" (slurp (str outside-file))) "a role file recorded as a link: nothing deleted or linked through")
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 1} a-restored-file-replaces-a-link-test
  (testing "the write replaces a link at the role file's path instead of writing through it"
    (let [{:keys [base worktree outside-file]} (layout!)
          link (fs/path worktree "implement.edn")]
      (try
        (fs/create-sym-link link outside-file)
        (readers/replace-file! link saved)
        (is (= "outside\n" (slurp (str outside-file))))
        (is (not (fs/sym-link? link)))
        (is (= (String. ^bytes saved) (slurp (str link))))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 1} a-committed-role-link-is-put-back-test
  (doseq [[linked to by] [[:file :outside :file] [:directory :outside :directory] [:file :outside :nothing]
                          [:file "../implement.edn" :file] [:file "../implement.edn" :link]]]
    (testing (str "role " (name linked) " linked to " to ", replaced by a " (name by) ": the same link back, unread, git clean")
      (let [{:keys [base worktree outside outside-file]} (layout!)
            link (cond-> (fs/path worktree ".miniforge") (= :file linked) (fs/path "implement.edn"))
            to (str (if (= :outside to) (if (= :file linked) outside-file outside) to))]
        (try
          (spit (str worktree "/implement.edn") "in repo\n")
          (fs/create-dirs (fs/parent link))
          (fs/create-sym-link link to)
          (is (zero? (:exit (shell/sh "sh" "-c" (str "git init -q && git -c core.excludesFile=/dev/null add -A"
                                                     " && git -c core.hooksPath=/dev/null -c commit.gpgsign=false"
                                                     " -c user.email=test@test -c user.name=test commit -qm base")
                                      :dir worktree))))
          (let [s (session/create-session! {:workdir worktree})]
            (is (= {:link (str link) :target to} (dissoc (:implement (:pre-session-role-bytes s)) :behind)))
            (fs/delete link)
            (case by
              :link (fs/create-sym-link link "../session.edn")
              :nothing (fs/delete-tree (fs/path worktree ".miniforge"))
              (spit (str (fs/create-dirs (fs/path worktree ".miniforge")) "/implement.edn") "session\n"))
            (session/cleanup-session! s))
          (is (= to (str (fs/read-link link))))
          (is (= ["outside\n" "in repo\n"] (map #(slurp (str %)) [outside-file (fs/path worktree "implement.edn")])))
          (is (= [0 ""] ((juxt :exit :out) (shell/sh "git" "-c" "core.excludesFile=/dev/null" "status" "--porcelain"
                                                     :dir worktree))))
          (finally (fs/delete-tree base)))))))

(deftest ^{:stratum 1} an-unreadable-role-file-is-left-alone-test
  (testing "a role file nobody can read: the session is created, and cleanup leaves the file with its bytes and mode"
    (let [{:keys [base worktree]} (layout!)
          f (fs/path worktree ".miniforge" "implement.edn")]
      (try
        (fs/create-dirs (fs/parent f))
        (spit (str f) "{:status :old}\n")
        (fs/set-posix-file-permissions f "---------")
        ;; A process that reads every file (root) cannot see the case.
        (when-not (fs/readable? f)
          (let [s (session/create-session! {:workdir worktree})]
            (is (= ::readers/unread (:implement (:pre-session-role-bytes s))))
            (session/cleanup-session! s))
          (is (= "---------" (fs/posix->str (fs/posix-file-permissions f))))
          (fs/set-posix-file-permissions f "rw-------")
          (is (= "{:status :old}\n" (slurp (str f)))))
        (finally
          (fs/set-posix-file-permissions f "rw-------")
          (fs/delete-tree base))))))

(deftest ^{:stratum 1} a-role-file-the-snapshot-cannot-reach-is-left-alone-test
  (testing ".miniforge/ with no search permission at the snapshot, restored by the session: the file survives cleanup"
    (let [{:keys [base worktree]} (layout!)
          dir (fs/path worktree ".miniforge")
          f (fs/path dir "implement.edn")]
      (try
        (spit (str (fs/create-dirs dir) "/implement.edn") "{:status :old}\n")
        (fs/set-posix-file-permissions dir "---------")
        (when-not (fs/exists? f)
          (let [s (session/create-session! {:workdir worktree})]
            (is (= ::readers/unread (:implement (:pre-session-role-bytes s))))
            (fs/set-posix-file-permissions dir "rwx------")
            (session/cleanup-session! s))
          (is (= "{:status :old}\n" (slurp (str f)))))
        (finally
          (fs/set-posix-file-permissions dir "rwx------")
          (fs/delete-tree base))))))

(deftest ^{:stratum 1} a-config-cleanup-that-throws-still-puts-role-files-back-test
  (testing "the session swaps .codex/config.toml for a directory: cleanup throws, and the role file gets its bytes back"
    (let [{:keys [base worktree]} (layout!)
          f (fs/path worktree ".miniforge" "implement.edn")
          config (fs/path worktree ".codex" "config.toml")]
      (try
        (spit (str (fs/create-dirs (fs/parent f)) "/implement.edn") "saved\n")
        (let [s (session/write-mcp-config! (assoc (session/create-session! {:workdir worktree}) :role :implementer))]
          (spit (str f) "session\n")
          (fs/delete config)
          (fs/create-dirs config)
          (is (thrown? Exception (session/cleanup-session! s)))
          (is (= "saved\n" (slurp (str f)))))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 1} a-role-file-made-unreadable-is-still-put-back-test
  (doseq [before [nil "{:status :saved}\n"]]
    (testing (str "role file before: " (pr-str before) "; the session writes it, mode 000: cleanup puts it back")
      (let [{:keys [base worktree]} (layout!)
            f (fs/path worktree ".miniforge" "implement.edn")]
        (try
          (fs/create-dirs (fs/parent f))
          (some->> before (spit (str f)))
          (let [s (session/create-session! {:workdir worktree})]
            (spit (str f) "session\n")
            (fs/set-posix-file-permissions f "---------")
            (let [unreadable? (not (fs/readable? f))]
              (session/cleanup-session! s)
              (when unreadable?
                (is (= before (when (fs/exists? f) (slurp (str f))))))))
          (finally
            (when (fs/exists? f) (fs/set-posix-file-permissions f "rw-------"))
            (fs/delete-tree base)))))))

(deftest ^{:stratum 1} a-directory-at-a-role-file-path-test
  (doseq [[before after] [[:file "saved\n"] [:none nil] [:directory :directory]]]
    (testing (str "before the session: " (name before) "; then a directory at the path: cleanup leaves " (pr-str after))
      (let [{:keys [base worktree outside outside-file]} (layout!)
            f (fs/path worktree ".miniforge" "implement.edn")
            dir! #(do (spit (str (fs/create-dirs f) "/x") "x\n") (fs/create-sym-link (fs/path f "out") outside))]
        (try
          (fs/create-dirs (fs/parent f))
          (case before :file (spit (str f) "saved\n") :directory (dir!) nil)
          (let [s (session/create-session! {:workdir worktree})]
            (when (= :file before) (fs/delete f))
            (when-not (= :directory before) (dir!))
            (session/cleanup-session! s))
          (is (= after (cond (fs/directory? f) :directory (fs/exists? f) (slurp (str f)))))
          (is (= "outside\n" (slurp (str outside-file))) "the link in the directory is deleted, not followed")
          (finally (fs/delete-tree base)))))))

(deftest ^{:stratum 1} a-moved-worktree-gets-no-role-restore-test
  (doseq [role-file? [true false]]
    (testing (str "the worktree (role file: " role-file? ") swapped for a link to a dir with a role file: kept, refused")
      (let [{:keys [base worktree outside]} (layout!)
            other (fs/path outside ".miniforge" "implement.edn")]
        (try
          (fs/create-dirs (fs/parent other))
          (spit (str other) "outside\n")
          (when role-file? (spit (str (fs/create-dirs (fs/path worktree ".miniforge")) "/implement.edn") "saved\n"))
          (let [s (session/create-session! {:workdir worktree})]
            (fs/move worktree (str worktree "-moved"))
            (fs/create-sym-link worktree outside)
            (is (= :conflict (:anomaly/type (session/cleanup-session! s)))))
          (is (= "outside\n" (slurp (str other))))
          (finally (fs/delete-tree base)))))))
