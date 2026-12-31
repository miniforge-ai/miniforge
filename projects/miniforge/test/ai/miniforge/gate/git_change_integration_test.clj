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
(ns ai.miniforge.gate.git-change-integration-test
  "The shared git helpers' base text, with a real repository: the caller's
   checked base texts, when it passes them, stand in for git's copy. The
   stale-references gate's base read of a path spelled with ./, which a
   stub cannot show, as git lists it, and its check of a producer whose
   name holds a carriage return. A file read that tells a path shown not to
   be a regular file from one whose lookup fails, on the host and through a
   capsule's exec, and the gate's verdict on each, and on a change that
   only deletes a producer. The syntax gate's verdict on a changed file
   that links to a file that is not there, and on one beside it that
   links to a directory. The base read of a path
   spelled with `.` or empty segments, and the secrets gate's verdict on
   an artifact that names an unchanged file so."
  (:require [ai.miniforge.gate.git-change :as git-change]
            [ai.miniforge.gate.git-change-watch :as watch]
            [ai.miniforge.gate.git-fixtures :refer [capsule-ctx head-of temp-git-repo]]
            [ai.miniforge.gate.policy]
            [ai.miniforge.gate.registry :as registry]
            [ai.miniforge.gate.syntax]
            [ai.miniforge.gate.stale-references.check :as check]
            [ai.miniforge.gate.stale-references.repo :as repo]
            [babashka.fs :as fs]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} base-text-answers-from-the-caller-s-base-texts-test
  (let [dir (temp-git-repo {"a.clj" "(ns a)\n"})
        ctx {:execution/worktree-path dir}
        base (head-of dir)]
    (try
      (is (= "(ns a)\n" (git-change/base-text ctx base "a.clj")) "git's copy, with no map")
      (is (= "(ns checked)\n" (git-change/base-text (assoc ctx :execution/base-texts {"a.clj" "(ns checked)\n"}) base "a.clj"))
          "the map's text, not git's")
      (is (nil? (git-change/base-text (assoc ctx :execution/base-texts {}) base "a.clj"))
          "nil for a path the map does not hold, though git has it")
      (finally (fs/delete-tree dir)))))

(deftest ^{:stratum 0} test-a-base-read-of-a-dot-slash-path-gives-the-file
  (testing "given src/a.clj in the base, read as ./src/a.clj and as src/ → its content, and no file for src/"
    (let [dir (temp-git-repo {"src/a.clj" "(ns a)\n"})
          base (head-of dir)]
      (try
        (is (= ["(ns a)\n" "(ns a)\n" nil]
               (map #(repo/before-content {:execution/worktree-path dir} base %) ["src/a.clj" "./src/a.clj" "src/"])))
        (finally (fs/delete-tree dir))))))

(deftest ^{:stratum 0} test-a-path-spelled-with-dot-or-empty-segments-reads-its-base-blob
  (let [secret    (str "api_key = '" "abcdefgh12" "'\n")
        dir       (temp-git-repo {"src/a.py" secret})
        base      (head-of dir)
        spellings ["src/a.py" "./src/a.py" "src//a.py" "src/./a.py"]]
    (try
      (testing "given src/a.py in the base, read as src/a.py, ./src/a.py, src//a.py and src/./a.py → its content each time"
        (is (= (repeat 4 secret) (map #(git-change/base-text {:execution/worktree-path dir} base %) spellings))))
      (testing "given an artifact naming the base's secret-shaped src/a.py, unchanged, by each spelling → the secrets gate passes, on the host and in a capsule"
        (doseq [ctx  [{:execution/worktree-path dir} (capsule-ctx dir)]
                path spellings]
          (let [artifact {:code/files [{:path path :content secret}]}
                result   ((:check (registry/get-gate :no-secrets)) artifact (assoc ctx :execution/task-base-refs [base]))]
            (is (= [] (mapv :type (:errors result))) path))))
      (finally (fs/delete-tree dir)))))

(deftest ^{:stratum 0} test-a-removed-def-in-a-producer-named-with-a-line-break-denies
  (testing "given a producer whose name holds a carriage return, and a change that removes a def an importer calls → the def is an error"
    (let [producer     "src/producer\r.clj"
          new-producer "(ns producer)\n(defn load-ledger [] {})"
          dir          (temp-git-repo {producer           "(ns producer)\n(defn read-ledger [] {})"
                                       "tasks/report.clj" "(ns report (:require [producer :as p]))\n(p/read-ledger)"})]
      (try
        (spit (str dir "/" producer) new-producer)
        (let [result (check/check-stale-references {:code/files [{:path producer :content new-producer :action :modify}]}
                                                   {:execution/worktree-path dir})]
          (is (= [false ["read-ledger"]] [(:passed? result) (mapv :token (:errors result))])))
        (finally (fs/delete-tree dir))))))

(deftest ^{:stratum 0
           :doc "Its rows of a directory the reader cannot search run only where this process cannot search a directory with mode
                 ---------; as root it can, and the test then asserts only the other rows."}
  test-a-file-read-tells-an-answer-from-a-lookup-that-fails
  (let [dir    (temp-git-repo {"a.clj" "(ns a)\n" "locked/f.clj" "(ns f)\n"})
        link!  (fn [link target] (fs/create-sym-link (fs/path dir link) (fs/path target)))
        locked (fs/path dir "locked")
        read-path (fn [ctx path] (take 2 (watch/watched ctx #(git-change/file-text % path))))]
    (fs/create-dirs (fs/path dir "dir"))
    (doseq [[link target] [["link-dir" "dir"] ["dangling" "nowhere"] ["loop-a" "loop-b"] ["loop-b" "loop-a"]
                           ["link-locked" "locked/f.clj"] ["ldir" "locked"]]]
      (link! link target))
    (try
      (doseq [ctx [{:execution/worktree-path dir} (capsule-ctx dir)]]
        (testing "given a path shown not to be a regular file: missing, under a missing directory or a file, a directory or a link to one → nil, nothing noted"
          (doseq [path ["missing.clj" "gone/missing.clj" "a.clj/under" "dir" "link-dir"]]
            (is (= [nil #{}] (read-path ctx path)) path)))
        (testing "given a link whose target does not resolve, or a path under one → nil, noted as exit 4"
          (doseq [path ["dangling" "loop-a" "dangling/x.clj"]]
            (is (= [nil #{[:exited 4]}] (read-path ctx path)) path))))
      (fs/set-posix-file-permissions locked "---------")
      (when-not (fs/executable? locked)
        (doseq [ctx [{:execution/worktree-path dir} (capsule-ctx dir)]]
          (testing "given a file or a missing name under a directory the reader cannot search, a link to one, or a path through a link to that directory → nil, noted as exit 4"
            (doseq [path ["locked/f.clj" "locked/missing.clj" "link-locked" "ldir/f.clj"]]
              (is (= [nil #{[:exited 4]}] (read-path ctx path)) path)))))
      (finally
        (fs/set-posix-file-permissions locked "rwxr-xr-x")
        (fs/delete-tree dir)))))

(deftest ^{:stratum 0
           :doc "It runs only where this process cannot search a directory with mode ---------; as root it can, and
                 the test then asserts nothing."}
  test-a-producer-whose-lookup-fails-denies-as-unfinished
  (let [producer "(ns producer)\n(defn read-ledger [] {:skipped 0})\n"
        dir      (temp-git-repo {"src/producer.clj" producer
                                 "src/report.clj"   "(ns report (:require [producer :as p]))\n(defn n [] (p/read-ledger))\n"})
        locked   (fs/path dir "locked")]
    (try
      (fs/create-dirs locked)
      (spit (str (fs/path locked "producer.clj")) producer)
      (fs/delete (fs/path dir "src/producer.clj"))
      (fs/create-sym-link (fs/path dir "src/producer.clj") (fs/path locked "producer.clj"))
      (fs/set-posix-file-permissions locked "---------")
      (when-not (fs/executable? locked)
        (testing "given the only changed file, a producer, made a link to an unchanged copy under a directory the reader cannot search → denied with the unfinished error, not skipped"
          (let [r ((:check (registry/get-gate :stale-references)) {} {:execution/worktree-path dir})]
            (is (false? (:passed? r)))
            (is (= [:stale-references-git-unfinished] (mapv :type (:errors r)))))))
      (finally
        (fs/set-posix-file-permissions locked "rwxr-xr-x")
        (fs/delete-tree dir)))))

(deftest ^{:stratum 0} test-a-change-with-content-before-or-after-is-checked
  (testing "given the only change, a producer deleted while a consumer still calls it → denied with a stale reference, not skipped"
    (let [dir (temp-git-repo {"src/producer.clj" "(ns producer)\n(defn read-ledger [] {:skipped 0})\n"
                              "src/report.clj"   "(ns report (:require [producer :as p]))\n(defn n [] (p/read-ledger))\n"})]
      (try
        (fs/delete (fs/path dir "src/producer.clj"))
        (let [r ((:check (registry/get-gate :stale-references)) {} {:execution/worktree-path dir})]
          (is (false? (:passed? r)))
          (is (= [:stale-reference] (mapv :type (:errors r)))))
        (finally (fs/delete-tree dir)))))
  (testing "given the only change, a new file the base lacks → passed with no skip warning"
    (let [dir (temp-git-repo {"src/report.clj" "(ns report)\n"})]
      (try
        (spit (str (fs/path dir "src/added.clj")) "(ns added)\n(defn f [] 1)\n")
        (is (= {:passed? true} ((:check (registry/get-gate :stale-references)) {} {:execution/worktree-path dir})))
        (finally (fs/delete-tree dir))))))

(deftest ^{:stratum 0} test-a-changed-file-that-links-to-no-file-denies-syntax-as-unfinished
  (let [dir (temp-git-repo {"src/a.clj" "(ns a)\n"})]
    (try
      (fs/create-sym-link (fs/path dir "src/link.clj") (fs/path dir "src/missing.clj"))
      (testing "given a changed file that links to a file that is not there → denied with the unfinished error, marked unfinished, on the host and in a capsule"
        (doseq [ctx [{:execution/worktree-path dir} (capsule-ctx dir)]]
          (let [r ((:check (registry/get-gate :syntax)) {} ctx)]
            (is (= [[:syntax-git-unfinished true]] (mapv (juxt :type (comp string? :check/unfinished)) (:errors r)))))))
      (finally (fs/delete-tree dir)))))

(deftest ^{:stratum 0} test-a-completed-read-s-error-is-kept-when-another-read-fails
  (let [dir (temp-git-repo {"src/a.clj" "(ns a)\n"})]
    (try
      (fs/create-dirs (fs/path dir "src/d"))
      (fs/create-sym-link (fs/path dir "src/dir.clj") (fs/path dir "src/d"))
      (fs/create-sym-link (fs/path dir "src/link.clj") (fs/path dir "src/missing.clj"))
      (testing "given a changed file that links to a directory and one that links to a file that is not there → the unfinished error and the directory link's unreadable error, on the host and in a capsule"
        (doseq [ctx [{:execution/worktree-path dir} (capsule-ctx dir)]]
          (let [r ((:check (registry/get-gate :syntax)) {} ctx)]
            (is (= [[:syntax-git-unfinished nil] [:file-unreadable "src/dir.clj"]]
                   (mapv (juxt :type (comp :file :location)) (:errors r)))))))
      (finally (fs/delete-tree dir)))))
