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
(ns ai.miniforge.gate.format-test
  "The :format gate against real temp git repos. A declared formatter is
   a stand-in sh script that rewrites each file it is given."
  (:require
   [ai.miniforge.gate.git-fixtures :as git-fixture]
   [ai.miniforge.gate.interface :as gate]
   [ai.miniforge.gate.lint.command :as command]
   [clojure.java.io :as io]
   [clojure.java.shell :as shell]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing use-fixtures]]
   [ai.miniforge.schema.interface :as schema])
  (:import
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute)))

(use-fixtures :once (schema/instrument-fixture 'ai.miniforge.gate.interface))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} formatter
  "A declared formatter ID of Clojure files: sh runs SCRIPT with the paths
   the gate gives it as its arguments."
  [id script]
  {:id id :extensions ["clj"] :command ["sh" "-c" script "sh"]})

(defn ^{:stratum 0} config-edn
  "A repo-local config declaring FORMATTERS."
  [& formatters]
  (pr-str {:format/formatters (vec formatters)}))

(defn ^{:stratum 0} contents
  "The text of PATH in the worktree DIR."
  [dir path]
  (slurp (io/file dir path)))

(defn ^{:stratum 0} host-ctx
  "A local-run context over the worktree DIR."
  [dir]
  {:execution/worktree-path dir})

(defn ^{:stratum 0} link!
  "LINK, a path under DIR, made a symbolic link to TARGET."
  [dir link target]
  (Files/createSymbolicLink (.toPath (io/file dir link)) (.toPath (io/file target))
                            (make-array FileAttribute 0)))

(defn ^{:stratum 0} outside-file!
  "A file outside every checkout holding TEXT. Returns its path."
  [text]
  (let [path (str (Files/createTempFile "mf-format-outside" ".clj" (make-array FileAttribute 0)))]
    (spit path text)
    path))

(defn ^{:stratum 0} failing-find-env
  "This process's environment with a `find` that always fails first on
   PATH: as :execution/git-env, the gate's checks on the host run with it."
  []
  (let [bin  (str (Files/createTempDirectory "mf-format-bin" (make-array FileAttribute 0)))
        find (io/file bin "find")]
    (spit find "#!/bin/sh\nexit 1\n")
    (.setExecutable find true)
    (assoc (into {} (System/getenv)) "PATH" (str bin ":" (System/getenv "PATH")))))

(deftest ^{:stratum 0} passing-format-gate-allows-the-phase-envelope
  (testing "a :format gate that could not run passes with a warning, and the
            phase envelope allows the phase"
    (let [checks (gate/check-gates [:format] {:code/files []} {})
          envelope (gate/gates->envelope checks false)]
      (is (:passed? checks))
      (is (= :format-skipped (-> checks :results first :warnings first :type)))
      (is (= :allow (:envelope/decision envelope)))
      (is (empty? (:envelope/reasons envelope))))))

(deftest ^{:stratum 0} test-the-gate-has-no-repair
  (is (nil? (:repair (gate/get-gate :format)))))

(defn ^{:stratum 0} attempt
  "A repo whose base commit holds CONFIG (none when nil), src/a.clj,
   src/old.clj and notes.md, with an attempt committed on top that changes
   src/a.clj and notes.md: [dir base]."
  [config]
  (let [dir  (git-fixture/temp-git-repo
              (cond-> {"src/a.clj" "(ns a)\n" "src/old.clj" "(ns old)\n" "notes.md" "notes\n"}
                config (assoc ".miniforge/config.edn" config)))
        base (git-fixture/head-of dir)]
    (git-fixture/persist-attempt! dir {"src/a.clj" "(ns a)  \n" "notes.md" "more notes\n"})
    [dir base]))

(defn ^{:stratum 0} undecodable-attempt
  "A repo whose base commit holds CONFIG and src/<U+FFFD>.clj, with a
   file beside it, untracked, named src/<byte 0xff>.clj, which no UTF-8
   text can name: [dir base]."
  [config]
  (let [dir  (git-fixture/temp-git-repo {".miniforge/config.edn" config "src/\uFFFD.clj" "(ns kept)\n"})
        base (git-fixture/head-of dir)]
    (shell/sh "sh" "-c" "printf '(ns odd)\\n' > \"src/$(printf '\\377').clj\"" :dir (str dir))
    [dir base]))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} check
  "Run the :format gate in DIR, measured from the commit BASE; CTX
   replaces the host worktree context."
  ([dir base] (check dir base (host-ctx dir)))
  ([_dir base ctx] (gate/check-gate :format {:code/base-refs [base]} ctx)))

(defn ^{:stratum 1} linked-attempt
  "`attempt` with CONFIG, and these changes beside it, untracked: a
   symbolic and a hard link to a file outside the checkout, a link to the
   unchanged src/old.clj, and a regular file named src/old.clj<CR>:
   [dir base outside]."
  [config]
  (let [[dir base] (attempt config)
        outside    (outside-file! "outside\n")]
    (link! dir "src/outside.clj" outside)
    (link! dir "src/alias.clj" "old.clj")
    (Files/createLink (.toPath (io/file dir "src/hard.clj")) (.toPath (io/file outside)))
    (spit (io/file dir "src/old.clj\r") "(ns cr)\n")
    [dir base outside]))

(def ^{:stratum 1} rewrite
  "A formatter that replaces each file it is given with `formatted`."
  (formatter :rewrite "for f; do printf 'formatted\\n' > \"$f\"; done"))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-no-formatter-declared-passes-untouched
  (let [[dir base] (attempt nil)
        result     (check dir base)]
    (is (true? (:passed? result)))
    (is (empty? (:warnings result)))
    (is (= "(ns a)  \n" (contents dir "src/a.clj")))))

(deftest ^{:stratum 2} test-an-unusable-declaration-denies
  (doseq [[config said] {"{:format/formatters [{:id :x}]}" "declares :format/formatters in an unusable shape"
                         (config-edn (assoc rewrite :scope :repository))
                         "declares :format/formatters in an unusable shape"
                         "[:not :a :map]"                  "does not read as one EDN map"}]
    (let [[dir base] (attempt config)
          error      (-> (check dir base) :errors first)]
      (testing (str "given " config " at the base → denied")
        (is (= :format-declaration (:type error)))
        (is (str/includes? (:message error) said))))))

(deftest ^{:stratum 2} test-a-formatter-rewrites-only-the-changed-files-it-covers
  (let [[dir base] (attempt (config-edn rewrite))
        result     (check dir base)]
    (testing "given an attempt changing a .clj and a .md file → only the changed .clj file is rewritten"
      (is (true? (:passed? result)))
      (is (= "formatted\n" (contents dir "src/a.clj")))
      (is (= "more notes\n" (contents dir "notes.md")))
      (is (= "(ns old)\n" (contents dir "src/old.clj"))))))

(deftest ^{:stratum 2} test-the-declaration-is-read-at-the-base-commit
  (let [dir  (git-fixture/temp-git-repo {"src/a.clj" "(ns a)\n" ".miniforge/config.edn" (config-edn)})
        base (git-fixture/head-of dir)]
    (git-fixture/persist-attempt! dir {"src/a.clj" "(ns a)  \n" ".miniforge/config.edn" (config-edn rewrite)})
    (testing "given a base that declares no formatter and an attempt that declares one → it does not run"
      (is (true? (:passed? (check dir base))))
      (is (= "(ns a)  \n" (contents dir "src/a.clj"))))))

(deftest ^{:stratum 2} test-formatters-run-in-declared-order
  (let [append     (formatter :append "for f; do printf 'appended\\n' >> \"$f\"; done")
        [dir base] (attempt (config-edn rewrite append))]
    (check dir base)
    (is (= "formatted\nappended\n" (contents dir "src/a.clj")))))

(deftest ^{:stratum 2} test-a-failing-formatter-denies-with-its-output
  (let [broken         (formatter :broken "echo \"cannot read $1\"; exit 2")
        [dir base]     (attempt (config-edn broken rewrite))
        result         (check dir base)
        [error & more] (:errors result)]
    (testing "given a formatter that exits 2 → denied with its output, and the next formatter still runs"
      (is (false? (:passed? result)))
      (is (nil? more))
      (is (= [:format-failed :broken ["src/a.clj"]] ((juxt :type :linter :files) error)))
      (is (str/includes? (:message error) "cannot read src/a.clj"))
      (is (= "formatted\n" (contents dir "src/a.clj"))))))

(deftest ^{:stratum 2} test-a-governed-run-formats-in-the-capsule
  (let [[dir base] (attempt (config-edn rewrite))
        result     (check dir base (git-fixture/capsule-ctx dir))]
    (is (true? (:passed? result)))
    (is (= "formatted\n" (contents dir "src/a.clj")))))

(deftest ^{:stratum 2} test-a-formatter-is-given-no-linked-path
  (doseq [[where ctx-of] [["on the host" host-ctx] ["in the capsule" git-fixture/capsule-ctx]]]
    (let [[dir base outside] (linked-attempt (config-edn rewrite))]
      (testing (str "given changed symbolic and hard links to a file outside the checkout, a link to an "
                    "unchanged one, and a src/old.clj<CR> beside an unchanged src/old.clj, " where
                    " → only the changed, singly linked regular files are rewritten")
        (is (true? (:passed? (check dir base (ctx-of dir)))))
        (is (= "formatted\n" (contents dir "src/a.clj")))
        (is (= "(ns cr)\n" (contents dir "src/old.clj\r")))
        (is (= "outside\n" (slurp outside)))
        (is (= "(ns old)\n" (contents dir "src/old.clj")))))))

(deftest ^{:stratum 2} test-a-formatter-is-given-no-path-text-cannot-name
  (doseq [[where ctx-of] [["on the host" host-ctx] ["in the capsule" git-fixture/capsule-ctx]]]
    (let [[dir base] (undecodable-attempt (config-edn rewrite))]
      (testing (str "given a changed src/<0xff>.clj beside an unchanged src/<U+FFFD>.clj, " where
                    " → neither is rewritten")
        (is (true? (:passed? (check dir base (ctx-of dir)))))
        (is (= "(ns kept)\n" (contents dir "src/\uFFFD.clj")))
        (is (= "(ns odd)\n" (:out (shell/sh "sh" "-c" "cat \"src/$(printf '\\377').clj\"" :dir (str dir)))))))))

(deftest ^{:stratum 2} test-a-formatter-stopped-for-its-output-never-finished
  (let [flood      (str "head -c " (inc command/max-output-bytes) " /dev/zero | tr '\\000' x")
        [dir base] (attempt (config-edn (formatter :flood flood)))
        [error]    (:errors (check dir base))]
    (testing "given a formatter writing more output than the gate keeps → an unfinished denial"
      (is (= :format-failed (:type error)))
      (is (contains? error :check/unfinished))
      (is (str/includes? (:message error) "more output than the gate keeps")))))

(deftest ^{:stratum 2} test-a-link-check-that-fails-denies
  (let [[dir base] (attempt (config-edn rewrite))
        ctx        (assoc (host-ctx dir) :execution/git-env (failing-find-env))
        result     (check dir base ctx)]
    (testing "given a find that fails → denied as a failed read, with nothing rewritten"
      (is (false? (:passed? result)))
      (is (= :format-git-unfinished (-> result :errors first :type)))
      (is (= "(ns a)  \n" (contents dir "src/a.clj"))))))

(deftest ^{:stratum 2} test-a-formatter-a-signal-ended-never-finished
  (let [[dir base] (attempt (config-edn (formatter :killed "kill -KILL $$")))
        [error]    (:errors (check dir base))]
    (testing "given a formatter that SIGKILL ends → an unfinished denial"
      (is (= :format-failed (:type error)))
      (is (contains? error :check/unfinished))
      (is (str/includes? (:message error) "ended by a signal")))))
