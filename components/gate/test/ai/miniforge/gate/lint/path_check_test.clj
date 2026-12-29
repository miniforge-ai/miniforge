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
(ns ai.miniforge.gate.lint.path-check-test
  "Which changed paths the :lint gate gives a declared linter that
   rewrites them, as stratum-lint's --fix does, on the host and in the
   capsule, and what it says about those it leaves out."
  (:require [ai.miniforge.gate.git-fixtures :as git-fixture
             :refer [attempt contents hard-linked-path linked-attempt linked-paths old-text outside-text
                     undecodable-attempt undecodable-names? worktree-ctx]]
            [ai.miniforge.gate.git-change :as git-change]
            [ai.miniforge.gate.interface :as gate]
            [ai.miniforge.gate.lint.path-check :as path-check]
            [ai.miniforge.gate.temp-dirs :as temp-dirs]
            [babashka.fs :as fs]
            [clojure.java.io :as io]
            [clojure.java.shell :as shell]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} rewrite
  "A linter script that replaces each file it is given with `linted`."
  "for f; do printf 'linted\\n' > \"$f\"; done")

(def ^{:stratum 0} given-file
  "The file in the checkout where `record` writes what it was given."
  "given.txt")

(def ^{:stratum 0} create
  "A linter script that writes `linted` to each path it is given,
   making the directories on the way."
  "for f; do mkdir -p \"${f%/*}\"; printf 'linted\\n' > \"$f\"; done")

(def ^{:stratum 0} linted
  "What `rewrite` leaves in each file it is given."
  "linted\n")

(def ^{:stratum 0} places
  "Where the gate runs: [description ctx-of-dir]."
  [["on the host" worktree-ctx] ["in the capsule" git-fixture/capsule-ctx]])

(defn ^{:stratum 0} config-edn
  "A repo-local config declaring one linter of Clojure files that runs
   SCRIPT at SCOPE, with EXTRA keys beside it."
  [script scope & {:as extra}]
  (pr-str (merge {:lint/linters [{:id         :stand-in
                                  :extensions ["clj"]
                                  :command    ["sh" "-c" script "sh"]
                                  :scope      scope}]}
                 extra)))

(defn ^{:stratum 0} check
  "Run the :lint gate in CTX, measured from the commit BASE."
  [base ctx]
  (gate/check-gate :lint {:code/base-refs [base]} ctx))

(defn ^{:stratum 0} entry
  "The entry of TYPE among RESULT's KIND (:errors or :warnings)."
  [result kind type]
  (first (filter #(= type (:type %)) (get result kind))))

(defn ^{:stratum 0} src-linked-away!
  "DIR's src/ replaced by a symbolic link to a directory outside every
   checkout holding old.clj, so each file the base holds under src/ reads
   as deleted. Returns that directory."
  [dir]
  (let [outside (git-fixture/outside-dir!)]
    (spit (io/file outside "old.clj") outside-text)
    (shell/sh "rm" "-rf" "src" :dir dir)
    (git-fixture/link! dir "src" outside)
    outside))

(deftest ^{:stratum 0} test-the-in-place-check-sorts-paths-by-the-letter-printed
  (let [paths   ["a.clj" "b.clj" "c.clj" "d.clj" "e.clj" "x\uFFFD.clj" "f.clj" "g.clj"]
        printed (str "Ia.clj\u0000Nb.clj\u0000Hc.clj\u0000Ld.clj\u0000Ie.clj~\u0000Zg.clj\u0000")
        handed  (atom nil)]
    (testing (str "given a script that prints I, N, H and L paths, one path changed, one it does not print, one with "
                  "an unknown letter, and one holding U+FFFD → I in place, H hard-linked, L in none, and the rest "
                  "misnamed, in the order given; the U+FFFD path is not handed to the script")
      (with-redefs [git-change/run (fn [_ctx argv] (reset! handed (drop 4 argv)) printed)]
        (is (= {:in-place ["a.clj"] :misnamed ["b.clj" "e.clj" "x\uFFFD.clj" "f.clj" "g.clj"] :hard-linked ["c.clj"]}
               (path-check/in-place {} paths))))
      (is (= (remove #(= "x\uFFFD.clj" %) paths) @handed)))
    (testing "given a script that cannot run → nil"
      (with-redefs [git-change/run (constantly nil)]
        (is (nil? (path-check/in-place {} paths)))))))

(deftest ^{:stratum 0} test-a-working-directory-whose-name-ends-in-a-line-break-is-read-as-itself
  (let [dir (str (temp-dirs/temp-dir! "mf-gate-nl") "/r\n")]
    (fs/create-dir dir)
    (spit (str dir "/a.clj") "(ns a)\n")
    (testing "given a working directory whose name ends in a line break, a file in it and a deleted path → the file is in place and the deleted path absent"
      (is (= {:in-place ["a.clj"] :misnamed [] :hard-linked []} (path-check/in-place (worktree-ctx dir) ["a.clj"])))
      (is (= ["gone.clj"] (path-check/absent (worktree-ctx dir) ["gone.clj"]))))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} left-out
  "The :lint-left-out entry among RESULT's KIND (:errors or :warnings)."
  [result kind]
  (entry result kind :lint-left-out))

(def ^{:stratum 1} record
  "A linter script that appends `ran:` and the paths it is given to
   `given-file`, so a run given no path still leaves a line."
  (str "printf 'ran:%s\\n' \"$*\" >> " given-file))

(deftest ^{:stratum 1} test-a-linter-is-given-no-linked-path
  (doseq [[where ctx-of] places
          scope          [:changed-files :repository]]
    (let [[dir base outside] (linked-attempt (config-edn rewrite scope))]
      (testing (str "given changed symbolic and hard links to a file outside the checkout and a link to an "
                    "unchanged one, " where ", for a " (name scope) " linter → only the changed, singly "
                    "linked regular file is rewritten, and the hard-linked one denies unless the linter "
                    "reads the whole repository")
        (is (= (if (= :repository scope) [true nil] [false [hard-linked-path]])
               ((juxt :passed? (comp :files #(entry % :errors :lint-hard-linked))) (check base (ctx-of dir)))))
        (is (= linted (contents dir "src/a.clj")))
        (is (= outside-text (slurp outside)))
        (is (= old-text (contents dir "src/old.clj")))))))

(deftest ^{:stratum 1
           :doc "The rows of a changed src/<0xff>.clj run only where the file system takes a name that is not
                 UTF-8 (`undecodable-names?`); elsewhere the test asserts only that the unchanged
                 src/<U+FFFD>.clj is not rewritten."}
  test-a-linter-is-given-no-path-text-cannot-name
  (doseq [[where ctx-of] places
          scope          [:changed-files :repository]]
    (let [[dir base] (undecodable-attempt (config-edn rewrite scope))
          result     (check base (ctx-of dir))]
      (testing (str "given an unchanged src/<U+FFFD>.clj, " where ", for a " (name scope) " linter → it is not rewritten")
        (is (= "(ns kept)\n" (contents dir "src/\uFFFD.clj"))))
      (when undecodable-names?
        (testing (str "given a changed src/<0xff>.clj beside an unchanged src/<U+FFFD>.clj, " where
                      ", for a " (name scope) " linter → the changed one is not rewritten, and denies as "
                      "misnamed unless the linter reads the whole repository")
          (is (= (if (= :repository scope) [true nil] [false ["src/\uFFFD.clj"]])
                 ((juxt :passed? (comp :files #(entry % :errors :lint-misnamed))) result)))
          (is (= "(ns odd)\n" (:out (shell/sh "sh" "-c" "cat \"src/$(printf '\\377').clj\"" :dir (str dir))))))))))

(deftest ^{:stratum 1} test-a-link-check-that-fails-denies
  (let [[dir base] (attempt (config-edn rewrite :changed-files))
        result     (check base (assoc (worktree-ctx dir) :execution/git-env (git-fixture/failing-find-env)))]
    (testing "given a find that fails → denied as a failed read, with nothing rewritten"
      (is (false? (:passed? result)))
      (is (= :lint-git-unfinished (-> result :errors first :type)))
      (is (= "(ns a)  \n" (contents dir "src/a.clj"))))))

(deftest ^{:stratum 1} test-a-repository-linter-is-given-no-deleted-path-through-a-link
  (doseq [[where ctx-of] places]
    (let [[dir base] (attempt (config-edn rewrite :repository))
          outside    (src-linked-away! dir)]
      (testing (str "given src/ replaced by a link to a directory outside the checkout, " where
                    " → the paths it deletes are given to no linter")
        (is (true? (:passed? (check base (ctx-of dir)))))
        (is (= outside-text (contents outside "old.clj")))
        (is (false? (.exists (io/file outside "a.clj"))))))
    (let [dir     (git-fixture/temp-git-repo {".miniforge/config.edn" (config-edn create :repository)
                                              "src/deep/gone.clj"     "(ns gone)\n"})
          base    (git-fixture/head-of dir)
          outside (src-linked-away! dir)]
      (testing (str "given src/ replaced by a link to a directory without deep/, " where
                    " → src/deep/gone.clj is given to no linter")
        (is (true? (:passed? (check base (ctx-of dir)))))
        (is (false? (.exists (io/file outside "deep"))))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-left-out-path-is-named
  (testing "given changed links → a warning names the symbolic links, and the hard-linked file denies"
    (let [[dir base] (linked-attempt (config-edn rewrite :changed-files))
          result     (check base (worktree-ctx dir))]
      (is (false? (:passed? result)))
      (is (= linked-paths (:files (left-out result :warnings))))
      (is (= [hard-linked-path] (:files (entry result :errors :lint-hard-linked))))))
  (testing "given changed links and :lint/required? true → denied, naming the symbolic links and the hard-linked file"
    (let [[dir base] (linked-attempt (config-edn rewrite :changed-files :lint/required? true))
          result     (check base (worktree-ctx dir))]
      (is (false? (:passed? result)))
      (is (= linked-paths (:files (left-out result :errors))))
      (is (= [hard-linked-path] (:files (entry result :errors :lint-hard-linked)))))))

(deftest ^{:stratum 2} test-a-repository-linter-runs-on-what-it-is-not-given
  (testing "given a changed file and a deleted one → a linter of the whole repository is given both paths"
    (let [[dir base] (attempt (config-edn record :repository))]
      (io/delete-file (io/file dir "src/old.clj"))
      (check base (worktree-ctx dir))
      (is (= "ran:src/a.clj src/old.clj\n" (contents dir given-file)))))
  (testing "given only a new link → a linter of the whole repository still runs, given no path"
    (let [dir  (git-fixture/temp-git-repo {".miniforge/config.edn" (config-edn record :repository)
                                           "src/old.clj"           old-text})
          base (git-fixture/head-of dir)]
      (git-fixture/link! dir "src/alias.clj" "old.clj")
      (check base (worktree-ctx dir))
      (is (= "ran:\n" (contents dir given-file))))))
