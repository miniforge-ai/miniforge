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
   [clojure.test :refer [deftest is testing]]
   [slingshot.slingshot :refer [try+]]))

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

(defn- ^{:stratum 0} write-role!
  "A session that writes its role file in `worktree`."
  [worktree]
  (spit (str (fs/path worktree ".miniforge" "implement.edn")) "session"))

(defn- ^{:stratum 0} replace-link!
  "Put a file where the role link of `worktree` is."
  [worktree]
  (let [link (fs/path worktree ".miniforge" "implement.edn")]
    (fs/delete link)
    (spit (str link) "session")))

(defn- ^{:stratum 0} contents
  "The text of each file under `dir`, and the target of each link, by path."
  [dir]
  (into (sorted-map)
        (for [f (tree-seq #(fs/directory? % {:nofollow-links true}) fs/list-dir (fs/path dir))
              :when (or (fs/sym-link? f) (fs/regular-file? f))]
          [(str (fs/relativize dir f)) (if (fs/sym-link? f) [:link (str (fs/read-link f))] (slurp (str f)))])))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} make-then-write!
  "A session that makes the directory `unmade` in `worktree`, then writes
   through the role link."
  [unmade worktree]
  (fs/create-dirs (fs/path worktree unmade))
  (write-role! worktree))

(defn- ^{:stratum 1} write-then-replace-link!
  "A session that writes through the role link, then puts a file in its
   place."
  [worktree]
  (write-role! worktree)
  (replace-link! worktree))

(defn- ^{:stratum 1} swap-notes-for-a-link-out!
  "A session that replaces the notes directory of `worktree` with a link
   out of the worktree."
  [worktree]
  (fs/delete-tree (fs/path worktree "notes"))
  (link! (fs/path worktree "notes") "../outside"))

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

(deftest ^{:stratum 1} a-file-that-cannot-be-seen-is-not-recorded-as-absent-test
  (testing "the role link leads into a directory that cannot be searched, and the session opens it and writes → the file there is not deleted"
    (fs/with-temp-dir [worktree {}]
      (let [notes (fs/path worktree "notes")
            kept (fs/path notes "kept.edn")]
        (write! kept "kept")
        (link! (fs/path worktree ".miniforge" "implement.edn") "../notes/kept.edn")
        (fs/set-posix-file-permissions notes "rw-------")
        (try+
          (let [saved (readers/role-file-bytes (str worktree))]
            (fs/set-posix-file-permissions notes "rwx------")
            (write-role! worktree)
            (readers/restore-role-files! (str worktree) saved)
            (is (fs/exists? kept)))
          (finally (fs/set-posix-file-permissions notes "rwx------")))))))

(deftest ^{:stratum 1} a-directory-link-into-itself-is-not-followed-forever-test
  (testing "the role file's directory is a link into itself → the link is kept, with no file behind it"
    (fs/with-temp-dir [worktree {}]
      (let [link (fs/path worktree ".miniforge")]
        (link! link ".miniforge/sub")
        (let [recorded (future (link-target/record (str worktree) link (fs/path link "implement.edn")))]
          (is (= {:link (str link) :target ".miniforge/sub"} (deref recorded 2000 :hung))))))))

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
      (let [{:keys [before left-alone after]} (after-session links write-role!)]
        (is (= before after))
        (is (= [] left-alone))))))

(deftest ^{:stratum 2} a-role-link-the-session-replaces-is-put-back-with-its-file-test
  (let [links {".miniforge/implement.edn" "../notes/kept.edn"}
        {:keys [before after]} (after-session links write-then-replace-link!)]
    (is (= before after))))

(deftest ^{:stratum 2} a-file-outside-the-worktree-is-left-as-the-session-wrote-it-test
  (doseq [links [{".miniforge/implement.edn" "../../outside/implement.edn"}
                 {".miniforge" "../outside"}]]
    (testing (pr-str links)
      (let [{:keys [before after]} (after-session links write-role!)]
        (is (= (assoc before "outside/implement.edn" "session") after))))))

(deftest ^{:stratum 2} a-link-put-on-the-way-to-the-file-is-left-alone-test
  (testing "the session swaps the file's directory for a link out of the worktree → nothing is written there"
    (let [links {".miniforge/implement.edn" "../notes/implement.edn"}
          {:keys [left-alone after]} (after-session links swap-notes-for-a-link-out!)]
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
  (doseq [[links unmade] [[{".miniforge/implement.edn" "../generated/implement.edn"} "generated"]
                          [{".miniforge/implement.edn" "../generated/roles/implement.edn"} "generated/roles"]
                          [{".miniforge" "generated"} "generated"]
                          [{".miniforge" "second" "second" "generated/roles"} "generated/roles"]]]
    (testing (str (pr-str links) ", " unmade " not made yet, and the session makes it and writes there → the worktree is as it was")
      (let [{:keys [before left-alone after]} (after-session links (partial make-then-write! unmade))]
        (is (= before after))
        (is (= [] left-alone))))))

(deftest ^{:stratum 2} a-file-reached-through-a-directory-the-session-makes-is-kept-test
  (testing "the role link leads into generated, not made yet, then up to a file in the worktree, and the session makes generated and writes there → that file is not deleted"
    (let [links {".miniforge/implement.edn" "../generated/../notes/kept.edn"}
          {:keys [after]} (after-session links (partial make-then-write! "generated"))]
      (is (contains? after "wt/notes/kept.edn")))))
