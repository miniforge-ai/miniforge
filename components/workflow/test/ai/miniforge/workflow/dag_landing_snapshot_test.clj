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
(ns ai.miniforge.workflow.dag-landing-snapshot-test
  "A landing's snapshot puts back the files, links, directories and absent
   paths it recorded, whatever a landing stopped part-way left there, and
   writes nothing through a link."
  (:require
   [ai.miniforge.workflow.dag-landing-snapshot :as sut]
   [ai.miniforge.workflow.dag-landing-state :as landing-state]
   [babashka.fs :as fs]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} script-permissions
  "An executable file's permissions, so a test can tell they came back."
  "rwxr-xr-x")

(def ^{:stratum 0} untouched-time
  "A modification time, in epoch milliseconds, no write in a test leaves."
  1000000)

(defn ^{:stratum 0} with-root
  "(F root) for ROOT, a new temp directory, deleted after."
  [f]
  (let [root (fs/create-temp-dir {:prefix "dag-landing-snapshot-"})]
    (try (f root) (finally (fs/delete-tree root)))))

(defn ^{:stratum 0} write!
  "Write TEXT to PATH under ROOT, making its directories."
  [root path text]
  (let [file (fs/path root path)]
    (fs/create-dirs (fs/parent file))
    (spit (fs/file file) text)))

(defn ^{:stratum 0} content
  "PATH's text under ROOT, or nil when it does not exist."
  [root path]
  (let [file (fs/path root path)]
    (when (fs/exists? file {:nofollow-links true}) (slurp (fs/file file)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-snapshot-puts-back-what-a-stopped-landing-changed
  (testing "given a landing stopped after it rewrote, deleted, added and re-pointed paths →
            each comes back as the snapshot recorded it"
    (with-root
      (fn [root]
        (write! root "kept.txt" "before\n")
        (write! root "bin/run.sh" "#!/bin/sh\n")
        (fs/set-posix-file-permissions (fs/path root "bin/run.sh") script-permissions)
        (write! root "gone/only.txt" "only\n")
        (fs/create-sym-link (fs/path root "link") "kept.txt")
        (let [before (sut/snapshot root ["kept.txt" "bin/run.sh" "gone/only.txt" "link" "new/added.txt"])]
          (write! root "kept.txt" "half-written")
          (fs/set-posix-file-permissions (fs/path root "bin/run.sh") "rw-r--r--")
          (fs/delete-tree (fs/path root "gone"))
          (fs/delete (fs/path root "link"))
          (fs/create-sym-link (fs/path root "link") "bin/run.sh")
          (write! root "new/added.txt" "added\n")
          (is (= [] (sut/restore! root before)))
          (is (= "before\n" (content root "kept.txt")))
          (is (= script-permissions (fs/posix->str (fs/posix-file-permissions (fs/path root "bin/run.sh")))))
          (is (= "only\n" (content root "gone/only.txt")))
          (is (= "kept.txt" (str (fs/read-link (fs/path root "link")))))
          (is (nil? (content root "new/added.txt")))))))
  (testing "given directories a landing made where a file was → they go, and the file comes back"
    (with-root
      (fn [root]
        (write! root "entry" "file\n")
        (let [before (sut/snapshot root ["entry" "entry/sub/inside.txt"])]
          (fs/delete (fs/path root "entry"))
          (write! root "entry/sub/inside.txt" "inside\n")
          (is (= [] (sut/restore! root before)))
          (is (= "file\n" (content root "entry")))))))
  (testing "given a directory a landing replaced with a link to one outside the checkout →
            nothing outside is written or removed, and the directory and its files come back"
    (with-root
      (fn [root]
        (with-root
          (fn [outside]
            (write! root "dir/file.txt" "inside\n")
            (write! outside "file.txt" "outside\n")
            (write! outside "added.txt" "outside added\n")
            (let [before (sut/snapshot root ["dir/file.txt" "dir/added.txt"])]
              (fs/delete-tree (fs/path root "dir"))
              (fs/create-sym-link (fs/path root "dir") outside)
              (is (= [] (sut/restore! root before)))
              (is (fs/directory? (fs/path root "dir") {:nofollow-links true}))
              (is (= "inside\n" (content root "dir/file.txt")))
              (is (nil? (content root "dir/added.txt")))
              (is (= ["outside\n" "outside added\n"]
                     [(content outside "file.txt") (content outside "added.txt")]))))))))
  (testing "given a link a landing left where a directory was, in a directory that cannot be
            changed → nothing is written through it, and the paths at and under it are named"
    (with-root
      (fn [root]
        (with-root
          (fn [outside]
            (write! root "a/dir/file.txt" "inside\n")
            (write! outside "file.txt" "outside\n")
            (let [before (sut/snapshot root ["a/dir/file.txt" "a/dir/added.txt"])
                  parent (fs/path root "a")]
              (fs/delete-tree (fs/path root "a/dir"))
              (fs/create-sym-link (fs/path root "a/dir") outside)
              (fs/set-posix-file-permissions parent "r-xr-xr-x")
              (try
                ;; A process that may write anywhere (root) cannot see the case.
                (when-not (fs/writable? parent)
                  (is (= ["a/dir" "a/dir/added.txt" "a/dir/file.txt"] (sut/restore! root before)))
                  (is (= "outside\n" (content outside "file.txt")))
                  (is (nil? (content outside "added.txt"))))
                (finally (fs/set-posix-file-permissions parent "rwxr-xr-x")))))))))
  (testing "given a directory a landing replaced with a file → the directory and its files come back"
    (with-root
      (fn [root]
        (write! root "dir/file.txt" "inside\n")
        (let [before (sut/snapshot root ["dir/file.txt"])]
          (fs/delete-tree (fs/path root "dir"))
          (write! root "dir" "a file\n")
          (is (= [] (sut/restore! root before)))
          (is (= "inside\n" (content root "dir/file.txt")))))))
  (testing "given a path the landing left as it was → it is not written again"
    (with-root
      (fn [root]
        (write! root "kept.txt" "before\n")
        (fs/set-last-modified-time (fs/path root "kept.txt") untouched-time)
        (let [before (sut/snapshot root ["kept.txt"])]
          (is (= [] (sut/restore! root before)))
          (is (= untouched-time (fs/file-time->millis (fs/last-modified-time (fs/path root "kept.txt")))))))))
  (testing "given a path that cannot be put back → it is returned, and the others still come back"
    (with-root
      (fn [root]
        (write! root "blocked" "file\n")
        (write! root "kept.txt" "before\n")
        (let [before (sut/snapshot root ["blocked" "kept.txt"])]
          (fs/delete (fs/path root "blocked"))
          (write! root "blocked/not-in-the-snapshot.txt" "left\n")
          (write! root "kept.txt" "half-written")
          (is (= ["blocked"] (sut/restore! root before)))
          (is (= "before\n" (content root "kept.txt"))))))))

(deftest ^{:stratum 1} test-a-restored-file-is-never-written-through-a-link
  (testing "given a link where a recorded file is to be written → the write is refused,
            and the link's target is not made"
    (with-root
      (fn [root]
        (write! root "recorded.txt" "recorded\n")
        (let [state (landing-state/own-state (fs/path root "recorded.txt"))
              link  (fs/path root "link")]
          (fs/create-sym-link link (fs/path root "target.txt"))
          (is (thrown? java.io.IOException (landing-state/write-state! link state)))
          (is (nil? (content root "target.txt"))))))))

(deftest ^{:stratum 1} test-a-restore-reads-nothing-beyond-a-link-above-a-path
  (testing "given a directory replaced with a link to one holding an unreadable file where the
            path's next directory was → nothing there is read, and the directory comes back"
    (with-root
      (fn [root]
        (with-root
          (fn [outside]
            (write! root "dir/sub/file.txt" "inside\n")
            (write! outside "sub" "outside\n")
            (let [before (sut/snapshot root ["dir/sub/file.txt"])
                  sub    (fs/path outside "sub")]
              (fs/delete-tree (fs/path root "dir"))
              (fs/create-sym-link (fs/path root "dir") outside)
              (fs/set-posix-file-permissions sub "---------")
              (try
                ;; A process that reads every file (root) cannot see the case.
                (when-not (fs/readable? sub)
                  (is (= [] (sut/restore! root before)))
                  (is (= "inside\n" (content root "dir/sub/file.txt"))))
                (finally (fs/set-posix-file-permissions sub "rw-r--r--"))))))))))

(deftest ^{:stratum 1} test-a-failed-read-leaves-its-path-and-the-rest-come-back
  (testing "given a recorded file that can no longer be read and another the landing rewrote →
            the other comes back, and the unreadable one is left as it is and returned"
    (with-root
      (fn [root]
        (write! root "locked.txt" "locked\n")
        (write! root "open.txt" "before\n")
        (let [before (sut/snapshot root ["locked.txt" "open.txt"])
              locked (fs/path root "locked.txt")]
          (write! root "open.txt" "landed\n")
          (fs/set-posix-file-permissions locked "---------")
          (try
            (when-not (fs/readable? locked)
              (is (= ["locked.txt"] (sut/restore! root before)))
              (is (= "before\n" (content root "open.txt")))
              (is (= "---------" (fs/posix->str (fs/posix-file-permissions locked)))))
            (finally (fs/set-posix-file-permissions locked "rw-r--r--")))))))
  (testing "given a path that could not be read when it was recorded → it is returned, since
            nothing can show it came back"
    (with-root
      (fn [root]
        (write! root "locked.txt" "locked\n")
        (let [locked (fs/path root "locked.txt")]
          (fs/set-posix-file-permissions locked "---------")
          (try
            (when-not (fs/readable? locked)
              (is (= ["locked.txt"] (sut/restore! root (sut/snapshot root ["locked.txt"])))))
            (finally (fs/set-posix-file-permissions locked "rw-r--r--"))))))))

(deftest ^{:stratum 1} test-a-directory-that-is-still-one-is-kept-not-made-again
  (testing "given a recorded directory whose permissions changed after the snapshot → the same
            directory is kept and gets its recorded permissions back"
    (with-root
      (fn [root]
        (let [dir (fs/path root "kept")]
          (fs/create-dirs dir)
          (fs/set-posix-file-permissions dir "rwxr-xr-x")
          (let [before (sut/snapshot root ["kept/new.txt"])]
            (fs/set-posix-file-permissions dir "rwx------")
            (fs/set-last-modified-time dir untouched-time)
            (is (= [] (sut/restore! root before)))
            (is (= "rwxr-xr-x" (fs/posix->str (fs/posix-file-permissions dir))))
            (is (= untouched-time (fs/file-time->millis (fs/last-modified-time dir)))
                "not removed and made again")))))))

(deftest ^{:stratum 1} test-a-directory-comes-back-with-its-permissions
  (testing "given a private directory a landing replaced with a file → it comes back with its
            recorded permissions, not the default ones"
    (with-root
      (fn [root]
        (write! root "private/key.txt" "key\n")
        (fs/set-posix-file-permissions (fs/path root "private") "rwx------")
        (let [before (sut/snapshot root ["private/key.txt"])]
          (fs/delete-tree (fs/path root "private"))
          (write! root "private" "a file\n")
          (is (= [] (sut/restore! root before)))
          (is (= "rwx------" (fs/posix->str (fs/posix-file-permissions (fs/path root "private")))))
          (is (= "key\n" (content root "private/key.txt"))))))))

(deftest ^{:stratum 1} test-permit-reads-what-a-path-holds-only-for-a-recorded-directory
  (testing "given a snapshot of a file, a link and a directory → `permit!` reads only the
            directory's state now, and gives it back its permissions"
    (with-root
      (fn [root]
        (write! root "bin/run.sh" "#!/bin/sh\n")
        (fs/set-posix-file-permissions (fs/path root "bin") "rwxr-x---")
        (fs/create-sym-link (fs/path root "link") "bin/run.sh")
        (let [before (sut/snapshot root ["bin/run.sh" "link"])
              read   landing-state/path-state
              seen   (atom [])]
          (fs/set-posix-file-permissions (fs/path root "bin") "rwx------")
          (with-redefs [landing-state/path-state (fn [r p] (swap! seen conj p) (read r p))]
            (run! #(sut/permit! root %) (sort-by key before)))
          (is (= ["bin"] @seen))
          (is (= "rwxr-x---" (fs/posix->str (fs/posix-file-permissions (fs/path root "bin"))))))))))

(deftest ^{:stratum 1} test-a-path-recorded-as-unreadable-is-kept-once-it-can-be-read
  (testing "given a file that could not be read when it was recorded and can be now → the
            restore leaves it, since nothing could write its state back, and names it"
    (with-root
      (fn [root]
        (write! root "locked.txt" "locked\n")
        (let [locked (fs/path root "locked.txt")]
          (fs/set-posix-file-permissions locked "---------")
          (try
            (when-not (fs/readable? locked)
              (let [before (sut/snapshot root ["locked.txt"])]
                (fs/set-posix-file-permissions locked "rw-r--r--")
                (is (= ["locked.txt"] (sut/restore! root before)))
                (is (= "locked\n" (content root "locked.txt")))))
            (finally (fs/set-posix-file-permissions locked "rw-r--r--"))))))))

(deftest ^{:stratum 1} test-a-failed-read-is-recorded-as-unreadable-not-absent
  (testing "given a file in a directory that cannot be searched → it is recorded as
            unreadable, and is still there after a restore once the directory can be"
    (with-root
      (fn [root]
        (write! root "closed/kept.txt" "kept\n")
        (let [closed (fs/path root "closed")]
          (fs/set-posix-file-permissions closed "rw-------")
          (try
            ;; A process that reads every file (root) cannot see the case.
            (when-not (fs/readable? (fs/path root "closed/kept.txt"))
              (let [before (sut/snapshot root ["closed/kept.txt"])]
                (is (= {:kind :unreadable} (get before "closed/kept.txt")))
                (fs/set-posix-file-permissions closed "rwxr-xr-x")
                (is (= ["closed/kept.txt"] (sut/restore! root before)))
                (fs/set-posix-file-permissions closed "rwxr-xr-x")
                (is (= "kept\n" (content root "closed/kept.txt")))))
            (finally (fs/set-posix-file-permissions closed "rwxr-xr-x")))))))
  (testing "given a directory above a path whose own read fails → it and the path are
            recorded as unreadable, not absent"
    (with-root
      (fn [root]
        (write! root "closed/dir/file.txt" "inside\n")
        (let [closed (fs/path root "closed")]
          (fs/set-posix-file-permissions closed "rw-------")
          (try
            (when-not (fs/readable? (fs/path root "closed/dir"))
              (let [before (sut/snapshot root ["closed/dir/file.txt"])]
                (is (= [{:kind :unreadable} {:kind :unreadable}]
                       [(get before "closed/dir") (get before "closed/dir/file.txt")]))))
            (finally (fs/set-posix-file-permissions closed "rwxr-xr-x"))))))))

(deftest ^{:stratum 1} test-a-restored-file-is-private-until-its-permissions-are-set
  (testing "given a recorded file others could read → it is made readable by its owner
            alone, holds its bytes before its recorded permissions are set, and then has them"
    (with-root
      (fn [root]
        (write! root "open.txt" "open\n")
        (fs/set-posix-file-permissions (fs/path root "open.txt") "rw-r--r--")
        (let [state           (landing-state/own-state (fs/path root "open.txt"))
              file            (fs/path root "restored.txt")
              seen            (atom nil)
              set-permissions fs/set-posix-file-permissions]
          (with-redefs [fs/set-posix-file-permissions
                        (fn [f permissions]
                          (reset! seen [(fs/posix->str (fs/posix-file-permissions f)) (slurp (fs/file f))])
                          (set-permissions f permissions))]
            (landing-state/write-state! file state))
          (is (= ["rw-------" "open\n"] @seen))
          (is (= "rw-r--r--" (fs/posix->str (fs/posix-file-permissions file)))))))))

(deftest ^{:stratum 1} test-a-restored-directory-is-private-while-its-files-come-back
  (testing "given a private directory a landing replaced with a file → it is made private,
            so the files written back into it are never in a directory others can search"
    (with-root
      (fn [root]
        (write! root "private/key.txt" "key\n")
        (fs/set-posix-file-permissions (fs/path root "private") "rwx------")
        (let [before       (sut/snapshot root ["private/key.txt"])
              write-state! landing-state/write-state!
              seen         (atom [])]
          (fs/delete-tree (fs/path root "private"))
          (write! root "private" "a file\n")
          (with-redefs [landing-state/write-state!
                        (fn [file state]
                          (when (= :file (:kind state))
                            (swap! seen conj (fs/posix->str (fs/posix-file-permissions (fs/parent file)))))
                          (write-state! file state))]
            (is (= [] (sut/restore! root before))))
          (is (= ["rwx------"] @seen)))))))

(deftest ^{:stratum 1} test-a-path-that-appears-before-its-write-is-not-written-over
  (testing "given something written at a recorded path after the restore found it missing
            and before it writes the path → the restore does not write over it, and names it"
    (with-root
      (fn [root]
        (write! root "kept.txt" "before\n")
        (let [before       (sut/snapshot root ["kept.txt"])
              write-state! landing-state/write-state!]
          (fs/delete (fs/path root "kept.txt"))
          (with-redefs [landing-state/write-state!
                        (fn [file state]
                          (spit (fs/file file) "appeared\n")
                          (write-state! file state))]
            (is (= ["kept.txt"] (sut/restore! root before))))
          (is (= "appeared\n" (content root "kept.txt"))))))))

(deftest ^{:stratum 1} test-a-landing-stopped-by-an-interrupt-is-put-back
  (testing "given an interrupted thread → the restore puts back what the landing rewrote,
            deleted and added, and the thread stays interrupted"
    (with-root
      (fn [root]
        (write! root "kept.txt" "before\n")
        (write! root "gone.txt" "gone\n")
        (.interrupt (Thread/currentThread))
        (let [[before missed flags]
              (try
                (let [before (sut/snapshot root ["kept.txt" "gone.txt" "added.txt"])
                      flag   (.isInterrupted (Thread/currentThread))]
                  (write! root "kept.txt" "half")
                  (fs/delete (fs/path root "gone.txt"))
                  (write! root "added.txt" "added\n")
                  [before (sut/restore! root before) [flag (.isInterrupted (Thread/currentThread))]])
                (finally (Thread/interrupted)))]
          (is (= :file (get-in before ["kept.txt" :kind])))
          (is (= [] missed))
          (is (= ["before\n" "gone\n" nil] (mapv #(content root %) ["kept.txt" "gone.txt" "added.txt"])))
          (is (= [true true] flags)))))))

(deftest ^{:stratum 1} test-a-restore-leaves-a-thread-that-was-not-interrupted-so
  (testing "given a thread that is not interrupted → after a snapshot and a restore it is
            still not interrupted"
    (with-root
      (fn [root]
        (write! root "kept.txt" "before\n")
        ;; Each flag is read outside `is`, which clears a pending interrupt.
        (let [before (sut/snapshot root ["kept.txt"])
              flag   (Thread/interrupted)
              _      (write! root "kept.txt" "half")
              missed (sut/restore! root before)
              after  (Thread/interrupted)]
          (is (= [] missed))
          (is (= [false false] [flag after])))))))

(comment ::dag-landing-snapshot-test)
