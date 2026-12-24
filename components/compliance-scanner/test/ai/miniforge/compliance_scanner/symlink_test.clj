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
(ns ai.miniforge.compliance-scanner.symlink-test
  "A file reached through a symbolic link is neither scanned nor patched:
   the link can point outside the repo. The fixture repo commits a regular
   file, a root-level `linked.clj -> ../outside.clj`, and `sub/inner.clj`,
   whose directory the working tree then replaces with a link to a
   directory outside the repo. Each of the three files holds a violation.
   The last test puts a link in place of a file, or of a directory above
   it, after the check, as a race would. The first puts a FIFO, in the
   repo-write fixture, at the path each read and write is given."
  (:require [clojure.test :refer [deftest is testing]]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.java.shell :as shell]
            [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.compliance-scanner.interface :as scanner]
            [ai.miniforge.compliance-scanner.execute-git :as git]
            [ai.miniforge.compliance-scanner.execute-patch :as execute-patch]
            [ai.miniforge.compliance-scanner.repo-write-fixtures :as fx]
            [ai.miniforge.compliance-scanner.scan :as scan]
            [ai.miniforge.compliance-scanner.symlink :as symlink])
  (:import [java.nio.file FileVisitOption Files Path]
           [java.nio.file.attribute FileAttribute]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private source
  "(ns x)\n(defn t [m] (or (:timeout m) 5000))\n")

(def ^{:stratum 0} ^:private every-file-pack
  "The Dewey-210 fixture rule with no `:file-globs`, so it covers every
   path, root-level ones included."
  (-> (edn/read-string (slurp (io/resource "test-fixtures/clojure-210-pack.edn")))
      (update-in [:pack/rules 0 :rule/applies-to] dissoc :file-globs)))

(defn- ^{:stratum 0} task
  "A plan task fixing the violation in `file`."
  [file]
  {:task/id (random-uuid) :task/deps #{} :task/file file :task/rule-id :std/clojure
   :task/violations [{:rule/id :std/clojure :rule/category "210" :rule/title "Nil-safe map access"
                      :file file :line 2 :current "(or (:timeout m) 5000)"
                      :suggested "(get m :timeout 5000)" :auto-fixable? true}]})

(deftest ^{:stratum 0} a-fifo-is-refused-and-never-opened-test
  (fx/with-fixture
    (fn [{:keys [repo]}]
      (if-not (fx/fifo! repo "probe")
        (println "a-fifo-is-refused-and-never-opened-test: skipped, no mkfifo")
        (doseq [[f & more] [[#'symlink/read-in-repo] [#'symlink/read-exact-in-repo] [#'symlink/write-in-repo! "text"]
                            [#'symlink/create-in-repo! "text"] [#'symlink/create-refusal]]]
          (let [rel (str "pipe-" (:name (meta f)))]
            (fx/fifo! repo rel)
            (is (= :not-regular (get-in (fx/within-deadline (str (io/file repo rel)) #(apply f repo rel more))
                                        [:anomaly/data :reason]))
                (str f))))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} with-fixture
  "Call `f` with `{:repo <path> :outside [<Path> ...]}`, the outside paths
   being the two files the links reach. Git runs with no host config or
   inherited GIT_* variable. The tree is deleted without following links."
  [f]
  (let [no-attrs (make-array FileAttribute 0)
        base     (Files/createTempDirectory "cs-symlink" no-attrs)
        repo     (.resolve base "repo")
        outside  [(.resolve base "outside.clj") (.resolve base "outside-dir/inner.clj")]
        env      {"PATH" (System/getenv "PATH") "HOME" (str base) "XDG_CONFIG_HOME" (str base)
                  "GIT_CONFIG_NOSYSTEM" "1" "GIT_CONFIG_GLOBAL" "/dev/null"}
        git-in   #(apply shell/sh "git" "-c" "user.email=t@t" "-c" "user.name=T"
                         (concat %& [:dir (str repo) :env env]))]
    (try
      (doseq [p (into outside [(.resolve repo "regular.clj") (.resolve repo "sub/inner.clj")])]
        (Files/createDirectories (.getParent ^Path p) no-attrs)
        (spit (.toFile ^Path p) source))
      (Files/createSymbolicLink (.resolve repo "linked.clj") (.toPath (io/file "../outside.clj")) no-attrs)
      (git-in "init" "-q" "--template=")
      (git-in "commit" "-q" "--allow-empty" "-m" "base")
      (git-in "add" ".")
      (git-in "commit" "-q" "-m" "files")
      (Files/delete (.resolve repo "sub/inner.clj"))
      (Files/delete (.resolve repo "sub"))
      (Files/createSymbolicLink (.resolve repo "sub") (.toPath (io/file "../outside-dir")) no-attrs)
      (f {:repo (str repo) :outside outside})
      (finally
        (with-open [paths (Files/walk base (make-array FileVisitOption 0))]
          (run! #(Files/deleteIfExists %) (reverse (vec (iterator-seq (.iterator paths))))))))))

(defn- ^{:stratum 1} execute-recording
  "Run `execute!` on a plan fixing `files`, with the tree clean, HEAD taken
   to track every file, and git and gh recorded rather than run. Returns `{:result <execute! result> :calls [[<arg> ...] ...]}`."
  [repo files]
  (let [calls (atom [])]
    (with-redefs [git/clean-tree?           (constantly true)
                  git/reset-to-origin-main! (constantly true)
                  git/create-rule-branch!   (constantly true)
                  git/in-head?              (constantly true)
                  git/start-ref             (fn [_] [:branch "main"])
                  git/return-to!            (fn [& _] true)
                  git/git!                  (fn [_ & args] (swap! calls conj (vec args)) {:exit 0 :out ""})
                  shell/sh                  (fn [& args] (swap! calls conj (vec args))
                                              {:exit 0 :out "https://example.invalid/pull/1\n"})]
      {:result (scanner/execute! {:dag-tasks (mapv task files)} repo)
       :calls  @calls})))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} linked-files-are-skipped-not-scanned-test
  (with-fixture
    (fn [{:keys [repo]}]
      (let [skipped [{:path "linked.clj" :reason :symlink} {:path "sub/inner.clj" :reason :symlink}]]
        (testing "scan-repo reads only the regular file and lists both linked ones"
          (let [result (scan/scan-repo repo repo {:rules #{:std/clojure} :pack every-file-pack})]
            (is (= #{"regular.clj"} (set (map :file (:violations result)))))
            (is (= skipped (:files-skipped result)))
            (is (= 1 (:files-scanned result)) "a skipped file is not counted as scanned")))
        (testing "pr-review carries the same list"
          (let [result (scanner/pr-review repo repo {:base-ref "HEAD~1" :rules #{:std/clojure}
                                                     :pack every-file-pack})]
            (is (= #{"regular.clj"} (set (map :file (:pr-review/classified result)))))
            (is (= skipped (:pr-review/files-skipped result)))))))))

(deftest ^{:stratum 2} execute-refuses-linked-files-test
  (with-fixture
    (fn [{:keys [repo outside]}]
      (let [before (mapv #(vec (Files/readAllBytes %)) outside)
            {:keys [result calls]} (execute-recording repo ["linked.clj" "regular.clj" "sub/inner.clj"])]
        (testing "the files the links reach are byte-identical"
          (is (= before (mapv #(vec (Files/readAllBytes %)) outside))))
        (testing "the regular file is patched, staged and counted"
          (is (= "(ns x)\n(defn t [m] (get m :timeout 5000))\n" (slurp (io/file repo "regular.clj"))))
          (is (= 1 (:files-changed result)))
          (is (= 1 (count (:prs result))) "the one rule opened one PR")
          (is (= ["regular.clj"] (filterv #{"regular.clj" "linked.clj" "sub/inner.clj"}
                                          (first (filter #(some #{"add"} (take 2 %)) calls))))))
        (testing "the result names each refused file"
          (is (every? anomaly/anomaly? (:files-refused result)))
          (is (= ["linked.clj" "sub/inner.clj"]
                 (mapv #(get-in % [:anomaly/data :file]) (:files-refused result)))))))))

(deftest ^{:stratum 2} execute-with-every-file-refused-opens-no-pr-test
  (doseq [file ["sub/inner.clj" "linked.clj"]]
    (testing (str "a plan fixing only " file)
      (with-fixture
        (fn [{:keys [repo outside]}]
          (let [before (mapv #(vec (Files/readAllBytes %)) outside)
                {:keys [result calls]} (execute-recording repo [file])]
            (is (= before (mapv #(vec (Files/readAllBytes %)) outside)))
            (is (= [] calls) "no add, commit, push or gh call")
            (is (= [] (:prs result)) "a rule that opened no PR is not listed as one")
            (is (= 0 (:files-changed result)))
            (is (= [file] (mapv #(get-in % [:anomaly/data :file]) (:files-refused result))))))))))

(deftest ^{:stratum 2} a-dangling-link-is-refused-as-a-link-test
  (with-fixture
    (fn [{:keys [repo]}]
      (let [files   ["dangling.clj" "gone-dir/inner.clj"]
            refused #(mapv (juxt :file :reason) (map :anomaly/data %))]
        (doseq [[link target] [["dangling.clj" "../gone.clj"] ["gone-dir" "../gone-dir"]]]
          (Files/createSymbolicLink (.toPath (io/file repo link)) (.toPath (io/file target))
                                    (make-array FileAttribute 0)))
        (testing "a dangling link at the file, or at a directory above it, is refused as a link"
          (let [{:keys [result calls]} (execute-recording repo files)]
            (is (= [] calls) "no add, commit, push or gh call")
            (is (= (mapv vector files [:symlink :symlink]) (refused (:files-refused result))))))
        (testing "so is a write to either"
          (is (= (mapv vector files [:symlink :symlink])
                 (refused (map #(symlink/write-in-repo! repo % "x") files)))))
        (is (not-any? #(.exists (io/file repo %)) ["../gone.clj" "../gone-dir"])
            "nothing is made where the links point")))))

(deftest ^{:stratum 2} a-link-put-in-after-the-check-is-not-read-or-written-test
  (with-fixture
    (fn [{:keys [repo outside]}]
      (let [before    (mapv #(vec (Files/readAllBytes %)) outside)
            unchanged #(is (= before (mapv (fn [p] (vec (Files/readAllBytes p))) outside)))
            fix       (:task/violations (task "regular.clj"))
            relink!   (fn [rel target & inside]
                        (doseq [f (concat inside [rel])] (Files/delete (.toPath (io/file repo f))))
                        (Files/createSymbolicLink (.toPath (io/file repo rel)) (.toPath (io/file target))
                                                  (make-array FileAttribute 0)))
            read-then (fn [& relink-args]
                        (let [read-file symlink/read-exact-in-repo]
                          (fn [root path] (let [content (read-file root path)] (apply relink! relink-args) content))))
            refused   (fn [file result]
                        (is (anomaly/anomaly? result))
                        (is (= [file :symlink] ((juxt :file :reason) (:anomaly/data result))))
                        (unchanged))]
        (with-redefs [symlink/symlinked? (constantly false)]
          (testing "with the first check missing both links, the scan's read still reads neither"
            (let [result (scan/scan-repo repo repo {:rules #{:std/clojure} :pack every-file-pack})]
              (is (= #{"regular.clj"} (set (map :file (:violations result)))))))
          (testing "the patch's read refuses a link at the file or at a directory above it"
            (refused "linked.clj" (execute-patch/patch-file! repo "linked.clj" fix))
            (refused "sub/inner.clj" (execute-patch/patch-file! repo "sub/inner.clj" fix)))
          (testing "a link put in between the read and the write, at the file or at a directory
                    above it, is refused by the write"
            (with-redefs [symlink/read-exact-in-repo (read-then "regular.clj" "../outside.clj")]
              (refused "regular.clj" (execute-patch/patch-file! repo "regular.clj" fix)))
            (io/make-parents (io/file repo "d/inner.clj"))
            (spit (io/file repo "d/inner.clj") source)
            (with-redefs [symlink/read-exact-in-repo (read-then "d" "../outside-dir" "d/inner.clj")]
              (refused "d/inner.clj" (execute-patch/patch-file! repo "d/inner.clj" fix))))
          (testing "any other I/O error is a :fault anomaly, not reported as a link"
            (let [result (execute-patch/patch-file! repo "missing.clj" fix)]
              (is (= [:fault "missing.clj" :io-error]
                     [(:anomaly/type result) (:file (:anomaly/data result)) (:reason (:anomaly/data result))])))))))))
