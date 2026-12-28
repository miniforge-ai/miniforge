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
(ns fmt-test
  "The cljfmt tasks: which files they format, how a staged file is fixed
   or only checked, and that the pinned cljfmt reads .cljfmt.edn."
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [fmt]
            [lint]
            [task-messages :as msg]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private formatted-source
  "A namespace as .cljfmt.edn formats it: try+ and let-ok bodies indented
   like try and let. cljfmt's defaults indent both as function calls, so
   this passes the check only with the repository's settings read."
  (str "(ns sample\n"
       "  (:require [ai.miniforge.anomaly.interface :as anomaly]))\n"
       "\n"
       "(defn f [x]\n"
       "  (try+\n"
       "    (anomaly/let-ok [y x]\n"
       "      y)\n"
       "    (catch Object _ nil)))\n"))

(defn ^{:stratum 0} ^:private unindented
  "SOURCE with every line's indentation removed."
  [source]
  (str/replace source #"(?m)^ +" ""))

(defn ^{:stratum 0} ^:private exits-in-turn
  "A `p/shell` stand-in: records each run's arguments in CALLS and exits
   with the entry of EXITS for that run, 0 past their end."
  [calls exits]
  (fn [_opts & args]
    (let [run (count @calls)]
      (swap! calls conj (vec args))
      {:exit (get exits run 0)})))

(defn ^{:stratum 0} ^:private recording-cljfmt
  "A `fmt/cljfmt` stand-in: records [mode paths] in CALLS and exits with
   the entry of EXITS for that mode, 0 when it has none."
  [calls exits]
  (fn [mode paths]
    (swap! calls conj [mode (vec paths)])
    (get exits mode 0)))

(defn ^{:stratum 0} ^:private recording-restage
  "A `fmt/restage` stand-in: records [:restage paths] in CALLS, exits 0."
  [calls]
  (fn [paths]
    (swap! calls conj [:restage (vec paths)])
    0))

(defn ^{:stratum 0} ^:private recording-copy-index
  "A `fmt/copy-index` stand-in: records [:copy-index paths] in CALLS and
   returns each path under index/."
  [calls]
  (fn [_repo _dir paths]
    (swap! calls conj [:copy-index (vec paths)])
    (mapv #(str "index/" %) paths)))

(defn ^{:stratum 0} ^:private git!
  "Run git in REPO with ARGS; throws when it fails."
  [repo & args]
  (apply p/shell {:dir (str repo) :out :string} "git" args))

(defn ^{:stratum 0} ^:private returned-and-printed
  "Call F; return what it returned, as :result, and what it printed, as :out."
  [f]
  (let [result (volatile! nil)
        out    (with-out-str (vreset! result (f)))]
    {:result @result :out out}))

(deftest ^{:stratum 0} test-clj-sources-are-cljfmt-files-outside-vendored-configs
  (testing "given mixed paths → cljfmt's source extensions, without library-shipped clj-kondo configs"
    (is (= ["a.clj" "b.cljs" "c.cljc" "d.cljx" "e.bb" ".clj-kondo/hooks/h.clj"]
           (fmt/clj-sources ["a.clj" "b.cljs" "c.cljc" "d.cljx" "e.bb" "bb.edn" "README.md"
                             ".cljfmt.edn" ".clj-kondo/hooks/h.clj"
                             ".clj-kondo/imports/lib/hooks.clj"])))))

(deftest ^{:stratum 0} test-tracked-files-reads-the-listing-nul-separated
  (testing "given a non-ASCII path → listed as it is, not quoted"
    (let [args (atom nil)]
      (with-redefs [p/shell (fn [_opts & a] (reset! args a) {:out "src/caf\u00e9.clj\u0000a.clj\u0000"})]
        (is (= ["src/caf\u00e9.clj" "a.clj"] (fmt/tracked-files))))
      (is (= ["git" "ls-files" "-z"] @args)))))

(deftest ^{:stratum 0} test-a-failed-git-listing-throws-instead-of-listing-nothing
  (testing "given git fails (no repository) → the staged, tracked and unstaged listings throw"
    (fs/with-temp-dir [dir {:prefix "fmt-test-no-repo-"}]
      (let [shell p/shell]
        (with-redefs [p/shell (fn [opts & args] (apply shell (assoc opts :dir (str dir) :err :string) args))]
          (is (thrown? clojure.lang.ExceptionInfo (fmt/staged-files)))
          (is (thrown? clojure.lang.ExceptionInfo (fmt/tracked-files)))
          (is (thrown? clojure.lang.ExceptionInfo (lint/unstaged-files))))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-restage-stages-the-path-named-and-not-a-glob-match
  (testing "given a[1].clj to re-stage and an unstaged edit in a1.clj → only a[1].clj is staged"
    (fs/with-temp-dir [repo {:prefix "fmt-test-repo-"}]
      (git! repo "init" "-q")
      (spit (str (fs/path repo "a1.clj")) "(ns a1)\n")
      (spit (str (fs/path repo "a[1].clj")) "(ns b)\n")
      (git! repo "add" "--" "a1.clj" "a[1].clj")
      (git! repo "-c" "user.name=test" "-c" "user.email=test@example.invalid" "commit" "-q" "-m" "add both")
      (spit (str (fs/path repo "a1.clj")) ";; unstaged\n" :append true)
      (spit (str (fs/path repo "a[1].clj")) ";; formatted\n" :append true)
      (let [shell p/shell]
        (with-redefs [p/shell (fn [opts & args] (apply shell (assoc opts :dir (str repo)) args))]
          (is (= 0 (fmt/restage ["a[1].clj"])))))
      (is (= "a[1].clj\n" (:out (git! repo "diff" "--cached" "--name-only")))))))

(deftest ^{:stratum 1} test-staged-files-lists-a-renamed-file-by-its-new-path
  (testing "given a file renamed and edited, both staged → listed by its new path"
    (fs/with-temp-dir [repo {:prefix "fmt-test-repo-"}]
      (git! repo "init" "-q")
      (spit (str (fs/path repo "a.clj")) "(ns a)\n\n(defn f [x]\n  (inc x))\n\n(defn g [y]\n  (dec y))\n")
      (git! repo "add" "a.clj")
      (git! repo "-c" "user.name=test" "-c" "user.email=test@example.invalid" "commit" "-q" "-m" "add a")
      (git! repo "mv" "a.clj" "b.clj")
      (spit (str (fs/path repo "b.clj")) "(defn h [z]\n(str z))\n" :append true)
      (git! repo "add" "b.clj")
      (let [shell p/shell]
        (with-redefs [p/shell (fn [opts & args] (apply shell (assoc opts :dir (str repo)) args))]
          (is (= ["b.clj"] (fmt/staged-files))))))))

(deftest ^{:stratum 1} test-copy-index-copies-staged-content-not-the-working-tree
  (testing "given a file changed after staging → the copy holds the staged content, under the same path"
    (fs/with-temp-dir [repo {:prefix "fmt-test-repo-"}]
      (fs/with-temp-dir [out {:prefix "fmt-test-index-"}]
        (git! repo "init" "-q")
        (fs/create-dirs (fs/path repo "sub"))
        (spit (str (fs/path repo "sub/s.clj")) "(ns staged)\n")
        (git! repo "add" "sub/s.clj")
        (spit (str (fs/path repo "sub/s.clj")) "(ns working-tree)\n")
        (let [copies (fmt/copy-index (str repo) out ["sub/s.clj"])]
          (is (= [(str (fs/path out "sub/s.clj"))] copies))
          (is (= "(ns staged)\n" (slurp (first copies))))
          (is (= "(ns working-tree)\n" (slurp (str (fs/path repo "sub/s.clj"))))))))))

(defn ^{:stratum 1} ^:private staged-run
  "Run `fmt/clj-staged` over STAGED, of which DIRTY also have unstaged
   changes, with cljfmt exiting by mode as EXITS says. Returns its :result,
   its :out, and the cljfmt and restage :calls it made."
  [staged dirty exits]
  (let [calls (atom [])]
    (with-redefs [fmt/staged-files    (constantly staged)
                  lint/unstaged-files (constantly (set dirty))
                  fmt/cljfmt          (recording-cljfmt calls exits)
                  fmt/restage         (recording-restage calls)
                  fmt/copy-index      (recording-copy-index calls)]
      (assoc (returned-and-printed fmt/clj-staged) :calls @calls))))

(deftest ^{:stratum 1} test-run-batched-splits-paths-and-keeps-the-worst-exit
  (testing "given five paths in batches of two → three runs, and the highest exit"
    (let [calls (atom [])]
      (with-redefs [p/shell (exits-in-turn calls [0 2 1])]
        (is (= 2 (fmt/run-batched ["tool"] 2 ["a" "b" "c" "d" "e"]))))
      (is (= [["tool" "a" "b"] ["tool" "c" "d"] ["tool" "e"]] @calls))))
  (testing "given no paths → no run, exit 0"
    (let [calls (atom [])]
      (with-redefs [p/shell (exits-in-turn calls [])]
        (is (= 0 (fmt/run-batched ["tool"] 2 []))))
      (is (empty? @calls)))))

(deftest ^{:stratum 1} test-clj-all-runs-cljfmt-over-tracked-clojure-files
  (testing "given tracked files → cljfmt runs over the Clojure ones; nil when it exits 0, else its exit"
    (doseq [[exit expected] [[0 nil] [1 1]]]
      (let [calls (atom [])]
        (with-redefs [fmt/tracked-files (constantly ["a.clj" "bb.edn"])
                      fmt/cljfmt        (recording-cljfmt calls {:check exit})]
          (is (= expected (:result (returned-and-printed #(fmt/clj-all :check))))))
        (is (= [[:check ["a.clj"]]] @calls))))))

(deftest ^{:stratum 1} test-pinned-cljfmt-formats-with-the-repository-settings
  (testing "given a file indented as .cljfmt.edn says → :check passes; unindented → :check fails, :fix restores it"
    (fs/with-temp-dir [dir {:prefix "fmt-test-"}]
      (let [formatted (str (fs/path dir "formatted.clj"))
            broken    (str (fs/path dir "broken.clj"))]
        (spit formatted formatted-source)
        (spit broken (unindented formatted-source))
        (is (= 0 (fmt/cljfmt :check [formatted])))
        (is (= 1 (fmt/cljfmt :check [broken])))
        (is (= 0 (fmt/cljfmt :fix [broken])))
        (is (= formatted-source (slurp broken)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-clj-staged-fixes-whole-files-and-checks-partly-staged-ones
  (testing "given a fully and a partly staged file → the first is fixed and re-staged, the second's staged content only checked"
    (let [{:keys [result calls out]} (staged-run ["whole.clj" "partly.clj" "notes.md"] ["partly.clj"] {})]
      (is (nil? result))
      (is (= [[:fix ["whole.clj"]] [:restage ["whole.clj"]]
              [:copy-index ["partly.clj"]] [:check ["index/partly.clj"]]]
             calls))
      (is (str/includes? out (msg/t :fmt/partially-staged-check-only))))))

(deftest ^{:stratum 2} test-clj-staged-fails-the-commit-on-an-unformatted-partly-staged-file
  (testing "given cljfmt's check exits 1 → clj-staged returns 1 and says what to run"
    (let [{:keys [result out]} (staged-run ["partly.clj"] ["partly.clj"] {:check 1})]
      (is (= 1 result))
      (is (str/includes? out (msg/t :fmt/clj-staged-failed {:exit 1}))))))
