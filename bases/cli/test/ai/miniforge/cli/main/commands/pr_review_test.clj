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
(ns ai.miniforge.cli.main.commands.pr-review-test
  "Tests for `run-pr-review!` when the review fails because its scan
   refused a rule, and when its scan skipped a file; and for `--standards`
   and `--pack` in `pr review` and `pr review-monitor`: the default, a
   named path that is not a directory, and a pack that cannot be found or
   read or is not a pack, checked before checkout and again by the review;
   and the exit code of a review whose scan refused a rule, and of each
   failure of the by-path and URL flows, including a review it could not
   post. The review's default standards path is a temp directory holding
   one rule (`with-one-rule-default`), so a test that names no pack or
   standards does not depend on the checkout's own standards."
  (:require
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is testing use-fixtures]]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.cli.main :as main]
   [ai.miniforge.cli.main.commands.pr :as pr]
   [ai.miniforge.cli.main.commands.pr-review :as sut]
   [ai.miniforge.cli.main.commands.pr-review.render :as render]
   [ai.miniforge.cli.main.commands.pr-review-monitor :as monitor]
   [ai.miniforge.cli.main.commands.shared :as shared]
   [ai.miniforge.compliance-scanner.interface :as scanner]
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.interface :as pr-lifecycle])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private shipped-default
  "The review's default standards path, read before `with-one-rule-default`
   replaces it."
  @#'sut/default-standards-path)

(defn- ^{:stratum 0} with-one-rule-default
  "Run `f` with the review's default standards path at a temp directory
   holding one rule, deleted afterwards."
  [f]
  (let [dir (.toFile (Files/createTempDirectory "review-standards" (make-array FileAttribute 0)))]
    (try
      (spit (io/file dir "rule.mdc") "---\ndewey: \"001\"\n---\nBody")
      (with-redefs [sut/default-standards-path (str dir)]
        (f))
      (finally
        (doseq [file (reverse (file-seq dir))] (.delete file))))))

(defn- ^{:stratum 0} empty-repo
  "A new empty temp directory to pass as a review's repo, deleted when the
   JVM exits. Not the system temp directory: it holds the default
   standards of `with-one-rule-default`, and rules inside the repo are
   checked against the PR's changes, which git cannot list there."
  []
  (str (doto (.toFile (Files/createTempDirectory "review-repo" (make-array FileAttribute 0)))
         .deleteOnExit)))

(deftest ^{:stratum 0} run-pr-review-reports-refused-rule-test
  (testing "a review whose scan refused a rule prints the rule, its reason and the
            failure, prints no summary, posts nothing, and returns the anomaly"
    (let [refusal (anomaly/anomaly :invalid-input
                                   "rule :std/x has :exclude-globs pattern 'vendor/{a,b'"
                                   {:rule/id :std/x})
          failed  (anomaly/anomaly :invalid-input
                                   "Scan incomplete: 1 rule(s) refused and not run"
                                   {:rules-refused [refusal]})
          posts   (atom 0)
          result  (atom nil)
          output  (with-out-str
                    (binding [*err* *out*]
                      (with-redefs [scanner/pr-review         (fn [& _] failed)
                                    pr-lifecycle/post-review! (fn [& _] (swap! posts inc))]
                        (reset! result (sut/run-pr-review! "/repo" {:base-ref  "origin/main"
                                                                    :post?     true
                                                                    :pr-number 1
                                                                    :commit-id "abc"})))))]
      (is (= failed @result))
      (is (re-find #"x: refused — rule :std/x has :exclude-globs pattern 'vendor/\{a,b'" output))
      (is (re-find #"pr-review failed: Scan incomplete: 1 rule\(s\) refused" output))
      (is (not (re-find #"policy-review:" output)))
      (is (zero? @posts)))))

(deftest ^{:stratum 0} run-pr-review-prints-each-skipped-file-test
  (testing "a file the review's scan did not read is printed after the summary"
    (let [result {:pr-review/comments      []
                  :pr-review/files-skipped [{:path "linked.clj" :reason :symlink}]
                  :pr-review/summary       {:total 0 :auto-fixable 0 :needs-review 0
                                            :files-affected 0 :rules-violated 0}}
          output (with-out-str
                   (binding [*err* *out*]
                     (with-redefs [scanner/pr-review (fn [& _] result)]
                       (sut/run-pr-review! "/repo" {:base-ref "origin/main"}))))]
      (is (re-find #"policy-review: 0 violations" output))
      (is (re-find #"Not scanned \(symlink\): linked\.clj" output)))))

(deftest ^{:stratum 0} review-specs-give-standards-no-default-test
  (testing "neither spec sets a --standards value, so each command can tell a named path from none"
    (doseq [cmds [["pr" "review"] ["pr" "review-monitor"]]]
      (let [spec (:spec (first (filter #(= cmds (:cmds %)) main/dispatch-table)))]
        (is (contains? spec :standards) cmds)
        (is (not (contains? (:standards spec) :default)) cmds)))))

(defn- ^{:stratum 0} run-review-cmd
  "Run review command `cmd` on `opts` with exits recorded and the review,
   checkout and PR listing stubbed. Returns `{:calls [:review | :checkout |
   :list ...] :exits [<code> ...] :output <stdout and stderr>}`."
  [cmd opts]
  (let [calls (atom []) exits (atom [])
        output (with-out-str
                 (binding [*err* *out*]
                   (with-redefs [shared/exit!              #(swap! exits conj %)
                                 sut/run-pr-review!        (fn [& _] (swap! calls conj :review))
                                 pr-lifecycle/parse-pr-url (fn [_] (swap! calls conj :checkout) {})
                                 pr-lifecycle/poll-open-prs (fn [& _] (swap! calls conj :list) {})]
                     (cmd opts))))]
    {:calls @calls :exits @exits :output output}))

(deftest ^{:stratum 0} run-pr-review-checks-its-rule-sources-again-test
  (let [scanned (atom 0)
        run     (fn [opts]
                  (let [result (atom nil)
                        output (with-out-str
                                 (binding [*err* *out*]
                                   (with-redefs [scanner/pr-review
                                                 (fn [& _]
                                                   (swap! scanned inc)
                                                   {:pr-review/comments []
                                                    :pr-review/summary  {:total 0 :auto-fixable 0 :needs-review 0
                                                                         :files-affected 0 :rules-violated 0}})]
                                     (reset! result (sut/run-pr-review! "/repo" (assoc opts :base-ref "origin/main"))))))]
                    {:result @result :output output}))
        file    (fn [content]
                  (let [f (doto (java.io.File/createTempFile "review-pack" ".edn") (.deleteOnExit))]
                    (spit f content)
                    (.getPath f)))]
    (testing "a pack file that now holds nil is printed and returned as the refusal"
      (let [{:keys [result output]} (run {:pack (file "nil")})]
        (is (= :anomalies.scan/pack-invalid (:anomaly/subtype result)))
        (is (re-find #"is not a map with a :pack/rules list" output))))
    (testing "a pack file that does not parse is refused with the file named"
      (let [path (file "{:pack/rules [")
            {:keys [result output]} (run {:pack path})]
        (is (= :anomalies.scan/edn-parse-error (:anomaly/subtype result)))
        (is (re-find (re-pattern (str "Failed to parse EDN from \\Q" path "\\E")) output))))
    (testing "a named standards path that is not a directory is refused the same way"
      (let [{:keys [result output]} (run {:standards (str "/no-such-standards-" (random-uuid))})]
        (is (= :anomalies.scan/standards-not-found (:anomaly/subtype result)))
        (is (re-find #"is not a directory" output))))
    (testing "none of them was scanned"
      (is (zero? @scanned)))
    (testing "with a usable pack and no named path the review scans"
      (run {:pack (file (pr-str {:pack/rules []}))})
      (is (= 1 @scanned)))))

(deftest ^{:stratum 0} pr-review-exits-1-on-a-refusal-from-the-review-test
  (testing "by path, a pack file that does not parse exits 1, and nothing is scanned"
    (let [f       (doto (java.io.File/createTempFile "path-pack" ".edn") (.deleteOnExit))
          scanned (atom 0)
          exits   (atom [])]
      (spit f "{:pack/rules [")
      (let [output (with-out-str
                     (binding [*err* *out*]
                       (with-redefs [shared/exit!      #(swap! exits conj %)
                                     scanner/pr-review (fn [& _] (swap! scanned inc) {})]
                         (pr/pr-review-cmd {:repo (System/getProperty "java.io.tmpdir")
                                            :base "origin/main"
                                            :pack (.getPath f)}))))]
        (is (= [1] @exits))
        (is (re-find #"Failed to parse EDN from " output))
        (is (zero? @scanned)))))
  (testing "the URL flow checks the pack before checkout and again after: a PR that replaces it
            with nil exits 1 and nothing is scanned"
    (let [f       (doto (java.io.File/createTempFile "url-pack" ".edn") (.deleteOnExit))
          scanned (atom 0)
          exits   (atom [])]
      (spit f (pr-str {:pack/rules []}))
      (let [output (with-out-str
                     (binding [*err* *out*]
                       (with-redefs-fn {#'shared/exit!              #(swap! exits conj %)
                                        #'pr-lifecycle/parse-pr-url (fn [_] {:number 7})
                                        #'pr/gh-pr-base-ref         (fn [_] "origin/main")
                                        #'pr/checkout-pr!           (fn [_] (spit f "nil") "pr-7")
                                        #'scanner/pr-review         (fn [& _] (swap! scanned inc) {})}
                         #(pr/pr-review-cmd {:url "https://github.com/o/r/pull/7" :pack (.getPath f)}))))]
        (is (= [1] @exits))
        (is (re-find #"is not a map with a :pack/rules list" output))
        (is (zero? @scanned))))))

(deftest ^{:stratum 0} pr-review-exits-1-when-it-cannot-start-a-review-test
  (let [run (fn [opts & {:keys [parsed base branch]}]
              (let [exits (atom []) reviews (atom 0)
                    output (with-out-str
                             (binding [*err* *out*]
                               (with-redefs-fn {#'shared/exit!              #(swap! exits conj %)
                                                #'sut/run-pr-review!        (fn [& _] (swap! reviews inc) {})
                                                #'pr-lifecycle/parse-pr-url (fn [_] parsed)
                                                #'pr/gh-pr-base-ref         (fn [_] base)
                                                #'pr/checkout-pr!           (fn [_] branch)}
                                 #(pr/pr-review-cmd opts))))]
                {:exits @exits :reviews @reviews :output output}))
        url "https://github.com/o/r/pull/7"]
    (testing "--repo without --base, and no arguments at all, print the usage and exit 1"
      (doseq [opts [{:repo (System/getProperty "java.io.tmpdir")} {}]]
        (let [{:keys [exits reviews output]} (run opts)]
          (is (= [1] exits) (pr-str opts))
          (is (re-find #"Usage: " output) (pr-str opts))
          (is (zero? reviews) (pr-str opts)))))
    (testing "a URL that does not parse, a failed checkout, and a failed base-ref lookup each exit 1"
      (doseq [[stubs pattern] [[{:parsed {}} #"Could not parse PR number"]
                               [{:parsed {:number 7} :base "origin/main"} #"Failed to checkout PR branch"]
                               [{:parsed {:number 7} :branch "pr-7"} #"failed to resolve base ref"]]]
        (let [{:keys [exits reviews output]} (apply run {:url url} (mapcat identity stubs))]
          (is (= [1] exits) (pr-str stubs))
          (is (re-find pattern output) (pr-str stubs))
          (is (zero? reviews) (pr-str stubs)))))
    (testing "a URL whose checkout and base ref resolve runs the review and exits 0"
      (is (= {:exits [] :reviews 1}
             (select-keys (run {:url url} :parsed {:number 7} :base "origin/main" :branch "pr-7")
                          [:exits :reviews]))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} run-pr-review-defaults-standards-test
  (testing "with no :standards, the review compiles its default, standards/miniforge"
    (let [seen (atom nil)]
      (with-out-str
        (with-redefs [scanner/pr-review (fn [_ standards _]
                                          (reset! seen standards)
                                          {:pr-review/comments []
                                           :pr-review/summary  {:total 0 :auto-fixable 0 :needs-review 0
                                                                :files-affected 0 :rules-violated 0}})]
          (sut/run-pr-review! "/repo" {:base-ref "origin/main"})))
      (is (= "standards/miniforge" shipped-default))
      (is (= @#'sut/default-standards-path @seen)))))

(deftest ^{:stratum 1} pr-review-by-path-exits-1-on-every-failure-test
  (let [tmp     (empty-repo)
        scanned (atom 0)
        run     (fn [scan opts]
                  (let [exits (atom []) result (atom nil)
                        output (with-out-str
                                 (binding [*err* *out*]
                                   (with-redefs [shared/exit!      #(swap! exits conj %)
                                                 scanner/pr-review (fn [& _] (swap! scanned inc) (scan))]
                                     (reset! result (sut/run-pr-review-by-path-cmd opts))
                                     (pr/pr-review-cmd opts))))]
                    {:exits @exits :output output :result @result}))]
    (testing "a review that throws ex-info or another exception is a :fault, printed, and exits 1"
      (doseq [thrown [(ex-info "boom-info" {:x 1}) (IllegalStateException. "boom-plain")]]
        (let [{:keys [exits output result]} (run #(throw thrown) {:repo tmp :base "origin/main"})]
          (is (= [1] exits))
          (is (= :fault (:anomaly/type result)))
          (is (= (ex-message thrown) (:anomaly/message result)))
          (is (re-find (re-pattern (str "pr-review failed: " (ex-message thrown))) output)))))
    (testing "a repo path that does not exist, a blank --base, and an unknown --out each exit 1"
      (reset! scanned 0)
      (doseq [[opts pattern] [[{:repo (str tmp "/no-such-repo-" (random-uuid)) :base "origin/main"}
                               #"repo path not found"]
                              [{:repo tmp :base ""} #"--base <git-ref> is required"]
                              [{:repo tmp :base "origin/main" :out "yaml"} #"unknown --out format: yaml"]]]
        (let [{:keys [exits output result]} (run (constantly {}) opts)]
          (is (= [1] exits) (pr-str opts))
          (is (anomaly/anomaly? result) (pr-str opts))
          (is (re-find pattern output) (pr-str opts))))
      (is (zero? @scanned)))))

(deftest ^{:stratum 1} pr-review-exits-1-when-it-cannot-post-the-review-test
  (let [result {:pr-review/comments [{:comment/body "x"}]
                :pr-review/summary  {:total 1 :auto-fixable 0 :needs-review 1
                                     :files-affected 1 :rules-violated 1}}
        run    (fn [post opts]
                 (let [exits (atom [])
                       output (with-out-str
                                (binding [*err* *out*]
                                  (with-redefs-fn {#'shared/exit!                 #(swap! exits conj %)
                                                   #'scanner/pr-review            (fn [& _] result)
                                                   #'render/review-summary-body   (fn [& _] "body")
                                                   #'sut/emit-table               (fn [& _] nil)
                                                   #'sut/print-summary            (fn [& _] nil)
                                                   #'pr-lifecycle/post-review!    (fn [& _] (post))}
                                    #(pr/pr-review-cmd opts))))]
                   {:exits @exits :output output}))
        opts   {:repo (empty-repo) :base "origin/main" :post true
                :pr-number "7" :commit-id "abc"}]
    (testing "a post that fails prints the error and exits 1"
      (let [{:keys [exits output]} (run #(dag/err :gh-failed "rate limited" {}) opts)]
        (is (= [1] exits))
        (is (re-find #"pr-review post failed: \[:gh-failed\] rate limited" output))))
    (testing "a post with no PR number, or no commit-id, exits 1"
      (is (= [1] (:exits (run #(dag/ok {}) (dissoc opts :pr-number)))))
      (is (= [1] (:exits (run #(dag/ok {}) (assoc opts :commit-id ""))))))
    (testing "a post that succeeds exits 0"
      (is (= [] (:exits (run #(dag/ok {:comment-count 1 :url "u"}) opts)))))))

(deftest ^{:stratum 1} review-commands-refuse-a-named-standards-path-that-is-not-a-directory-test
  (let [missing (str (System/getProperty "java.io.tmpdir") "/no-such-standards-" (random-uuid))
        run     run-review-cmd
        named   (re-pattern (str "Standards path \\Q" missing "\\E is not a directory"))]
    (testing "pr review, by path or by URL, exits 1 naming the path, before any checkout or review"
      (doseq [opts [{:repo "." :base "origin/main"} {:url "https://github.com/o/r/pull/1"}]]
        (let [{:keys [calls exits output]} (run pr/pr-review-cmd (assoc opts :standards missing))]
          (is (= [1] exits) opts)
          (is (re-find named output) opts)
          (is (= [] calls) opts))))
    (testing "pr review-monitor exits 1 the same way, before listing any PR"
      (let [{:keys [calls exits output]}
            (run monitor/pr-review-monitor-cmd {:repo "." :author "me" :standards missing})]
        (is (= [1] exits))
        (is (re-find named output))
        (is (= [] calls))))
    (testing "with no --standards, neither command refuses"
      (is (= {:calls [:review] :exits []}
             (select-keys (run pr/pr-review-cmd {:repo "." :base "origin/main"}) [:calls :exits])))
      (is (= {:calls [:list] :exits []}
             (select-keys (run monitor/pr-review-monitor-cmd {:repo "." :author "me"}) [:calls :exits]))))))

(deftest ^{:stratum 1} review-commands-refuse-a-pack-that-cannot-be-found-test
  (let [named #"Pack nonexistent-pack-9999 is neither a file nor a bundled pack"]
    (testing "pr review, by path or by URL, exits 1 naming the pack, before any checkout or review"
      (doseq [opts [{:repo "." :base "origin/main"} {:url "https://github.com/o/r/pull/1"}]]
        (let [{:keys [calls exits output]}
              (run-review-cmd pr/pr-review-cmd (assoc opts :pack "nonexistent-pack-9999"))]
          (is (= [1] exits) opts)
          (is (re-find named output) opts)
          (is (= [] calls) opts))))
    (testing "pr review-monitor exits 1 the same way, before listing any PR"
      (let [{:keys [calls exits output]}
            (run-review-cmd monitor/pr-review-monitor-cmd
                            {:repo "." :author "me" :pack "nonexistent-pack-9999"})]
        (is (= [1] exits))
        (is (re-find named output))
        (is (= [] calls))))
    (testing "a pack file holding nil is refused the same way, before any review"
      (let [f (doto (java.io.File/createTempFile "nil-pack" ".edn") (.deleteOnExit))]
        (spit f "nil")
        (let [{:keys [calls exits output]}
              (run-review-cmd pr/pr-review-cmd {:repo "." :base "origin/main" :pack (.getPath f)})]
          (is (= [1] exits))
          (is (re-find #"is not a map with a :pack/rules list" output))
          (is (= [] calls)))))
    (testing "a bundled pack is not refused"
      (is (= {:calls [:review] :exits []}
             (select-keys (run-review-cmd pr/pr-review-cmd {:repo "." :base "origin/main"
                                                             :pack "foundations-1.0.0"})
                          [:calls :exits]))))))

(deftest ^{:stratum 1} pr-review-exits-1-when-the-scan-refused-a-rule-test
  (let [refusal (anomaly/anomaly :invalid-input "rule :std/x has :exclude-globs pattern 'vendor/{a,b'"
                                 {:rule/id :std/x})
        failed  (anomaly/anomaly :invalid-input "Scan incomplete: 1 rule(s) refused and not run"
                                 {:rules-refused [refusal]})
        passed  {:pr-review/comments [] :pr-review/summary {:total 0 :auto-fixable 0 :needs-review 0
                                                            :files-affected 0 :rules-violated 0}}
        run     (fn [result opts]
                  (let [exits (atom []) posts (atom 0)]
                    (with-out-str
                      (binding [*err* *out*]
                        (with-redefs-fn {#'shared/exit!              #(swap! exits conj %)
                                         #'scanner/pr-review         (fn [& _] result)
                                         #'pr-lifecycle/post-review! (fn [& _] (swap! posts inc))
                                         #'pr-lifecycle/parse-pr-url (fn [_] {:number 7})
                                         #'pr/gh-pr-base-ref         (fn [_] "origin/main")
                                         #'pr/checkout-pr!           (fn [_] "pr-7")}
                          #(pr/pr-review-cmd opts))))
                    {:exits @exits :posts @posts}))
        by-path {:repo (empty-repo) :base "origin/main"
                 :post true :pr-number "7" :commit-id "abc"}
        by-url  {:url "https://github.com/o/r/pull/7" :post true}]
    (testing "a review whose scan refused a rule exits 1 and posts nothing, by path and by URL"
      (is (= {:exits [1] :posts 0} (run failed by-path)))
      (is (= {:exits [1] :posts 0} (run failed by-url))))
    (testing "a review whose scan passed exits 0, by path and by URL"
      (is (= [] (:exits (run passed (dissoc by-path :post)))))
      (is (= [] (:exits (run passed (dissoc by-url :post))))))
    (testing "a directory given as --pack is refused before any review"
      (let [dir (str (System/getProperty "java.io.tmpdir"))]
        (is (= {:calls [] :exits [1]}
               (select-keys (run-review-cmd pr/pr-review-cmd {:repo "." :base "origin/main" :pack dir})
                            [:calls :exits])))))))

(use-fixtures :once with-one-rule-default)
