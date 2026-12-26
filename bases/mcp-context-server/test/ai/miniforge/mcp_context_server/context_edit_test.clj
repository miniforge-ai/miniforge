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
    (is (= "(ns b)" (response-text (cache/handle-context-read {"path" "a.clj"}))))))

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

(deftest ^{:stratum 2} every-spelling-of-a-path-is-one-cached-file-test
  (let [source (io/file (.getParentFile ^java.io.File *worktree*) "source")
        file   (io/file *worktree* "src/a.clj")]
    (swap! cache/cache-state assoc :source-root (str source))
    (io/make-parents (io/file source "src/a.clj"))
    (spit (io/file source "src/a.clj") "(ns a)")
    (.mkdirs (io/file *worktree* "src"))
    (Files/createSymbolicLink (.toPath (io/file *worktree* "link.clj")) (.toPath file) no-attributes)
    (doseq [spelling ["src/a.clj" "./src/a.clj" "src/../src/a.clj" "link.clj" (str file)]]
      (testing (str "given a file read as src/a.clj and changed as " spelling " → a read and a search return the change")
        (spit file "(ns a)")
        (swap! cache/cache-state assoc :files {} :mtimes {})
        (cache/handle-context-read {"path" "src/a.clj"})
        (let [response (edit spelling "(ns a)" "(ns b)")]
          (is (not (:isError response)) (response-text response)))
        (is (= "(ns b)" (response-text (cache/handle-context-read {"path" "src/a.clj"}))))
        (is (= "(ns b)" (response-text (cache/handle-context-read {"path" "./src/a.clj"}))))
        (is (str/includes? (response-text (cache/handle-context-grep {"pattern" "ns b" "path" "./src/a.clj"})) "(ns b)"))))
    (testing "given a search in a directory only the source root links to → a glob finds its files by the names found"
      (swap! cache/cache-state assoc :files {} :mtimes {})
      (link! (io/file source "linked") "src")
      (grep-text {"path" "linked"})
      (is (= "linked/a.clj:1:(ns a)" (grep-text {"glob" "linked/*.clj"}))))
    (testing "given a search by absolute path in a file nobody has read → it is found, and cached under that one name"
      (swap! cache/cache-state assoc :files {} :mtimes {})
      (let [text (response-text (cache/handle-context-grep {"pattern" "ns a" "path" (str (io/file source "src/a.clj"))}))]
        (is (str/ends-with? text "src/a.clj:1:(ns a)")))
      (is (= {"src/a.clj" "(ns a)"} (:files @cache/cache-state))))
    (testing "given a cache an earlier phase wrote with another spelling → it is that file's entry"
      (let [artifacts (io/file (.getParentFile ^java.io.File *worktree*) "artifacts")]
        (.mkdirs artifacts)
        (spit (io/file artifacts "context-cache.edn") (pr-str {:files {"./src/a.clj" "(ns loaded)"}}))
        (cache/load-cache! (str artifacts) (str source))
        (is (= {"src/a.clj" "(ns loaded)"} (:files @cache/cache-state)))))
    (testing "given a source root reached through a symlink, and no symlink beneath it → the file has no other name"
      (let [root (io/file (.getParentFile ^java.io.File *worktree*) "root")]
        (link! root "source")
        (swap! cache/cache-state assoc :source-root (str root))
        (run! read-text ["src/a.clj" "./src/a.clj" (.getCanonicalPath (io/file source "src/a.clj"))])
        (is (= ["src/a.clj"] (keys (:files @cache/cache-state))))
        (is (= #{} (:names @cache/cache-state)))))))

(deftest ^{:stratum 2} a-symlink-is-another-name-of-its-file-test
  (testing "given a symlink that was read → a glob that matches only the link finds the file, in the next phase too"
    (spit (io/file *worktree* "real.txt") "(ns a)")
    (link! (io/file *worktree* "link.clj") "real.txt")
    (is (= "(ns a)" (read-text "link.clj")))
    (is (= {"real.txt" "(ns a)"} (:files @cache/cache-state)))
    (is (= "link.clj:1:(ns a)" (grep-text {"glob" "*.clj"})))
    (cache/save-cache!)
    (cache/reset-state!)
    (cache/load-cache! (str *worktree*) (str *worktree*))
    (is (= "link.clj:1:(ns a)" (grep-text {"glob" "*.clj"}))))
  (testing "given a cache that holds the file under the link's name → the glob finds it"
    (cache/reset-state!)
    (spit (io/file *worktree* "context-cache.edn") (pr-str {:files {"link.clj" "(ns loaded)"}}))
    (io/delete-file (io/file *worktree* ".miniforge/context-cache.edn"))
    (cache/load-cache! (str *worktree*) (str *worktree*))
    (is (= "link.clj:1:(ns loaded)" (grep-text {"glob" "*.clj"}))))
  (testing "given a file in its place since → a read returns that file's text, and the glob no longer finds the old one"
    (Files/delete (.toPath (io/file *worktree* "link.clj")))
    (spit (io/file *worktree* "link.clj") "(def b)")
    (is (= "(def b)" (read-text "link.clj")))
    (is (not (str/includes? (grep-text {"glob" "*.clj"}) "(ns a)"))))
  (testing "given a saved file that became a symlink since → its old text is not taken for its target's"
    (cache/save-cache!)
    (io/delete-file (io/file *worktree* "link.clj"))
    (link! (io/file *worktree* "link.clj") "real.txt")
    (cache/load-cache! (str *worktree* "/none") (str *worktree*))
    (is (= "(ns loaded)" (read-text "real.txt") (read-text "link.clj")))))

(deftest ^{:stratum 2} a-symlink-only-the-worktree-has-reads-as-its-file-test
  (let [source (io/file (.getParentFile ^java.io.File *worktree*) "source")]
    (.mkdirs source)
    (swap! cache/cache-state assoc :source-root (str source))
    (spit (io/file *worktree* "real.txt") "(ns a)")
    (run! #(link! (io/file *worktree* %) "real.txt") ["link.clj" "other.clj" "third.clj"])
    (is (not (:isError (edit "link.clj" "(ns a)" "(ns b)"))))
    (testing "given a file changed through the link → every name of it reads and searches as the change"
      (doseq [path ["link.clj" "./link.clj" "other.clj" "real.txt"]]
        (is (= "(ns b)" (read-text path)) path)
        (is (= (str path ":1:(ns b)") (grep-text {"path" path})))))
    (testing "given a glob → it matches the link the file was changed, read or searched through"
      (grep-text {"path" "third.clj"})
      (doseq [[pattern link] [["l*.clj" "link.clj"] ["o*.clj" "other.clj"] ["t*.clj" "third.clj"]]]
        (is (= (str link ":1:(ns b)") (grep-text {"glob" pattern})))
        (is (= link (response-text (cache/handle-context-glob {"pattern" pattern}))))))
    (testing "given a newer copy of the file in the source root → a read through the link returns it"
      (spit (io/file source "real.txt") "(ns c)")
      (.setLastModified (io/file source "real.txt") (+ (.lastModified (io/file *worktree* "real.txt")) 60000))
      (is (= "(ns c)" (read-text "link.clj"))))
    (testing "given text the server loads for the link when it starts → text an earlier phase saved does not hide it"
      (cache/save-cache!)
      (spit (io/file *worktree* "context-cache.edn") (pr-str {:files {"link.clj" "(ns loaded)"}}))
      (cache/reset-state!)
      (let [input System/in]
        (System/setIn (java.io.ByteArrayInputStream. (byte-array 0)))
        (try
          (server/run-server (str *worktree*) (str source) (str *worktree*))
          (finally (System/setIn input))))
      (is (= "(ns loaded)" (read-text "link.clj"))))))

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
