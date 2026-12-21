;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.agent.artifact-session.link-target-test
  "A session that writes through a committed link on a role file's path:
   cleanup puts back the file behind it when that is in the worktree, and
   touches nothing outside."
  (:require
   [ai.miniforge.agent.artifact-session.link-target :as link-target]
   [ai.miniforge.agent.artifact-session.readers :as readers]
   [babashka.fs :as fs]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private linux-link-limit
  "How many links in a row Linux follows before it gives up on a path. The
   session follows as many."
  40)

(defn- ^{:stratum 0} write! [f text]
  (fs/create-dirs (fs/parent f))
  (spit (str f) text))

(defn- ^{:stratum 0} link! [f to]
  (fs/create-dirs (fs/parent f))
  (fs/create-sym-link f to))

(defn- ^{:stratum 0} make-then-write!
  "A session that makes the directory `unmade` in its worktree, then
   writes through the role link."
  [unmade]
  (fn [worktree]
    (fs/create-dirs (fs/path worktree unmade))
    (spit (str (fs/path worktree ".miniforge" "implement.edn")) "session")))

(defn- ^{:stratum 0} contents
  "The text of each file under `dir`, and the target of each link, by path."
  [dir]
  (into (sorted-map)
        (for [f (tree-seq #(fs/directory? % {:nofollow-links true}) fs/list-dir (fs/path dir))
              :when (or (fs/sym-link? f) (fs/regular-file? f))]
          [(str (fs/relativize dir f)) (if (fs/sym-link? f) [:link (str (fs/read-link f))] (slurp (str f)))])))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} replace-link!
  "Put a file where the role link of `worktree` is."
  [worktree]
  (let [link (fs/path worktree ".miniforge" "implement.edn")]
    (fs/delete link)
    (write! link "session")))

(defn- ^{:stratum 1} after-session
  "What cleanup returned and what `base` holds, before the session and
   after. `links` are in the worktree `base`/wt, with their targets.
   `session!` is called with the worktree."
  [links session!]
  (fs/with-temp-dir [base {}]
    (let [worktree (fs/path base "wt")]
      (write! (fs/path base "outside" "implement.edn") "outside")
      (write! (fs/path worktree "notes" "kept.edn") "kept")
      (doseq [[link to] links] (link! (fs/path worktree link) to))
      (let [before (contents base)
            saved (readers/role-file-bytes (str worktree))]
        (session! worktree)
        {:before before
         :left-alone (mapv #(str (fs/file-name %)) (readers/restore-role-files! (str worktree) saved))
         :after (contents base)}))))

(deftest ^{:stratum 1} a-chain-of-as-many-links-as-linux-follows-test
  (doseq [[links found?] {linux-link-limit true (inc linux-link-limit) false}]
    (testing (str "given " links " links in a row to a file in the worktree → " (if found? "it is put back" "it is not reached"))
      (fs/with-temp-dir [worktree {}]
        (let [role (fs/path worktree ".miniforge" "implement.edn")]
          (write! (fs/path worktree "notes" "kept.edn") "kept")
          (link! role "../chain/1")
          (doseq [i (range 1 (dec links))] (link! (fs/path worktree "chain" (str i)) (str (inc i))))
          (link! (fs/path worktree "chain" (str (dec links))) "../notes/kept.edn")
          (is (= (when found? "kept")
                 (some-> (link-target/record (str worktree) role role) :behind :bytes String.))))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} a-file-written-through-a-role-link-is-put-back-test
  (doseq [[behind links] {"a file" {".miniforge/implement.edn" "../notes/kept.edn"}
                          "no file yet" {".miniforge/implement.edn" "../notes/new.edn"}
                          "no file yet, behind a second link" {".miniforge/implement.edn" "../second.edn"
                                                                "second.edn" "notes/new.edn"}
                          "a file behind a second link" {".miniforge/implement.edn" "../second.edn"
                                                         "second.edn" "notes/kept.edn"}
                          "a directory" {".miniforge" "notes"}
                          "a directory behind a second link" {".miniforge" "second"
                                                              "second" "notes"}}]
    (testing (str "the role link leads to " behind ", and the session writes through it → the worktree is as it was")
      (let [{:keys [before left-alone after]}
            (after-session links #(spit (str (fs/path % ".miniforge" "implement.edn")) "session"))]
        (is (= before after))
        (is (= [] left-alone))))))

(deftest ^{:stratum 2} a-role-link-the-session-replaces-is-put-back-with-its-file-test
  (let [{:keys [before after]} (after-session {".miniforge/implement.edn" "../notes/kept.edn"}
                                              #(do (spit (str (fs/path % ".miniforge" "implement.edn")) "session")
                                                   (replace-link! %)))]
    (is (= before after))))

(deftest ^{:stratum 2} a-file-outside-the-worktree-is-left-as-the-session-wrote-it-test
  (doseq [links [{".miniforge/implement.edn" "../../outside/implement.edn"}
                 {".miniforge" "../outside"}]]
    (testing (pr-str links)
      (let [{:keys [before after]}
            (after-session links #(spit (str (fs/path % ".miniforge" "implement.edn")) "session"))]
        (is (= (assoc before "outside/implement.edn" "session") after))))))

(deftest ^{:stratum 2} a-link-put-on-the-way-to-the-file-is-left-alone-test
  (testing "the session swaps the file's directory for a link out of the worktree → nothing is written there"
    (let [{:keys [left-alone after]}
          (after-session {".miniforge/implement.edn" "../notes/implement.edn"}
                         #(do (fs/delete-tree (fs/path % "notes"))
                              (link! (fs/path % "notes") "../outside")))]
      (is (= ["notes"] left-alone))
      (is (= "outside" (get after "outside/implement.edn"))))))

(deftest ^{:stratum 2} a-role-link-with-no-file-behind-it-test
  (doseq [[behind to] {"a directory" "../notes"
                       "a directory that is not there" "../none/implement.edn"
                       "itself" "implement.edn"
                       "a device" "/dev/zero"
                       "the root" "/"}]
    (testing (str "the role link leads to " behind " → the session starts, and a link it replaces is put back")
      (let [{:keys [before after]} (after-session {".miniforge/implement.edn" to} replace-link!)]
        (is (= before after))))))

(deftest ^{:stratum 2} a-file-written-into-directories-the-session-makes-is-put-back-test
  (doseq [unmade ["generated" "generated/roles"]]
    (testing (str "the role link leads into " unmade ", not made yet, and the session makes it and writes there → the worktree is as it was")
      (let [{:keys [before left-alone after]}
            (after-session {".miniforge/implement.edn" (str "../" unmade "/implement.edn")}
                           (make-then-write! unmade))]
        (is (= before after))
        (is (= [] left-alone))))))

(deftest ^{:stratum 2} a-file-reached-through-a-directory-the-session-makes-is-kept-test
  (testing "the role link leads into generated, not made yet, then up to a file in the worktree, and the session makes generated and writes there → that file is not deleted"
    (let [{:keys [after]} (after-session {".miniforge/implement.edn" "../generated/../notes/kept.edn"}
                                         (make-then-write! "generated"))]
      (is (contains? after "wt/notes/kept.edn")))))
