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
(ns dogfood-env-test
  "What `bb dogfood` reads before a run: EDN config, the backend a run
   would use and the command it needs, MINIFORGE_HOME and backend values
   read the way the CLI reads them, and which tracked changes are spec
   moves a run left behind."
  (:require
   [ai.miniforge.cli.workflow-runner.spec-kanban :as spec-kanban]
   [babashka.fs :as fs]
   [babashka.process :as p]
   [clojure.test :refer [deftest is testing]]
   [dogfood-env :as sut]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private user-config {:llm {:backend :claude}})

(def ^{:stratum 0} ^:private claude-command "claude")

(def ^{:stratum 0} ^:private claude-backend :claude)

(def ^{:stratum 0} ^:private codex-backend :codex)

(def ^{:stratum 0} ^:private opencode-backend :opencode)

(def ^{:stratum 0} ^:private http-backend :anthropic-api)

(def ^{:stratum 0} ^:private http-command "http")

(def ^{:stratum 0} ^:private non-keyword-backend 42)

(def ^{:stratum 0} ^:private unlisted-backend :unknown)

(def ^{:stratum 0} ^:private namespaced-backend :vendor/opencode)

(def ^{:stratum 0} ^:private namespaced-label "vendor/opencode")

(def ^{:stratum 0} ^:private quoted-codex-label "\"codex\"")

(def ^{:stratum 0} ^:private no-backend-label "none")

(def ^{:stratum 0} ^:private chosen-home "/srv/miniforge")

(def ^{:stratum 0} ^:private empty-value "")

(def ^{:stratum 0} ^:private whitespace-value "  ")

(def ^{:stratum 0} ^:private deleted-spec ["D" "work/a.spec.edn"])

(def ^{:stratum 0} ^:private modified-file ["M" "some/file.clj"])

(def ^{:stratum 0} ^:private accented-spec ["D" "work/café.spec.edn"])

(def ^{:stratum 0} ^:private in-done?
  "An exists check for a checkout holding the finished copies of
   `deleted-spec` and `accented-spec`."
  #{"work/done/a.spec.edn" "work/done/café.spec.edn"})

(defn- ^{:stratum 0} listing
  "The result of `git diff --name-status -z` for CHANGES, which ends each
   field with a NUL."
  [& changes]
  {:exit 0 :out (apply str (mapcat (fn [change] (interleave change (repeat "\u0000"))) changes))})

(def ^{:stratum 0} ^:private git-failed
  "The result of a git command that could not read the repository."
  {:exit 128 :out ""})

(defn- ^{:stratum 0} git-reporting
  "A stand-in for `p/sh` whose `git diff --cached` returns STAGED and whose
   `git diff` returns UNSTAGED. It fails without -z, where git would quote
   a path such as work/café.spec.edn."
  [unstaged staged]
  (fn [_opts & command]
    (cond
      (not-any? #{"-z"} command) {:exit 1 :out ""}
      (some #{"--cached"} command) staged
      :else unstaged)))

(deftest ^{:stratum 0} ^:integration test-shipped-default-backend-is-one-a-run-accepts
  (testing "given the shipped CLI catalog and runtime registry → the catalog's default is in the registry"
    (let [default-backend (get-in (sut/read-edn-file sut/backends-edn-path) [:backend/defaults :current])
          registry (sut/read-edn-file sut/runtime-backends-path)]
      (is (sut/known-backend? registry default-backend)))))

(deftest ^{:stratum 0} test-kanban-folders-are-the-ones-the-cli-moves-specs-to
  (is (= (set (map #(str % "/") (vals @#'spec-kanban/work-dirs)))
         (set sut/kanban-folders))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-kanban-moves-names-the-moved-specs
  (testing "given a deleted spec a kanban folder holds → its path"
    (is (= ["work/a.spec.edn"] (sut/kanban-moves [deleted-spec] [] in-done?))))
  (testing "given a failed spec that is being run again → its path"
    (is (= ["work/failed/b.spec.edn"]
           (sut/kanban-moves [["D" "work/failed/b.spec.edn"]] [] #{"work/in-progress/b.spec.edn"}))))
  (testing "given no changes → an empty vector"
    (is (= [] (sut/kanban-moves [] [] in-done?)))))

(deftest ^{:stratum 1} test-kanban-moves-is-nil-for-any-other-change
  (testing "given a deleted spec no kanban folder holds → nil"
    (is (nil? (sut/kanban-moves [deleted-spec] [] #{}))))
  (testing "given a modified file beside the move → nil"
    (is (nil? (sut/kanban-moves [deleted-spec modified-file] [] in-done?))))
  (testing "given a modified spec whose name a kanban folder holds → nil"
    (is (nil? (sut/kanban-moves [["M" "work/a.spec.edn"]] [] in-done?))))
  (testing "given a staged change beside the move → nil"
    (is (nil? (sut/kanban-moves [deleted-spec] [modified-file] in-done?))))
  (testing "given a staged deletion of the spec → nil"
    (is (nil? (sut/kanban-moves [] [deleted-spec] in-done?))))
  (testing "given a deletion outside work/ of a name a kanban folder holds → nil"
    (is (nil? (sut/kanban-moves [["D" "other/a.spec.edn"]] [] in-done?)))))

(deftest ^{:stratum 1} test-uncommitted-moves-reads-both-git-diffs
  (doseq [[given unstaged staged expected]
          [["no changes" (listing) (listing) []]
           ["only a spec move" (listing deleted-spec) (listing) ["work/a.spec.edn"]]
           ["a move of a spec with an accented name" (listing accented-spec) (listing) ["work/café.spec.edn"]]
           ["a move and a modified file" (listing deleted-spec modified-file) (listing) nil]
           ["a staged change" (listing) (listing modified-file) nil]
           ["git failing on the working tree" git-failed (listing) nil]
           ["git failing on the index" (listing) git-failed nil]]]
    (testing (str "given " given " → " (pr-str expected))
      (with-redefs [p/sh       (git-reporting unstaged staged)
                    fs/exists? in-done?]
        (is (= expected (sut/uncommitted-moves)))))))

(deftest ^{:stratum 1} test-backend-label-shows-the-value-as-written
  (testing "given a keyword → its text without the colon, namespace kept"
    (is (= (name claude-backend) (sut/backend-label claude-backend)))
    (is (= namespaced-label (sut/backend-label namespaced-backend))))
  (testing "given a string → the string with its quotes"
    (is (= quoted-codex-label (sut/backend-label (name codex-backend)))))
  (testing "given a value that is neither → its EDN text, without throwing"
    (is (= (str non-keyword-backend) (sut/backend-label non-keyword-backend))))
  (testing "given nil → none"
    (is (= no-backend-label (sut/backend-label nil)))))

(def ^{:stratum 1} ^:private backend-config {:backend/defaults {:current opencode-backend}})

(def ^{:stratum 1} ^:private registry {claude-backend {:cmd claude-command :requires-cli? true}
                                       http-backend {:cmd http-command :requires-cli? false}})

(def ^{:stratum 1} ^:private codex-spec {:spec/llm-backend codex-backend})

(def ^{:stratum 1} ^:private string-user-config {:llm {:backend (name claude-backend)}})

(deftest ^{:stratum 1} test-blank-miniforge-home-counts-as-unset
  (testing "given a blank value → nil, as if MINIFORGE_HOME were unset"
    (is (nil? (sut/miniforge-home-override empty-value)))
    (is (nil? (sut/miniforge-home-override whitespace-value))))
  (testing "given no value → nil"
    (is (nil? (sut/miniforge-home-override nil))))
  (testing "given a path → that path"
    (is (= chosen-home (sut/miniforge-home-override chosen-home)))))

(deftest ^{:stratum 1} test-backend-value-reads-as-a-keyword
  (testing "given a string or a symbol → the keyword of its text"
    (is (= claude-backend (sut/backend-keyword (name claude-backend))))
    (is (= claude-backend (sut/backend-keyword (symbol (name claude-backend))))))
  (testing "given a namespaced string → a namespaced keyword, as the CLI reads it"
    (is (= namespaced-backend (sut/backend-keyword namespaced-label))))
  (testing "given a keyword → the same keyword"
    (is (= claude-backend (sut/backend-keyword claude-backend)))))

(deftest ^{:stratum 1} test-edn-file-reads-as-its-value-or-nil
  (fs/with-temp-dir [dir {:prefix "dogfood-env-"}]
    (let [config-file (str (fs/path dir "config.edn"))
          broken-file (str (fs/path dir "broken.edn"))
          missing-file (str (fs/path dir "missing.edn"))]
      (spit config-file (pr-str user-config))
      (spit broken-file "{:llm")
      (testing "given a file holding EDN → its value"
        (is (= user-config (sut/read-edn-file config-file))))
      (testing "given no file → nil"
        (is (nil? (sut/read-edn-file missing-file))))
      (testing "given a file that is not EDN → nil"
        (is (nil? (sut/read-edn-file broken-file)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-backend-names-its-command
  (testing "given a backend that runs through a CLI → its command"
    (is (= claude-command (sut/backend-command registry claude-backend))))
  (testing "given the backend as a string in user config → its command"
    (is (= claude-command
           (sut/backend-command registry
                                (sut/select-backend {:user-config string-user-config
                                                     :backend-config backend-config})))))
  (testing "given a listed backend that needs no CLI → known, with no command"
    (is (sut/known-backend? registry http-backend))
    (is (nil? (sut/backend-command registry http-backend))))
  (testing "given a backend the registry does not list → unknown, with no command"
    (is (not (sut/known-backend? registry unlisted-backend)))
    (is (nil? (sut/backend-command registry unlisted-backend)))))

(deftest ^{:stratum 2} test-backend-follows-the-cli-order
  (testing "given a --backend flag → the flag's backend, over the spec, env var and user config"
    (is (= claude-backend
           (sut/select-backend {:flag-backend claude-backend
                                :spec codex-spec
                                :env-backend (name codex-backend)
                                :user-config user-config
                                :backend-config backend-config}))))
  (testing "given a spec that names a backend → the spec's backend, over the env var and user config"
    (is (= codex-backend
           (sut/select-backend {:spec codex-spec
                                :env-backend (name claude-backend)
                                :user-config user-config
                                :backend-config backend-config}))))
  (testing "given no spec backend → MINIFORGE_LLM_BACKEND, over user config"
    (is (= codex-backend
           (sut/select-backend {:env-backend (name codex-backend)
                                :user-config user-config
                                :backend-config backend-config}))))
  (testing "given only a user config holding the backend as a string → its keyword"
    (is (= claude-backend
           (sut/select-backend {:user-config string-user-config
                                :backend-config backend-config}))))
  (testing "given a spec backend that is not a keyword → that value as written, which no registry lists"
    (let [backend (sut/select-backend {:spec {:spec/llm-backend (name codex-backend)}
                                       :backend-config backend-config})]
      (is (= (name codex-backend) backend))
      (is (not (sut/known-backend? registry backend)))))
  (testing "given no backend set anywhere → the shipped default"
    (is (= opencode-backend (sut/select-backend {:backend-config backend-config})))))

(deftest ^{:stratum 2} test-run-backend-reads-the-spec-file
  (fs/with-temp-dir [dir {:prefix "dogfood-env-"}]
    (let [spec-file (str (fs/path dir "task.spec.edn"))]
      (spit spec-file (pr-str codex-spec))
      (testing "given an EDN spec that names a backend → that backend, whatever the environment holds"
        (is (= codex-backend (sut/run-backend backend-config spec-file nil))))
      (testing "given a --backend flag as well → the flag's backend, over the spec file's"
        (is (= claude-backend
               (sut/run-backend backend-config spec-file claude-backend)))))))
