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
(ns stratum-lint-files-test
  "Tests for `bb lint:stratum-files` (`stratum/lint-files!`), run with
   `bb test:stratum-lint-files` from the repository root.

   Each test runs the bb task as a subprocess over a fixture file in a
   fresh temp directory, so it exercises git-dep resolution, the --fix
   rewrite and the exit codes. The stratum-lint repository is private:
   the first run needs GitHub access to fetch it (as the pre-commit hook
   does), which is why CI does not run these tests."
  (:require
   [babashka.fs :as fs]
   [babashka.process :as p]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing run-tests]]
   [task-messages :as msg])
  (:refer-clojure :exclude [run!]))

;------------------------------------------------------------------------------ Layer 0

;------------------------------------------------------------------------------ Layer 0  — fixture content
(def ^{:stratum 0} ^:private clean-file-content
  "A minimal two-layer stratified file: all stratum annotations present, no
   violations.  Running lint:stratum-files on this file must exit 0 without
   modifying it."
  "(ns fixture-clean)

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} greet [] :hello)

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} greet-loudly [] (greet))
")

(def ^{:stratum 0} ^:private over-budget-file-content
  "A four-layer file (layers 0–3) that violates the three-layer maximum
   (SL003 — over layer budget).  Running lint:stratum-files on this file
   must exit 1 and emit output containing \"SL003\".  --fix cannot resolve
   SL003 since it requires a namespace split; it will remain after autofix."
  "(ns fixture-over-budget)

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} fn-zero [] :zero)

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} fn-one [] (fn-zero))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} fn-two [] (fn-one))

;------------------------------------------------------------------------------ Layer 3

(defn ^{:stratum 3} fn-three [] (fn-two))
")

(def ^{:stratum 0} ^:private unparseable-file-content
  "A file that does not parse (SL000). --fix cannot resolve it, so
   lint:stratum-files must exit 1, a finding, not the tool-error exit 2."
  "(ns fixture-unparseable)

(defn broken [] :x
")

(def ^{:stratum 0} ^:private fixable-file-content
  "A single-layer file with a bare `defn` missing its `^{:stratum 0}`
   annotation (SL001 — missing stratum annotation).  The stratum-lint
   --fix mode injects the missing `^{:stratum 0}` metadata onto the bare
   `defn` form, resolving SL001 without human intervention.  After --fix
   the plain-check exits 0 and the file contains `^{:stratum`."
  "(ns fixture-fixable)

;------------------------------------------------------------------------------ Layer 0

(defn fixable-fn [] :ok)
")

(def ^{:stratum 0} ^:private killed-check-script
  "A stand-in for the `bb` that runs stratum-lint: --fix succeeds quietly,
   and the plain check prints a finding on its last file, then ends itself
   with SIGKILL before it finishes, as an out-of-memory kill would."
  (str "#!/bin/sh\n"
       "case \" $* \" in *\" --fix \"*) exit 0;; esac\n"
       "for f; do last=$f; done\n"
       "printf '%s:1:1: SL003 file uses 4 distinct layers (max 3)\\n' \"$last\"\n"
       "kill -9 $$\n"))

;------------------------------------------------------------------------------ Layer 1  — subprocess helpers
(defn ^{:stratum 0} run-task
  "Invoke `bb lint:stratum-files` with `args` as a subprocess from the
   current working directory. Returns the process result map
   `{:exit <int> :out <string> :err <string>}`. No timeout: the first run
   fetches the stratum-lint git dep."
  [& args]
  (apply p/sh {:out :string :err :string}
         "bb" "lint:stratum-files" args))

(defn ^{:stratum 0} write-fixture!
  "Write `content` to a new temp file with the given `suffix` under a
   fresh temp directory.  Returns a map `{:dir <path> :path <string>}`
   so callers can delete the directory after use."
  [content suffix]
  (let [dir  (fs/create-temp-dir {:prefix "stratum-lint-files-test-"})
        path (str (fs/path dir (str "fixture" suffix)))]
    (spit path content)
    {:dir dir :path path}))

;------------------------------------------------------------------------------ Layer 2  — entry point
(defn ^{:stratum 0} run!
  "Entry point for `bb test:stratum-lint-files`.  Runs all tests in this
   namespace and exits non-zero when any test fails or errors."
  []
  (let [{:keys [fail error]} (run-tests 'stratum-lint-files-test)]
    (System/exit (if (pos? (+ fail error)) 1 0))))

;------------------------------------------------------------------------------ Layer 1

;------------------------------------------------------------------------------ Layer 2  — test cases
(deftest ^{:stratum 1} test-no-args-exits-zero
  (testing "no file arguments → exit 0 without invoking stratum-lint"
    (let [{:keys [exit]} (run-task)]
      (is (zero? exit)
          "bb lint:stratum-files with no args should exit 0"))))

(deftest ^{:stratum 1} test-clean-file-exits-zero
  (testing "clean two-layer file → exit 0 and file is not modified"
    (let [{:keys [dir path]} (write-fixture! clean-file-content ".clj")]
      (try
        (let [{:keys [exit]} (run-task path)]
          (is (zero? exit)
              (str "lint:stratum-files on a clean file should exit 0; file: " path))
          (is (= clean-file-content (slurp path))
              "--fix must not modify a clean file"))
        (finally
          (fs/delete-tree dir))))))

(deftest ^{:stratum 1} test-over-budget-file-exits-one-with-sl003
  (testing "four-layer file (SL003) → exit 1 and stdout contains SL003"
    (let [{:keys [dir path]} (write-fixture! over-budget-file-content ".clj")]
      (try
        (let [{:keys [exit out]} (run-task path)]
          (is (= 1 exit)
              (str "lint:stratum-files on an over-budget file should exit 1; file: " path))
          (is (str/includes? out "SL003")
              (str "stdout should contain SL003; got: " (pr-str out)))
          (is (str/includes? out (msg/t :stratum/findings-remain))
              "stdout should explain that relabelling cannot clear SL003"))
        (finally
          (fs/delete-tree dir))))))

(deftest ^{:stratum 1} test-fixable-file-exits-zero-and-rewrites
  (testing "fixable-only file (SL001) → exit 0 and file contains ^{:stratum metadata"
    (let [{:keys [dir path]} (write-fixture! fixable-file-content ".clj")]
      (try
        (let [{:keys [exit out]} (run-task path)
              fixed-content       (slurp path)]
          (is (zero? exit)
              (str "lint:stratum-files on a fixable file should exit 0; file: " path))
          (is (not (str/includes? out (msg/t :stratum/findings-remain)))
              "a check that passes prints no findings explanation")
          (is (not (str/includes? out "rewrote"))
              "a fix that succeeds prints nothing the :lint gate would compare")
          (is (str/includes? fixed-content "^{:stratum")
              (str "fixed file should contain ^{:stratum metadata; got:\n" fixed-content)))
        (finally
          (fs/delete-tree dir))))))

(deftest ^{:stratum 1} test-a-check-a-signal-ended-keeps-its-exit
  (testing "stratum-lint killed by SIGKILL after printing a finding → exit 137, not the tool-error exit 2, and says the check could not run"
    (let [{:keys [dir path]} (write-fixture! clean-file-content ".clj")
          bin  (str (fs/create-dirs (fs/path dir "bin")))
          fake (str (fs/path bin "bb"))]
      (try
        (spit fake killed-check-script)
        (fs/set-posix-file-permissions fake "rwx------")
        (let [{:keys [exit out]} (p/sh {:out :string :err :string
                                        :extra-env {"PATH" (str bin ":" (System/getenv "PATH"))}}
                                       (str (fs/which "bb")) "lint:stratum-files" path)]
          (is (= 137 exit)
              (str "a killed check should exit with its signal; out: " (pr-str out)))
          (is (str/includes? out "SL003")
              "the finding printed before the kill is shown")
          (is (str/includes? out (msg/t :stratum/post-fix-check-failed {:exit 137}))
              "stdout should say the check could not run"))
        (finally
          (fs/delete-tree dir))))))

(deftest ^{:stratum 1} test-unparseable-file-exits-one-with-sl000
  (testing "file that does not parse → exit 1 and stdout contains SL000"
    (let [{:keys [dir path]} (write-fixture! unparseable-file-content ".clj")]
      (try
        (let [{:keys [exit out]} (run-task path)]
          (is (= 1 exit)
              (str "lint:stratum-files on an unparseable file should exit 1; file: " path))
          (is (str/includes? out "SL000")
              (str "stdout should contain SL000; got: " (pr-str out))))
        (finally
          (fs/delete-tree dir))))))
