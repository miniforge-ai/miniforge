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
(ns ai.miniforge.mcp-context-server.context-edit-test
  "context_edit changes the one place its old_string names, leaves the rest of
   the file as it was, and writes nothing when it cannot tell which place."
  (:require [ai.miniforge.mcp-context-server.context-cache :as cache]
            [ai.miniforge.mcp-context-server.server :as server]
            [ai.miniforge.mcp-context-server.tools :as tools]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing use-fixtures]])
  (:import (java.nio.file Files)
           (java.nio.file.attribute FileAttribute)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private ^:dynamic *worktree*
  "The directory the context server writes to in the running test."
  nil)

(def ^{:stratum 0} ^:private no-attributes
  (make-array FileAttribute 0))

(defn- ^{:stratum 0} response-text [response]
  (get-in response [:content 0 :text]))

(defn- ^{:stratum 0} edit [path old new]
  (cache/handle-context-edit {"path" path "old_string" old "new_string" new}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} read-text [path]
  (response-text (cache/handle-context-read {"path" path})))

(defn- ^{:stratum 1} grep-text [params]
  (response-text (cache/handle-context-grep (assoc params "pattern" "ns"))))

(defn- ^{:stratum 1} link!
  "Makes `link` a symbolic link to `target`, a path relative to it."
  [link target]
  (Files/createSymbolicLink (.toPath (io/file link)) (.toPath (io/file target)) no-attributes))

(defn- ^{:stratum 1} with-worktree
  "Runs `f` with an empty worktree, `*worktree*`, that the server both reads
   and writes."
  [f]
  (let [base (.toFile (Files/createTempDirectory "context-edit-test-" no-attributes))
        repo (io/file base "repo")]
    (.mkdirs repo)
    (cache/reset-state!)
    (cache/set-workdir! (str repo))
    (swap! cache/cache-state assoc :source-root (str repo))
    (try
      (binding [*worktree* repo] (f))
      (finally
        (cache/reset-state!)
        (run! #(Files/deleteIfExists (.toPath ^java.io.File %)) (reverse (file-seq base)))))))

(defn- ^{:stratum 1} refused-unchanged
  "Asserts that `response` is an error whose text has `reason`, and that the
   worktree's file `path` still holds `content`."
  [response reason path content]
  (is (:isError response))
  (is (str/includes? (str (response-text response)) reason))
  (is (= content (slurp (io/file *worktree* path)))))

(deftest ^{:stratum 1} an-edit-changes-only-the-place-it-names-test
  (testing "given a file with CRLF lines, text outside ASCII and no final newline → only old_string's place changes"
    (let [file (io/file *worktree* "a.clj")]
      (spit file "(ns a)\r\n(def é 1)\r\n  (claim! (permit x)\r\n          y)")
      (let [response (edit "a.clj" "(def é 1)" "(def é 2)\r\n(def b 3)")]
        (is (not (:isError response)) (response-text response)))
      (is (= "(ns a)\r\n(def é 2)\r\n(def b 3)\r\n  (claim! (permit x)\r\n          y)" (slurp file)))))
  (testing "given a new_string with characters a regex replacement reads as groups or escapes → they land as written"
    (spit (io/file *worktree* "b.clj") "(def re :x)")
    (edit "b.clj" ":x" "#\"$1\\d\"")
    (is (= "(def re #\"$1\\d\")" (slurp (io/file *worktree* "b.clj")))))
  (testing "given an empty new_string → old_string is deleted"
    (spit (io/file *worktree* "c.clj") "(a)(b)(c)")
    (edit "c.clj" "(b)" "")
    (is (= "(a)(c)" (slurp (io/file *worktree* "c.clj"))))))

(deftest ^{:stratum 1} a-read-after-an-edit-returns-the-edited-text-test
  (testing "given a file the session has read → a read after the edit returns the new content"
    (spit (io/file *worktree* "a.clj") "(ns a)")
    (is (= "(ns a)" (response-text (cache/handle-context-read {"path" "a.clj"}))))
    (edit "a.clj" "(ns a)" "(ns b)")
    (is (= "(ns b)" (response-text (cache/handle-context-read {"path" "a.clj"})))))
  (testing "given a file edited without a read and then changed by another program → a read returns that change"
    (let [file (io/file *worktree* "b.clj")]
      (spit file "(ns a)")
      (edit "b.clj" "(ns a)" "(ns b)")
      (spit file "(ns c)")
      (.setLastModified file (+ (.lastModified file) 60000))
      (is (= "(ns c)" (response-text (cache/handle-context-read {"path" "b.clj"})))))))

(deftest ^{:stratum 1} an-edit-of-something-other-than-a-text-file-is-refused-test
  (testing "given no file at the path → refused, and none is created"
    (let [response (edit "missing.clj" "a" "b")]
      (is (:isError response))
      (is (str/includes? (response-text response) "no such file"))
      (is (not (.exists (io/file *worktree* "missing.clj"))))))
  (testing "given a directory → refused"
    (.mkdirs (io/file *worktree* "src"))
    (is (:isError (edit "src" "a" "b"))))
  (testing "given bytes that are not UTF-8 → refused, and the bytes stay"
    (let [file  (io/file *worktree* "latin-1.txt")
          bytes (.getBytes "caf\u00e9 one" "ISO-8859-1")]
      (Files/write (.toPath file) bytes (make-array java.nio.file.OpenOption 0))
      (let [response (edit "latin-1.txt" "one" "two")]
        (is (:isError response))
        (is (str/includes? (response-text response) "not UTF-8")))
      (is (= (seq bytes) (seq (Files/readAllBytes (.toPath file))))))))

(deftest ^{:stratum 1} an-edit-stays-in-the-worktree-test
  (let [outside (io/file (.getParentFile ^java.io.File *worktree*) "outside.txt")]
    (spit outside "secret")
    (Files/createSymbolicLink (.toPath (io/file *worktree* "link.txt")) (.toPath outside) no-attributes)
    (testing "given a path that leads out of the worktree → refused"
      (doseq [path ["../outside.txt" (str outside) "link.txt"]]
        (let [response (edit path "secret" "changed")]
          (is (:isError response) path)
          (is (str/includes? (response-text response) "Refusing to write") path))))
    (is (= "secret" (slurp outside)))))

(deftest ^{:stratum 1} a-file-with-other-hard-links-is-not-changed-test
  (let [outside (io/file (.getParentFile ^java.io.File *worktree*) "outside.txt")
        inside  (io/file *worktree* "a.txt")
        named!  #(Files/createLink (.toPath (io/file *worktree* %1)) (.toPath ^java.io.File %2))]
    (run! #(spit % "secret") [outside inside])
    (named! "out.txt" outside)
    (named! "b.txt" inside)
    (Files/createSymbolicLink (.toPath (io/file *worktree* "link.txt")) (.toPath (io/file *worktree* "out.txt")) no-attributes)
    (testing "given a file that is also another file's name, outside the worktree or in it → an edit and a write are refused"
      (doseq [path     ["out.txt" "b.txt" "link.txt"]
              response [(edit path "secret" "changed")
                        (cache/handle-context-write {"path" path "content" "changed"})]]
        (is (:isError response) path)
        (is (str/includes? (response-text response) "other hard links") path)))
    (is (= ["secret" "secret"] (map slurp [outside inside])))))

(deftest ^{:stratum 1} the-server-offers-the-edit-tool-test
  (#'server/register-context-handlers!)
  (testing "given a tools/call for context_edit → the file is edited, an empty new_string included"
    (spit (io/file *worktree* "a.clj") "(a)(b)")
    (let [response (tools/handle-tool-call "context_edit" {"path" "a.clj" "old_string" "(b)" "new_string" ""})]
      (is (not (:isError response)) (response-text response)))
    (is (= "(a)" (slurp (io/file *worktree* "a.clj")))))
  (testing "given a call without new_string → refused as invalid parameters"
    (is (thrown-with-msg? clojure.lang.ExceptionInfo #"new_string is required"
                          (tools/handle-tool-call "context_edit" {"path" "a.clj" "old_string" "(a)"})))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} an-edit-changes-every-cached-name-of-its-file-test
  (let [file  (io/file *worktree* "src/a.clj")
        names ["src/a.clj" "./src/a.clj" "src/../src/a.clj" "link.clj" (str file)]]
    (io/make-parents file)
    (link! (io/file *worktree* "link.clj") "src/a.clj")
    (spit (io/file *worktree* "other.clj") "(ns other)")
    (doseq [changed names]
      (testing (str "given a file read under each of its names and changed as " changed " → each name reads and searches as the change")
        (spit file "(ns a)")
        (swap! cache/cache-state assoc :files {} :mtimes {})
        (run! read-text (cons "other.clj" names))
        (let [response (edit changed "(ns a)" "(ns b)")]
          (is (not (:isError response)) (response-text response)))
        ;; Searches first: a read refreshes a stale entry, and a search does not.
        (is (= "link.clj:1:(ns b)" (grep-text {"glob" "link*"})))
        (doseq [path names]
          (is (= (str path ":1:(ns b)") (grep-text {"path" path})) path)
          (is (= "(ns b)" (read-text path)) path))
        (is (= "(ns other)" (get-in @cache/cache-state [:files "other.clj"])))))))

(deftest ^{:stratum 2} an-edit-is-read-back-when-the-source-root-is-another-checkout-test
  (testing "given a file read from the source root and changed in the worktree under another spelling → a read returns the change"
    (let [source (io/file (.getParentFile ^java.io.File *worktree*) "source")]
      (.mkdirs source)
      (run! #(spit (io/file % "a.clj") "(ns a)") [source *worktree*])
      (swap! cache/cache-state assoc :source-root (str source))
      (is (= "(ns a)" (read-text "a.clj")))
      (edit "./a.clj" "(ns a)" "(ns b)")
      (is (= "(ns b)" (read-text "a.clj")))
      (is (= "(ns a)" (slurp (io/file source "a.clj")))))))

(deftest ^{:stratum 2} a-search-of-one-file-names-it-test
  (testing "given a search in one file nobody has read → the answer has its path, line and text"
    (spit (io/file *worktree* "a.clj") "\n(ns a)")
    (is (= "a.clj:2:(ns a)" (grep-text {"path" "a.clj"})))))

(deftest ^{:stratum 2} an-edit-that-names-no-single-place-writes-nothing-test
  (spit (io/file *worktree* "a.clj") "(inc x) (inc x) aaa")
  (testing "given text the file does not hold → refused"
    (refused-unchanged (edit "a.clj" "(dec x)" "y") "does not occur" "a.clj" "(inc x) (inc x) aaa"))
  (testing "given text the file holds twice → refused, with the number of places"
    (refused-unchanged (edit "a.clj" "(inc x)" "y") "2 times" "a.clj" "(inc x) (inc x) aaa"))
  (testing "given text whose two places overlap → refused"
    (refused-unchanged (edit "a.clj" "aa" "y") "2 times" "a.clj" "(inc x) (inc x) aaa")))

(deftest ^{:stratum 2} incomplete-edit-arguments-are-refused-test
  (spit (io/file *worktree* "a.clj") "(ns a)")
  (testing "given a blank path, an empty or missing string, or a new_string equal to old_string → refused"
    (doseq [[path old new] [["" "(ns a)" "b"] ["a.clj" "" "b"] ["a.clj" nil "b"]
                            ["a.clj" "(ns a)" nil] ["a.clj" "(ns a)" "(ns a)"]]]
      (refused-unchanged (edit path old new) "context_edit requires" "a.clj" "(ns a)"))))

(use-fixtures :each with-worktree)
