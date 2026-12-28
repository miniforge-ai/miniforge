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
(ns ai.miniforge.mcp-context-server.context-cache-test
  "Unit tests for context cache pure helpers and tool handlers."
  (:require [clojure.test :refer [deftest is testing use-fixtures]]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [ai.miniforge.mcp-context-server.context-cache :as cache]
            [ai.miniforge.mcp-context-server.context-cache.search :as search]))

;------------------------------------------------------------------------------ Layer 0

;; Test fixtures
(defn ^{:stratum 0} with-clean-cache [f]
  (cache/reset-state!)
  (try (f) (finally (cache/reset-state!))))

(defn ^{:stratum 0} with-temp-dir [f]
  (let [dir (str (java.nio.file.Files/createTempDirectory
                  "ctx-cache-test-"
                  (into-array java.nio.file.attribute.FileAttribute [])))]
    (try
      (f dir)
      (finally
        (doseq [file (reverse (file-seq (io/file dir)))]
          (.delete ^java.io.File file))))))

;; Pure helper tests
(deftest ^{:stratum 0} estimate-tokens-test
  (testing "estimates ~4 chars per token"
    (is (= 3 (cache/estimate-tokens "hello world!")))
    (is (= 1 (cache/estimate-tokens "abc"))))

  (testing "handles edge cases"
    (is (= 0 (cache/estimate-tokens "")))
    (is (= 0 (cache/estimate-tokens nil)))
    (is (= 0 (cache/estimate-tokens 42)))))

(deftest ^{:stratum 0} apply-offset-limit-test
  (let [content "line0\nline1\nline2\nline3\nline4"]

    (testing "no offset or limit returns all lines"
      (is (= content (cache/apply-offset-limit content nil nil))))

    (testing "offset is the 1-based number of the first line returned"
      (is (= "line2\nline3\nline4" (cache/apply-offset-limit content 3 nil))))

    (testing "offset 1 starts at the first line, so a whole-file read loses no line"
      (is (= content (cache/apply-offset-limit content 1 nil)))
      (is (= content (cache/apply-offset-limit content 1 5))))

    (testing "limit caps lines"
      (is (= "line0\nline1" (cache/apply-offset-limit content nil 2))))

    (testing "offset + limit together"
      (is (= "line1\nline2" (cache/apply-offset-limit content 2 2))))

    (testing "nil content returns empty"
      (is (= "" (cache/apply-offset-limit nil nil nil))))))

(deftest ^{:stratum 0} glob-matches?-test
  (testing "single star matches one segment"
    (is (cache/glob-matches? "src/*.clj" "src/core.clj"))
    (is (not (cache/glob-matches? "src/*.clj" "src/nested/core.clj"))))

  (testing "double star matches any depth"
    (is (cache/glob-matches? "**/*.clj" "src/core.clj"))
    (is (cache/glob-matches? "**/*.clj" "src/deep/nested/core.clj")))

  (testing "exact match"
    (is (cache/glob-matches? "src/core.clj" "src/core.clj"))
    (is (not (cache/glob-matches? "src/core.clj" "src/other.clj"))))

  (testing "dots are literal"
    (is (not (cache/glob-matches? "src/*.clj" "src/corexclj")))))

(deftest ^{:stratum 0} format-grep-results-test
  (testing "formats as path:line:text"
    (is (= "a.clj:1:hello\nb.clj:5:world"
           (cache/format-grep-results
            [{:path "a.clj" :line-number 1 :text "hello"}
             {:path "b.clj" :line-number 5 :text "world"}])))))

;; Tool handler tests
(deftest ^{:stratum 0} handle-context-read-cache-hit-test
  (testing "returns cached content"
    (swap! cache/cache-state assoc-in [:files "src/core.clj"] "(ns core)\n(defn hello [])")
    (let [result (cache/handle-context-read {"path" "src/core.clj"})]
      (is (= "(ns core)\n(defn hello [])" (get-in result [:content 0 :text])))
      (is (not (:isError result))))))

(deftest ^{:stratum 0} handle-answer-peg-records-and-confirms-test
  (testing "answer_peg records the call and confirms (Codex SPEC §7.7.2)"
    (let [result (cache/handle-answer-peg
                  {"peg_id" "contract-verified-against-producer"
                   "answer" "no"
                   "basis" "did not open the producer"})]
      (is (not (:isError result)))
      (is (= "recorded: contract-verified-against-producer = no"
             (get-in result [:content 0 :text])))
      (let [[row :as rows] (:answers @cache/cache-state)]
        (is (= 1 (count rows)))
        (is (= "contract-verified-against-producer" (:peg-id row)))
        (is (= "no" (:answer row)))
        (is (= "did not open the producer" (:basis row)))
        (is (string? (:timestamp row)))))))

(deftest ^{:stratum 0} handle-answer-peg-basis-optional-test
  (testing "a row without basis carries no :basis key (not a nil)"
    (cache/handle-answer-peg {"peg_id" "p" "answer" "yes"})
    (is (not (contains? (first (:answers @cache/cache-state)) :basis)))))

(deftest ^{:stratum 0} handle-context-read-offset-limit-test
  (testing "applies offset and limit on cache hit"
    (swap! cache/cache-state assoc-in [:files "src/core.clj"] "line0\nline1\nline2\nline3")
    (let [result (cache/handle-context-read {"path" "src/core.clj" "offset" 2 "limit" 2})]
      (is (= "line1\nline2" (get-in result [:content 0 :text])))))
  (testing "a read from offset 1 returns the file's first line"
    (let [result (cache/handle-context-read {"path" "src/core.clj" "offset" 1 "limit" 2})]
      (is (= "line0\nline1" (get-in result [:content 0 :text]))))))

(deftest ^{:stratum 0} handle-context-read-nonexistent-test
  (testing "returns error for nonexistent file"
    (let [result (cache/handle-context-read {"path" "/nonexistent/path.clj"})]
      (is (:isError result))
      (is (re-find #"Error reading" (get-in result [:content 0 :text]))))))

(deftest ^{:stratum 0} handle-context-glob-cached-paths-test
  (testing "matches cached file paths"
    (swap! cache/cache-state assoc-in [:files "src/alpha.clj"] "a")
    (swap! cache/cache-state assoc-in [:files "src/beta.clj"] "b")
    (swap! cache/cache-state assoc-in [:files "test/alpha_test.clj"] "t")
    (let [result (cache/handle-context-glob {"pattern" "src/*.clj"})
          text (get-in result [:content 0 :text])]
      (is (re-find #"alpha\.clj" text))
      (is (re-find #"beta\.clj" text))
      (is (not (re-find #"test/" text))))))

(deftest ^{:stratum 0} handle-context-glob-no-match-test
  (testing "returns no files matched message"
    (let [result (cache/handle-context-glob {"pattern" "nonexistent/**/*.xyz"})]
      (is (re-find #"[Nn]o files matched" (get-in result [:content 0 :text]))))))

;------------------------------------------------------------------------------ Write-invalidation + cross-phase persistence (Fable #4)
(defn- ^{:stratum 0} read-text [result]
  (get-in result [:content 0 :text]))

(deftest ^{:stratum 0} save-cache-noop-without-source-root-test
  (testing "save-cache! is a safe no-op when there's no source-root"
    (cache/reset-state!)
    (swap! cache/cache-state assoc :files {"x" "y"})
    (is (nil? (cache/save-cache!)) "no throw, nothing to persist without a worktree")))

(deftest ^{:stratum 0} handle-context-write-rejects-bad-input-test
  (cache/reset-state!)
  (is (:isError (cache/handle-context-write {"path" "" "content" "x"}))
      "blank path rejected")
  (is (:isError (cache/handle-context-write {"path" "f" "content" nil}))
      "nil content rejected"))

(def ^{:stratum 0} cache-file-name "context-cache.edn")

(def ^{:stratum 0} partial-write-chars
  "Characters an injected failing write emits before it throws."
  2)

(defn- ^{:stratum 0} cache-dir-file-names
  "Names of the files in the worktree's .miniforge directory."
  [dir]
  (mapv #(.getName ^java.io.File %) (.listFiles (io/file dir ".miniforge"))))

(defn ^{:stratum 0} spit-file
  "Write `content` to `rel` under `dir`, making its directories."
  [dir rel content]
  (let [f (io/file dir rel)]
    (io/make-parents f)
    (spit f content)))

(def ^{:stratum 0} key-read
  "A line that reads `:task/key`, which tests put on disk, in the cache or both."
  "(:task/key m)")

(def ^{:stratum 0} key-write
  "A line that writes `:task/key`."
  "{:task/key 1}")

(def ^{:stratum 0} key-pattern
  "The context_grep pattern that matches `key-read` and `key-write`."
  ":task/key")

(def ^{:stratum 0} reader-file
  "A file the context_grep tests write `key-read` to."
  "src/reader.clj")

(def ^{:stratum 0} writer-file
  "A file the context_grep tests write `key-write` to."
  "src/writer.clj")

(def ^{:stratum 0} nested-reader-dir
  "A directory whose files `clj-glob` matches on disk but not by whole path."
  "src/a")

(def ^{:stratum 0} clj-glob
  "A glob ripgrep matches to a name at any depth, the cache to a whole path."
  "*.clj")

(def ^{:stratum 0} src-glob
  "A glob matching `reader-file` by its whole path, not with a leading `./`."
  "src/*.clj")

(def ^{:stratum 0} other-read
  "A line reading another key: what a cached copy held before the file changed."
  "(:task/other m)")

(def ^{:stratum 0} early-mtime
  "An mtime older than any file a test writes: its cache entry is out of date."
  1)

(def ^{:stratum 0} no-matches
  "What context_grep's reply holds when nothing matched."
  #"[Nn]o matches")

(defn ^{:stratum 0} first-line-match
  "The line context_grep returns for `text` on the first line of `path`."
  [path text]
  (str path ":1:" text))

(def ^{:stratum 0} cache-and-disk-cases
  "Name, content and first-line pattern of files whose first line a search finds on
   disk and in the cache: a non-ASCII digit, CR LF, a colon in a name, and `-`."
  [["src/digit.clj" "(:task/key \u0663)\n" "key \\d"]
   ["src/crlf.clj" "(:task/key m)\r\n" "key m\\)$"]
   ["src/a:b.clj" "(:task/key m)\n" ":task/key"]
   ["-" "(:task/key m)\n" ":task/key"]])

(def ^{:stratum 0} binary-file
  "A file the context_grep tests write `binary-content` to."
  "src/blob.bin")

(def ^{:stratum 0} binary-content
  "Content ripgrep reads as binary: a line matching `key-pattern`, then NUL; by
   name, rg notes the file matched, not the line."
  "(:task/key m)\u0000\n")

(def ^{:stratum 0} dotted-and-dotless-i
  "Lines `i`, `İ` and `ı`: with Unicode classes on, Java's (?i) folds the last two to `i`."
  "i\n\u0130\n\u0131\n")

(def ^{:stratum 0} hidden-file
  "A file ripgrep's walk skips, as its directory's name starts with a dot."
  ".github/workflows/ci.yml")

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} nested-reader-file
  "A file in `nested-reader-dir` the context_grep tests write `key-read` to."
  (str nested-reader-dir "/reader.clj"))

(defn ^{:stratum 1} with-source-root
  "Call `f` with an empty temporary source-root, which holds only what `f` writes."
  [f]
  (with-temp-dir
    (fn [dir]
      (swap! cache/cache-state assoc :source-root dir)
      (f dir))))

(defn ^{:stratum 1} grep-lines
  "The lines context_grep returns for `key-pattern` and `args`: a path, glob or pattern."
  [args]
  (str/split-lines
   (read-text (cache/handle-context-grep (merge {"pattern" key-pattern} args)))))

(defn ^{:stratum 1} cache-reader-under-two-names!
  "Write `key-read` to `reader-file` under `dir`; cache it as `reader-file` with
   `other-read` at `early-mtime`, and as the returned `./` name with `key-read` at its mtime."
  [dir]
  (let [dot-name (str "./" reader-file)]
    (spit-file dir reader-file key-read)
    (swap! cache/cache-state assoc
           :files  {reader-file other-read dot-name key-read}
           :mtimes {reader-file early-mtime
                    dot-name    (.lastModified (io/file dir reader-file))})
    dot-name))

(deftest ^{:stratum 1} handle-context-grep-no-match-test
  (testing "returns no matches message"
    (with-temp-dir
      (fn [dir]
        ;; An empty source root: ripgrep searches it, so it must not be
        ;; this checkout, where this very file holds the pattern.
        (swap! cache/cache-state assoc :source-root dir)
        (swap! cache/cache-state assoc-in [:files "src/core.clj"] "(ns core)")
        (let [result (cache/handle-context-grep {"pattern" "zzz_nonexistent_zzz"})]
          (is (re-find no-matches (get-in result [:content 0 :text]))))))))

(deftest ^{:stratum 1} flush-answers-writes-and-skips-empty-test
  (with-temp-dir
    (fn [dir]
      (testing "no recorded answers -> no file (same contract as flush-reads!)"
        (cache/flush-answers! dir)
        (is (not (.exists (io/file dir "answers.edn")))))
      (testing "recorded answers land verbatim in answers.edn"
        (cache/handle-answer-peg {"peg_id" "p1" "answer" "yes"})
        (cache/handle-answer-peg {"peg_id" "p2" "answer" "no" "basis" "checked"})
        (cache/flush-answers! dir)
        (let [rows (edn/read-string (slurp (str dir "/answers.edn")))]
          (is (= ["p1" "p2"] (mapv :peg-id rows)))
          (is (= [nil "checked"] (mapv :basis rows))))))))

(deftest ^{:stratum 1} handle-context-read-cache-miss-test
  (testing "falls back to filesystem and records miss"
    (with-temp-dir
      (fn [dir]
        (let [file-path (str dir "/uncached.txt")]
          (spit file-path "filesystem content")
          (swap! cache/cache-state assoc :source-root dir)
          (let [result (cache/handle-context-read {"path" file-path})]
            (is (= "filesystem content" (get-in result [:content 0 :text])))
            ;; Verify it was cached
            (is (= "filesystem content" (get-in @cache/cache-state [:files file-path])))
            ;; Verify miss was recorded
            (is (= 1 (count (:misses @cache/cache-state))))
            (is (= "context_read" (:tool (first (:misses @cache/cache-state)))))))))))

;; Lifecycle tests
(deftest ^{:stratum 1} load-cache-roundtrip-test
  (testing "load-cache! reads context-cache.edn and populates atom"
    (with-temp-dir
      (fn [dir]
        (spit (str dir "/context-cache.edn")
              (pr-str {:files {"src/a.clj" "(ns a)" "src/b.clj" "(ns b)"}}))
        (cache/load-cache! dir "/tmp/repo-root")
        (is (= "(ns a)" (get-in @cache/cache-state [:files "src/a.clj"])))
        (is (= "(ns b)" (get-in @cache/cache-state [:files "src/b.clj"])))
        (is (= "/tmp/repo-root" (:source-root @cache/cache-state)))))))

;; The submit/artifact.edn tests were removed with the submit tool — the
;; artifact is now the worktree/container diff (promotion), not an agent
;; metadata channel.
(deftest ^{:stratum 1} handle-context-read-source-root-fallback-test
  (testing "relative file reads resolve from source-root when cache is empty"
    (with-temp-dir
      (fn [dir]
        (let [repo-root (str dir "/repo")
              file-path (str repo-root "/components/demo/core.clj")]
          (.mkdirs (io/file (str repo-root "/components/demo")))
          (spit file-path "(ns demo.core)")
          (cache/load-cache! dir repo-root)
          (let [result (cache/handle-context-read {"path" "components/demo/core.clj"})]
            (is (= "(ns demo.core)" (get-in result [:content 0 :text])))
            (is (= "(ns demo.core)"
                   (get-in @cache/cache-state [:files "components/demo/core.clj"])))))))))

(deftest ^{:stratum 1} handle-context-glob-source-root-fallback-test
  (testing "relative glob fallback searches from source-root"
    (with-temp-dir
      (fn [dir]
        (let [repo-root (str dir "/repo")]
          (.mkdirs (io/file (str repo-root "/components/alpha/src/demo")))
          (spit (str repo-root "/components/alpha/src/demo/core.clj") "(ns demo.core)")
          (cache/load-cache! dir repo-root)
          (let [result (cache/handle-context-glob {"pattern" "components/*/src/**/*.clj"})]
            (is (re-find #"components/alpha/src/demo/core\.clj"
                         (get-in result [:content 0 :text])))))))))

(deftest ^{:stratum 1} handle-context-glob-source-root-fallback-prunes-git-test
  (testing "filesystem glob fallback ignores .git contents"
    (with-temp-dir
      (fn [dir]
        (let [repo-root (str dir "/repo")]
          (.mkdirs (io/file (str repo-root "/components/alpha/src/demo")))
          (.mkdirs (io/file (str repo-root "/.git/objects/aa")))
          (spit (str repo-root "/components/alpha/src/demo/core.clj") "(ns demo.core)")
          (spit (str repo-root "/.git/objects/aa/hidden.clj") "(ns hidden)")
          (cache/load-cache! dir repo-root)
          (let [result (cache/handle-context-glob {"pattern" "**/*.clj"})
                text (get-in result [:content 0 :text])]
            (is (re-find #"components/alpha/src/demo/core\.clj" text))
            (is (not (re-find #"\.git/objects/aa/hidden\.clj" text)))))))))

(deftest ^{:stratum 1} flush-misses-roundtrip-test
  (testing "flush-misses! writes misses to context-misses.edn"
    (with-temp-dir
      (fn [dir]
        (swap! cache/cache-state update :misses conj
               {:tool "context_read" :path "src/x.clj" :tokens 100
                :timestamp "2026-01-01T00:00:00Z"})
        (cache/flush-misses! dir)
        (let [misses (edn/read-string (slurp (str dir "/context-misses.edn")))]
          (is (= 1 (count misses)))
          (is (= "context_read" (:tool (first misses))))
          (is (= "src/x.clj" (:path (first misses)))))))))

(deftest ^{:stratum 1} flush-misses-noop-when-empty-test
  (testing "flush-misses! does not write file when no misses"
    (with-temp-dir
      (fn [dir]
        (cache/flush-misses! dir)
        (is (not (.exists (io/file (str dir "/context-misses.edn")))))))))

(deftest ^{:stratum 1} read-through-invalidates-on-disk-change-test
  (testing "a cached read is re-read when the file changes on disk — no stale
            content after a write (the safety guard for forcing write-heavy
            agents onto context_read, and for cross-phase persistence)"
    (with-temp-dir
      (fn [dir]
        (let [f (io/file dir "src/a.clj")]
          (io/make-parents f)
          (spit f "V1")
          (cache/load-cache! dir dir)
          (is (= "V1" (read-text (cache/handle-context-read {"path" "src/a.clj"})))
              "first read caches V1")
          (spit f "V2")
          (is (.setLastModified f (+ (.lastModified f) 10000))
              "precondition: filesystem must honor setLastModified for this test")
          (is (= "V2" (read-text (cache/handle-context-read {"path" "src/a.clj"})))
              "second read returns fresh V2, not the stale cached V1"))))))

(deftest ^{:stratum 1} save-cache-persists-across-phases-test
  (testing "save-cache! writes the accumulated cache to <source-root>/.miniforge,
            and a fresh load (next phase) picks it up"
    (with-temp-dir
      (fn [dir]
        (let [f (io/file dir "src/b.clj")]
          (io/make-parents f)
          (spit f "BBB")
          (cache/load-cache! dir dir)
          (cache/handle-context-read {"path" "src/b.clj"})
          (cache/save-cache!)
          (is (.exists (io/file dir ".miniforge/context-cache.edn"))
              "persistent cache file written under .miniforge")
          ;; Simulate the next phase: new process state, same worktree.
          (cache/reset-state!)
          (cache/load-cache! (str dir "/no-prepop") dir)
          (is (= "BBB" (get-in @cache/cache-state [:files "src/b.clj"]))
              "the earlier phase's read is present in the next phase's cache")
          (is (contains? (:mtimes @cache/cache-state) "src/b.clj")
              "its mtime is restored so staleness is still detectable"))))))

(deftest ^{:stratum 1} save-cache-leaves-no-temp-file-test
  (testing "save-cache! renames into place; the .miniforge dir holds only the cache file"
    (with-temp-dir
      (fn [dir]
        (let [f (io/file dir "src/c.clj")]
          (io/make-parents f)
          (spit f "CCC")
          (cache/load-cache! dir dir)
          (cache/handle-context-read {"path" "src/c.clj"})
          (cache/save-cache!)
          (cache/save-cache!)
          (is (= [cache-file-name] (cache-dir-file-names dir))
              "no leftover temp file after repeated saves"))))))

(deftest ^{:stratum 1} save-cache-failure-keeps-previous-cache-test
  (testing "a save that fails after a partial write leaves the previous cache intact"
    (with-temp-dir
      (fn [dir]
        (let [f          (io/file dir "src/d.clj")
              cache-file (io/file dir ".miniforge" cache-file-name)
              real-spit  spit]
          (io/make-parents f)
          (spit f "DDD")
          (cache/load-cache! dir dir)
          (cache/handle-context-read {"path" "src/d.clj"})
          (cache/save-cache!)
          (let [saved (slurp cache-file)]
            (with-redefs [spit (fn [target content & opts]
                                 (apply real-spit target (subs content 0 partial-write-chars) opts)
                                 (throw (java.io.IOException. "disk full")))]
              (cache/save-cache!))
            (is (= saved (slurp cache-file))
                "the previous cache file is unchanged")
            (is (= [cache-file-name] (cache-dir-file-names dir))
                "the partially written temp file is removed")))))))

;; context_write handler
(deftest ^{:stratum 1} handle-context-write-writes-to-workdir-and-caches-test
  (with-temp-dir
    (fn [dir]
      (cache/reset-state!)
      (cache/set-workdir! dir)
      (let [resp (cache/handle-context-write {"path" "src/new.clj" "content" "(ns new)"})]
        (is (not (:isError resp)) "write succeeds")
        (testing "file landed in the worktree (workdir), not source-root"
          (is (= "(ns new)" (slurp (io/file dir "src/new.clj")))))
        (testing "read-after-write coherence — context_read returns the new content"
          (let [read-resp (cache/handle-context-read {"path" "src/new.clj"})]
            (is (= "(ns new)" (-> read-resp :content first :text)))))))))

(deftest ^{:stratum 1} handle-context-write-overwrites-existing-test
  (with-temp-dir
    (fn [dir]
      (cache/reset-state!)
      (cache/set-workdir! dir)
      (spit (io/file dir "a.clj") "(ns a)")
      (let [resp (cache/handle-context-write {"path" "a.clj" "content" "(ns a-v2)"})]
        (is (not (:isError resp)))
        (is (= "(ns a-v2)" (slurp (io/file dir "a.clj"))))
        (is (= "(ns a-v2)" (-> (cache/handle-context-read {"path" "a.clj"}) :content first :text))
            "an existing file is edited and the cache reflects it")))))

(deftest ^{:stratum 1} test-context-write-refuses-paths-outside-the-worktree
  ;; The worktree is a directory inside this test's own temp dir, so a write
  ;; that escapes it lands in that temp dir, which the fixture deletes. Fixed
  ;; host paths let one escaped write fail every later run on the host.
  (with-temp-dir
    (fn [parent]
      (let [dir (io/file parent "worktree")]
        (.mkdirs dir)
        (cache/reset-state!)
        (cache/set-workdir! (str dir))
        (testing "given a `..` path out of the worktree → refused, nothing written beside it"
          (is (:isError (cache/handle-context-write
                         {"path" "../escape.clj" "content" "x"})))
          (is (not (.exists (io/file parent "escape.clj")))))
        (testing "given an absolute path outside the worktree → refused, nothing written there"
          (let [outside (str (io/file parent "abs-escape.clj"))]
            (is (:isError (cache/handle-context-write
                           {"path" outside "content" "x"})))
            (is (not (.exists (io/file outside))))))))))

(deftest ^{:stratum 1} context-reads-are-recorded-hits-and-misses-test
  (cache/reset-state!)
  ;; A virtual pin path: present in the cache, no file on disk. cache-stale?
  ;; never fires for it, so it resolves as a :cache hit forever — the pin
  ;; primitive the Codex SPEC §7.4 blackboard pin relies on.
  (swap! cache/cache-state assoc-in
         [:files ".miniforge/codex-consider.md"] "pinned landings")
  (cache/handle-context-read {"path" ".miniforge/codex-consider.md"})
  (cache/handle-context-read {"path" "no/such/file.txt"})
  (let [reads (:reads @cache/cache-state)]
    (is (= [{:path ".miniforge/codex-consider.md" :source :cache}
            {:path "no/such/file.txt" :source :absent}]
           (mapv #(select-keys % [:path :source]) reads))
        "every resolution recorded, hit and miss (§7.4.2)")
    (is (every? :timestamp reads)))
  (testing "flush writes context-reads.edn"
    (with-temp-dir
      (fn [dir]
        (cache/flush-reads! dir)
        (let [f (io/file (str dir "/context-reads.edn"))]
          (is (.exists f))
          (is (= 2 (count (edn/read-string (slurp f))))))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} handle-context-grep-cache-hit-test
  (testing "finds pattern in cached files"
    (with-source-root
      (fn [_dir]
        (swap! cache/cache-state assoc-in [:files "src/alpha.clj"]
               "(ns alpha)\n\n(defn greet [name]\n  (str name))")
        (swap! cache/cache-state assoc-in [:files "src/beta.clj"]
               "(ns beta)\n\n(defn process [x]\n  (inc x))")
        (let [result (cache/handle-context-grep {"pattern" "defn greet"})]
          (is (re-find #"alpha\.clj" (get-in result [:content 0 :text])))
          (is (re-find #"defn greet" (get-in result [:content 0 :text]))))))))

(deftest ^{:stratum 2} handle-context-grep-specific-file-test
  (testing "path restricts search to one file"
    (with-source-root
      (fn [_dir]
        (swap! cache/cache-state assoc-in [:files "src/alpha.clj"]
               "(defn greet [name] name)")
        (swap! cache/cache-state assoc-in [:files "src/beta.clj"]
               "(defn greet [user] user)")
        (let [result (cache/handle-context-grep {"pattern" "defn" "path" "src/beta.clj"})]
          (is (re-find #"beta\.clj" (get-in result [:content 0 :text])))
          (is (not (re-find #"alpha\.clj" (get-in result [:content 0 :text])))))))))

(deftest ^{:stratum 2} handle-context-grep-glob-filter-test
  (testing "glob filter restricts search"
    (with-source-root
      (fn [_dir]
        (swap! cache/cache-state assoc-in [:files "src/core.clj"] "(defn foo [])")
        (swap! cache/cache-state assoc-in [:files "test/core_test.clj"] "(deftest foo-test)")
        (let [result (cache/handle-context-grep {"pattern" "def" "glob" "test/*.clj"})]
          (is (re-find #"core_test\.clj" (get-in result [:content 0 :text])))
          (is (not (re-find #"src/" (get-in result [:content 0 :text])))))))))

(deftest ^{:stratum 2} handle-context-grep-finds-uncached-files-test
  (testing "given a match in a cached file → a match in a file not yet cached is found too"
    (with-source-root
      (fn [dir]
        (spit-file dir reader-file key-read)
        (spit-file dir writer-file key-write)
        (swap! cache/cache-state assoc-in [:files reader-file] key-read)
        (is (= [(first-line-match reader-file key-read)
                (first-line-match writer-file key-write)]
               (grep-lines {})))
        (is (contains? (:files @cache/cache-state) writer-file)
            "the file the match came from is cached")))))

(deftest ^{:stratum 2} handle-context-grep-searches-a-cached-file-in-the-cache-test
  (testing "given a file cached under its absolute path, with other lines on disk → its lines come from the cache, once"
    (with-source-root
      (fn [dir]
        (let [absolute (str (io/file dir reader-file))]
          (spit-file dir reader-file (str "\n\n" key-read))
          (swap! cache/cache-state assoc-in [:files absolute] key-read)
          (is (= [(first-line-match absolute key-read)] (grep-lines {}))))))))

(deftest ^{:stratum 2} handle-context-grep-path-covers-cached-files-beneath-it-test
  (testing "given a file cached under two names, searched by its directory or a path → its lines come from the cache, once, under the name searched or else the shorter"
    (with-source-root
      (fn [dir]
        (let [absolute (str (io/file dir nested-reader-file))]
          (spit-file dir nested-reader-file (str "\n" key-read))
          (swap! cache/cache-state update :files assoc
                 nested-reader-file key-read
                 absolute key-read)
          (doseq [[path shown] {nested-reader-dir                     nested-reader-file
                                (str (io/file dir nested-reader-dir)) nested-reader-file
                                nested-reader-file                    nested-reader-file
                                absolute                              absolute}]
            (is (= [(first-line-match shown key-read)] (grep-lines {"path" path}))
                path)))))))

(deftest ^{:stratum 2} handle-context-grep-path-goes-up-from-a-link-target-test
  (testing "given a path that goes up from a link to a directory → it covers the target's parent, as ripgrep does, and not a cached file outside it"
    (with-source-root
      (fn [dir]
        (let [up-from-link "link/.."
              outside      "outside.clj"]
          (.mkdirs (io/file dir nested-reader-dir))
          (java.nio.file.Files/createSymbolicLink
           (.toPath (io/file dir "link")) (.toPath (io/file dir nested-reader-dir))
           (make-array java.nio.file.attribute.FileAttribute 0))
          (spit-file dir reader-file key-read)
          (spit-file dir outside key-read)
          (swap! cache/cache-state assoc-in [:files outside] key-read)
          (is (= [(first-line-match (str up-from-link "/" (.getName (io/file reader-file))) key-read)]
                 (grep-lines {"path" up-from-link}))))))))

(deftest ^{:stratum 2} handle-context-grep-searches-a-file-under-its-current-name-test
  (testing "given a file cached under two names, the shorter one recorded before the file changed → a search with no path searches it once, under the other"
    (with-source-root
      (fn [dir]
        (let [dot-name (cache-reader-under-two-names! dir)]
          (is (= [(first-line-match dot-name key-read)] (grep-lines {}))))))))

(deftest ^{:stratum 2} handle-context-grep-glob-skips-an-out-of-date-name-test
  (testing "given a glob that covers only the name a file was cached under before it changed → the search finds the file's text on disk"
    (with-source-root
      (fn [dir]
        (cache-reader-under-two-names! dir)
        (is (= [(first-line-match reader-file key-read)] (grep-lines {"glob" src-glob})))))))

(deftest ^{:stratum 2} handle-context-grep-searches-a-changed-file-on-disk-test
  (testing "given a file that changed after the cache recorded it → a search finds its text on disk"
    (with-source-root
      (fn [dir]
        (spit-file dir reader-file key-read)
        (swap! cache/cache-state assoc
               :files {reader-file other-read} :mtimes {reader-file early-mtime})
        (is (= [(first-line-match reader-file key-read)] (grep-lines {})))))))

(deftest ^{:stratum 2} handle-context-grep-finds-an-edit-in-a-separate-worktree-test
  (testing "given an edit written to a separate worktree, as new as the unchanged source file → a search finds the edit"
    (with-source-root
      (fn [dir]
        (with-temp-dir
          (fn [workdir]
            (spit-file dir reader-file other-read)
            (cache/set-workdir! workdir)
            (cache/handle-context-write {"path" reader-file "content" key-read})
            (is (.setLastModified (io/file dir reader-file) (.lastModified (io/file workdir reader-file))))
            (is (= [(first-line-match reader-file key-read)] (grep-lines {})))))))))

(deftest ^{:stratum 2} handle-context-grep-of-a-cached-file-now-a-directory-test
  (testing "given a cached file replaced by a newer directory → a search finds the cached line and the directory's file once each"
    (with-source-root
      (fn [dir]
        (let [inner (str reader-file "/inner.clj")]
          (swap! cache/cache-state assoc :files {reader-file key-read} :mtimes {reader-file early-mtime})
          (spit-file dir inner key-read)
          (is (= [(first-line-match reader-file key-read) (first-line-match inner key-read)]
                 (grep-lines {}))))))))

(deftest ^{:stratum 2} handle-context-grep-repeats-a-pattern-java-reads-otherwise-test
  (doseq [[pattern java-reading content line] [["(?P<key>:task/key)" "rejects"]
                                               ["^[[:punct:]]" "reads as other characters"]
                                               ["\\<task/" "reads as `<task/`"]
                                               [":task(?=/key)" "reads, and ripgrep's own engine rejects"]
                                               ["(?i)^i$" "with Unicode classes on also matches to İ and ı"
                                                dotted-and-dotless-i "i"]]]
    (testing (str "given " pattern ", which Java's regex engine " java-reading
                  " → a repeated search finds the file the first one cached")
      (cache/reset-state!)
      (with-source-root
        (fn [dir]
          (let [args     {"pattern" pattern}
                expected [(first-line-match reader-file (or line key-read))]]
            (spit-file dir reader-file (or content key-read))
            (is (= expected (grep-lines args)))
            (is (contains? (:files @cache/cache-state) reader-file)
                "the first search cached the file")
            (is (= expected (grep-lines args)))))))))

(deftest ^{:stratum 2} handle-context-grep-finds-a-cached-file-the-walk-skips-test
  (doseq [[given on-disk cached mtime]
          [["a copy as new as the file" key-read key-read :disk]
           ["a copy recorded before the file changed" key-read other-read early-mtime]
           ["text only the cache holds" nil key-read nil]]]
    (testing (str "given a cached hidden file, " given " → a search finds its line")
      (cache/reset-state!)
      (with-source-root
        (fn [dir]
          (some->> on-disk (spit-file dir hidden-file))
          (swap! cache/cache-state assoc :files {hidden-file cached}
                 :mtimes (cond-> {} mtime (assoc hidden-file (if (= :disk mtime) (.lastModified (io/file dir hidden-file)) mtime))))
          (is (= [(first-line-match hidden-file key-read)] (grep-lines {}))))))))

(deftest ^{:stratum 2} handle-context-grep-finds-a-line-on-disk-and-in-the-cache-test
  (doseq [[file content pattern] cache-and-disk-cases]
    (testing (str "given " file " → its first line is found before and after the file is cached")
      (cache/reset-state!)
      (with-source-root
        (fn [dir]
          (let [args     {"pattern" pattern}
                expected [(first-line-match file (first (str/split-lines content)))]]
            (spit-file dir file content)
            (is (= expected (grep-lines args)) "searched uncached")
            (is (contains? (:files @cache/cache-state) file)
                "the first search cached the file")
            (is (= expected (grep-lines args)) "searched cached")))))))

(deftest ^{:stratum 2} handle-context-grep-of-a-binary-file-test
  (testing "given a path naming a binary file → no matches, not ripgrep's note that it matched"
    (with-source-root
      (fn [dir]
        (spit-file dir binary-file binary-content)
        (is (re-find no-matches (read-text (cache/handle-context-grep {"pattern" key-pattern
                                                                       "path"    binary-file}))))))))

(deftest ^{:stratum 2} handle-context-grep-without-a-pattern-test
  (testing "given no pattern → no matches"
    (with-source-root
      (fn [dir]
        (spit-file dir reader-file key-read)
        (swap! cache/cache-state assoc-in [:files reader-file] key-read)
        (is (re-find no-matches (read-text (cache/handle-context-grep {}))))))))

(deftest ^{:stratum 2} handle-context-grep-repeats-a-glob-search-test
  (testing "given a glob search that cached a file the glob does not match as a whole path → the same search finds it again"
    (with-source-root
      (fn [dir]
        (spit-file dir nested-reader-file key-read)
        (let [expected [(first-line-match nested-reader-file key-read)]]
          (is (= expected (grep-lines {"glob" clj-glob})))
          (is (contains? (:files @cache/cache-state) nested-reader-file))
          (is (= expected (grep-lines {"glob" clj-glob}))))))))

(deftest ^{:stratum 2} handle-context-grep-caches-a-file-once-test
  (testing "given a file cached under its absolute path that a glob search finds on disk → it is not cached again"
    (with-source-root
      (fn [dir]
        (let [absolute (str (io/file dir reader-file))]
          (spit-file dir reader-file key-read)
          (swap! cache/cache-state assoc-in [:files absolute] key-read)
          (is (= [(first-line-match reader-file key-read)] (grep-lines {"glob" clj-glob})))
          (is (= [absolute] (keys (:files @cache/cache-state)))))))))

(deftest ^{:stratum 2} handle-context-grep-caps-its-matches-test
  (testing "given more matching lines than it returns → it returns that many and says how many there were"
    (with-source-root
      (fn [dir]
        (let [total  (inc search/max-grep-results)
              prefix (str reader-file ":")]
          (spit-file dir reader-file (str/join "\n" (repeat total key-read)))
          (let [lines (grep-lines {})
                note  (last lines)]
            (is (= search/max-grep-results (count (butlast lines))))
            (is (every? #(str/starts-with? % prefix) (butlast lines)))
            (is (not (str/starts-with? note prefix)) "the last line is about the rest")
            (is (str/includes? note (str total)))))))))

(use-fixtures :each with-clean-cache)
