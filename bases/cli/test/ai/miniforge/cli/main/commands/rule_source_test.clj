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
(ns ai.miniforge.cli.main.commands.rule-source-test
  "A review whose rule source lies in the repo is refused when the PR
   changes it, on a real repository (`rule-source-fixtures`): the base
   commit holds the rules, and the PR's commit changes them or not."
  (:require
   [babashka.fs :as fs]
   [babashka.process :as process]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.cli.main.commands.pr :as pr]
   [ai.miniforge.cli.main.commands.pr-review.rule-source :as sut]
   [ai.miniforge.cli.main.commands.rule-source-fixtures :as fx]
   [ai.miniforge.cli.main.commands.scan.options :as options]
   [ai.miniforge.cli.main.commands.shared :as shared]
   [ai.miniforge.release-executor.interface :as release]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} a-changed-path-touches-the-rule-path-test
  (doseq [[changed expected] [["standards/miniforge" true] ["standards/miniforge/x.mdc" true]
                              ["standards" true] ["standards/miniforge-old/x.mdc" false]
                              ["src/a.clj" false] ["Standards/Miniforge/x.mdc" true]]]
    (is (= expected (sut/touches? "standards/miniforge" changed)) changed))
  (is (sut/touches? "" "src/a.clj") "every path touches the repo root")
  (testing "a spelling macOS opens as the rule path touches it"
    (doseq [[rel changed] [["standards/miniforge" "\u017Ftandards/miniforge/x.mdc"]  ; long s
                           ["standards/k.mdc" "standards/\u212A.mdc"]                ; Kelvin sign
                           ["r\u00E9gles" "re\u0301gles/x.mdc"]                     ; decomposed é
                           ["strasse" "stra\u00DFe/x.mdc"]                           ; sharp s
                           ["stra\u00DFe" "STRA\u1E9EE/x.mdc"]                      ; capital sharp s
                           ["fix.mdc" "\uFB01x.mdc"]                                ; fi ligature
                           ["\u1FB4" "\u03B1\u0345\u0301/x.mdc"]                   ; marks out of order,
                           ["\u03B1\u0345\u0301" "\u1FB4/x.mdc"]]]                 ; one a letter in upper case
      (is (sut/touches? rel changed) changed)))
  (testing "in a Turkish default locale, where I folds to a dotless i"
    (let [default (java.util.Locale/getDefault)]
      (try
        (java.util.Locale/setDefault (java.util.Locale/forLanguageTag "tr"))
        (is (sut/touches? "standards/miniforge" "standards/MINIFORGE/x.mdc"))
        (finally (java.util.Locale/setDefault default))))))

(deftest ^{:stratum 0} a-rule-path-is-compared-in-git-form-test
  (testing "a Windows path's backslashes become git's slashes"
    (is (= "standards/miniforge/x.mdc" (sut/git-path "\\" "standards\\miniforge\\x.mdc"))))
  (is (= "standards/miniforge" (sut/git-path "/" "standards/miniforge"))))

(deftest ^{:stratum 0} a-review-of-a-pr-that-changes-its-rules-is-refused-test
  (doseq [[label base-extra pr-files rules]
          [["a file under the standards directory" {} {"rules/a.mdc" fx/loosened} {:standards "rules"}]
           ["the named pack" {} {"packs/p.edn" (pr-str {:pack/rules [] :pack/id "loosened"})}
            {:pack "packs/p.edn"}]
           ["the target of a linked standards directory" {"standards" [:link "rules"]}
            {"rules/a.mdc" fx/loosened} {:standards "standards"}]
           ["a linked standards directory pointed elsewhere" {"standards" [:link "rules"]}
            {"standards" [:link "other"]} {:standards "standards"}]
           ["a rule moved out of the standards directory" {"rules/c.mdc" fx/rule-mdc}
            {"rules/a.mdc" nil "other/a.mdc" fx/rule-mdc} {:standards "rules"}]
           ["a rule file under a spelling macOS opens as the standards directory (a long s)" {}
            {"rule\u017F/a.mdc" fx/loosened} {:standards "rules"}]
           ["a rule file whose name git quotes" {"rules/q\"a.mdc" fx/rule-mdc}
            {"rules/q\"a.mdc" fx/loosened} {:standards "rules"}]
           ["a bundled pack read from a file in the repo" {"packs/b.pack.edn" (pr-str {:pack/rules []})}
            {"packs/b.pack.edn" (pr-str {:pack/rules [] :pack/id "loosened"})} {:pack "b"}]
           ["a file the PR adds that shadows the bundled pack of its name"
            {"packs/b.pack.edn" (pr-str {:pack/rules []})}
            {"kubernetes-1.0.0" (pr-str {:pack/rules [] :pack/id "loosened"})} {:pack "kubernetes-1.0.0"}]
           ["a file the PR deletes that shadowed the bundled pack of its name"
            {"packs/b.pack.edn" (pr-str {:pack/rules []})
             "kubernetes-1.0.0" (pr-str {:pack/rules [] :pack/id "strict"})}
            {"kubernetes-1.0.0" nil} {:pack "kubernetes-1.0.0"}]]]
    (testing label
      (fx/with-pr base-extra pr-files
        (fn [root base]
          (with-redefs [options/bundled-pack-url (fn [_] (io/as-url (fs/file root "packs/b.pack.edn")))]
            (let [{:keys [output scans]} (fx/review root base rules)]
              (is (str/includes? output "come from the PR under review"))
              (is (zero? scans) "nothing is scanned"))))))))

(deftest ^{:stratum 0} a-review-of-a-pr-that-re-pins-an-ignored-submodule-is-refused-test
  (fx/with-pr {".gitmodules" "[submodule \"std\"]\n\tpath = std\n\turl = ./std\n\tignore = all\n"
               "std/a.mdc"   fx/rule-mdc}
    {}
    (fn [root _]
      (let [pin! (fn [sha]
                   (fx/git! root "update-index" "--add" "--cacheinfo" (str "160000," sha ",std"))
                   (fx/git! root "commit" "-q" "-m" "pin")
                   (fx/git! root "rev-parse" "HEAD"))
            _    (fx/git! root "rm" "-r" "-q" "--cached" "std")
            base (pin! (apply str (repeat 40 "a")))
            _    (pin! (apply str (repeat 40 "b")))
            {:keys [output scans]} (fx/review root base {:standards "std"})]
        (is (str/includes? output "which changes std;"))
        (is (zero? scans))))))

(deftest ^{:stratum 0} a-review-of-rules-holding-a-link-is-refused-test
  (doseq [[label base-extra link] [["a linked rule file" {"rules/l.mdc" [:link "../other/b.mdc"]} "rules/l.mdc"]
                                   ["a linked directory" {"rules/sub" [:link "../other"]} "rules/sub"]]]
    (testing label
      (fx/with-pr base-extra {"other/b.mdc" fx/loosened}
        (fn [root base]
          (let [{:keys [output scans]} (fx/review root base {:standards "rules"})]
            (is (str/includes? output (str root "/" link " under the rules at")))
            (is (zero? scans))))))))

(deftest ^{:stratum 0} a-review-of-rules-whose-links-loop-is-refused-before-they-compile-test
  (fx/with-pr {"rules/x" [:link "."] "rules/y" [:link "."]} {}
    (fn [root base]
      (let [run    (future (fx/review root base {:standards "rules"}))
            result (deref run 10000 nil)]
        (fx/write! root {"rules/x" nil "rules/y" nil})
        (deref run 60000 nil)
        (is (some? result) "refused within 10 s, not stalled compiling")
        (is (re-find #"/rules/[xy] under the rules at" (:output result)))))))

(deftest ^{:stratum 0} a-bundled-pack-in-a-jar-is-checked-by-its-jar-test
  (fx/with-pr {"packs/packs.jar" "1"} {"packs/packs.jar" "2"}
    (fn [root base]
      (doseq [[label jar refused?] [["a jar the PR changes" (fs/file root "packs/packs.jar") true]
                                    ["a jar outside the repo" (fs/file (fs/temp-dir) "packs.jar") false]]]
        (testing label
          (with-redefs [options/bundled-pack-url
                        (constantly (io/as-url (str "jar:" (.toURI jar) "!/policy_pack/packs/b.pack.edn")))]
            (is (= (str jar) (options/pack-source "no-such-pack")))
            (is (= refused? (some? (sut/pr-rules-refusal root base (options/pack-source "no-such-pack"))))))))))
  (with-redefs [options/bundled-pack-url (constantly (io/as-url "jar:http://example.invalid/x.jar!/b.pack.edn"))]
    (is (nil? (options/pack-source "no-such-pack")) "a jar with no local file"))
  (is (nil? (sut/pr-rules-refusal "/no-such-repo" "origin/main" nil)) "no path, no check"))

(deftest ^{:stratum 0} a-pack-file-is-the-source-before-a-bundled-pack-of-its-name-test
  (let [dir     (str (fs/create-temp-dir {:prefix "pack-source-"}))
        file    (str dir "/kubernetes-1.0.0")
        bundled (str dir "/bundled.pack.edn")]
    (spit file (pr-str {:pack/rules [] :pack/id "file"}))
    (spit bundled (pr-str {:pack/rules [] :pack/id "bundled"}))
    (try
      (with-redefs [options/bundled-pack-url (constantly (io/as-url (fs/file bundled)))]
        (testing "resolve-pack reads the file, so pack-source names it: the check before checkout
                  looks for links on the file that is read"
          (is (= "file" (:pack/id (options/resolve-pack file))))
          (is (= file (options/pack-source file)))))
      (finally (fs/delete-tree dir)))))

(deftest ^{:stratum 0} a-review-of-a-pr-that-leaves-its-rules-runs-test
  (testing "a PR that changes other files, or only the standards a named pack replaces"
    (doseq [[pr-files rules] [[{"src/a.clj" "(ns a2)\n"} {:standards "rules"}]
                              [{"rules/a.mdc" fx/loosened} {:pack "packs/p.edn" :standards "rules"}]]]
      (fx/with-pr {} pr-files
        (fn [root base]
          (is (= 1 (:scans (fx/review root base rules))) (pr-str rules))))))
  (testing "a change the base made after the PR branched is not the PR's"
    (fx/with-pr {} {"src/a.clj" "(ns a2)\n"}
      (fn [root _]
        (let [pr-head (fx/git! root "rev-parse" "HEAD")]
          (fx/git! root "checkout" "-q" "HEAD~1")
          (let [moved (fx/commit! root {"rules/a.mdc" fx/loosened})]
            (fx/git! root "checkout" "-q" pr-head)
            (is (= 1 (:scans (fx/review root moved {:standards "rules"})))))))))
  (testing "rules outside the worktree are not the PR's, though it changes its own"
    (fx/with-pr {} {"rules/a.mdc" fx/loosened}
      (fn [root base]
        (is (nil? (sut/pr-rules-refusal root base (str (fs/temp-dir) "/rules"))))))))

(deftest ^{:stratum 0} a-review-run-from-a-subdirectory-checks-the-whole-worktree-test
  (fx/with-pr {"app/x.clj" "(ns x)\n"} {"rules/a.mdc" fx/loosened}
    (fn [root base]
      (let [{:keys [output scans]} (fx/review root base {:standards "app/../rules"} :from "app")]
        (is (str/includes? output "come from the PR under review"))
        (is (zero? scans)))))
  (testing "a review whose repo path is in no git worktree is refused"
    (is (str/includes? (:anomaly/message (sut/pr-rules-refusal "/no-such-repo" "origin/main"
                                                               (str (fs/temp-dir) "/rules")))
                       "cannot find the git worktree that holds /no-such-repo"))))

(deftest ^{:stratum 0} a-review-run-through-a-link-finds-the-worktree-it-names-test
  (fx/with-pr {"app/x.clj" "(ns x)\n"} {"rules/a.mdc" fx/loosened}
    (fn [root base]
      (let [links (str (fs/create-temp-dir {:prefix "rule-source-link-"}))
            link  (str links "/app")]
        (try
          (fx/write! links {"app" [:link (str root "/app")]})
          (testing "the physical top, and the written one only where it names the same directory"
            (is (= [(str (fs/canonicalize root)) nil] (sut/worktree-roots link)))
            (is (= [(str (fs/canonicalize root)) root] (sut/worktree-roots (str root "/app")))))
          (is (str/includes? (:anomaly/message (sut/pr-rules-refusal link base (str root "/rules")))
                             "come from the PR under review"))
          (finally (fs/delete-tree links)))))))

(deftest ^{:stratum 0} a-link-named-in-another-case-is-in-the-worktree-test
  (let [dir (str (fs/create-temp-dir {:prefix "rule-source-case-"}))]
    (try
      (fx/write! dir {"outside.edn" "{}" "Repo/p.edn" [:link (str dir "/outside.edn")]})
      (when (fs/exists? (str dir "/rEPO")) ; a case-insensitive filesystem, such as macOS's default
        (testing "a path spelled in another case reaches the link in the worktree, not past it"
          (is (str/ends-with? (str (sut/linked-ancestor (str (fs/canonicalize (str dir "/Repo"))) (str dir "/rEPO/p.edn")))
                              "/rEPO/p.edn"))))
      (finally (fs/delete-tree dir)))))

(deftest ^{:stratum 0} a-review-of-rules-reached-through-a-link-in-the-worktree-is-refused-test
  (fx/with-pr {"strict/a.mdc" fx/rule-mdc "loose/a.mdc" fx/rule-mdc
               "selector" [:link "strict"] "std" [:link "selector"]}
    {"selector" [:link "loose"]}
    (fn [root base]
      (let [{:keys [output scans]} (fx/review root base {:standards "std"})]
        (is (str/includes? output (str "goes through " (fs/canonicalize root) "/std, a link")))
        (is (zero? scans))))))

;; A file outside the repo stands in for `/dev/zero` or a FIFO: the test
;; counts reads, so a check that came too late reads a small file, not
;; one without end.
(deftest ^{:stratum 0} rules-the-pr-links-elsewhere-are-refused-before-they-are-read-test
  (let [outside (str (fs/create-temp-dir {:prefix "rule-source-outside-"}))
        pack    (str outside "/p.edn")
        reads   (atom [])
        read!   (fn [kind] (fn [& _] (swap! reads conj kind) nil))]
    (fx/write! outside {"p.edn" (pr-str {:pack/rules []}) "std/a.mdc" fx/rule-mdc})
    (try
      (doseq [[label base-extra pr-files rules expected]
              [["a pack the PR replaces with a link" {} {"packs/p.edn" [:link pack]}
                {:pack "packs/p.edn"} "come from the PR under review"]
               ["a pack reached through a link on the base" {"packs/p.edn" [:link pack]} {}
                {:pack "packs/p.edn"} ", a link in the PR's worktree"]
               ["standards the PR adds as a link" {} {"std" [:link (str outside "/std")]}
                {:standards "std"} "come from the PR under review"]]]
        (testing label
          (fx/with-pr base-extra pr-files
            (fn [root base]
              (reset! reads [])
              (with-redefs [options/resolve-pack          (read! :pack)
                            options/standards-dir-refusal (read! :standards)]
                (let [{:keys [output scans]} (fx/review root base rules)]
                  (is (str/includes? output expected))
                  (is (= [] @reads) "refused before the rules are read")
                  (is (zero? scans)))
                ;; By path, and by URL with a --repo but no --base, which reviews the working directory
                (doseq [opts (when (:pack rules) [{:repo root :base base} {:url "https://github.com/o/r/pull/7" :repo outside}])]
                  (let [exits  (atom [])
                        output (with-out-str
                                 (binding [*err* *out*]
                                   (with-redefs-fn {#'shared/exit! #(swap! exits conj %) #'pr/working-dir (constantly root)
                                                    #'pr/gh-pr-base-ref (constantly nil) #'pr/gh-pr-head-sha (constantly nil)}
                                     #(pr/pr-review-cmd (assoc opts :pack (str root "/" (:pack rules)))))))]
                    (testing (str ", and the command's check before checkout reads nothing either " (keys opts))
                      (is (= [[] [1]] [@reads @exits]))
                      (is (str/includes? output ", a link in the PR's worktree"))))))))))
      (finally (fs/delete-tree outside)))))

(deftest ^{:stratum 0} a-review-run-from-a-git-hook-reads-the-pr-repository-test
  (fx/with-pr {} {"packs/p.edn" (pr-str {:pack/rules [] :pack/id "loosened"})}
    (fn [root base]
      (let [other (str (fs/create-temp-dir {:prefix "rule-source-hook-"}))
            hook  (assoc (release/without-repository-env (System/getenv))
                         "GIT_DIR" (str other "/.git") "GIT_WORK_TREE" other
                         "GIT_INDEX_FILE" (str other "/.git/index"))
            sh    process/sh]
        (try
          (fx/git! other "init" "-q")
          (fx/git! other "commit" "-q" "--allow-empty" "-m" "hook repository")
          (testing "a git child that inherits the hook's GIT_DIR would read the hook's repository"
            (with-redefs [process/sh            (fn [& args]
                                                  (let [[opts & cmd] (if (map? (first args)) args (cons {} args))]
                                                    (apply sh (cond-> opts (not (contains? opts :env)) (assoc :env hook))
                                                           cmd)))
                          release/local-git-env (fn [] (release/without-repository-env hook))]
              (let [{:keys [output scans]} (fx/review root base {:pack "packs/p.edn"})]
                (is (str/includes? output "come from the PR under review"))
                (is (zero? scans)))))
          (finally (fs/delete-tree other)))))))

(deftest ^{:stratum 0} a-review-that-cannot-list-the-pr-changes-is-refused-test
  (fx/with-pr {} {"src/a.clj" "(ns a2)\n"}
    (fn [root _]
      (let [{:keys [output scans]} (fx/review root "no-such-ref" {:standards "rules"})]
        (is (str/includes? output "cannot list the files the PR changes against no-such-ref"))
        (is (zero? scans))))))
