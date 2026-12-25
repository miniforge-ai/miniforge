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
   would use and the command it needs, and MINIFORGE_HOME and backend
   values read the way the CLI reads them."
  (:require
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

(def ^{:stratum 0} ^:private d-line-work-spec "D\twork/a.spec.edn")

(def ^{:stratum 0} ^:private d-line-failed-spec "D\twork/failed/b.spec.edn")

(def ^{:stratum 0} ^:private m-line-work-spec "M\twork/a.spec.edn")

(def ^{:stratum 0} ^:private d-line-outside-work "D\tother/a.spec.edn")

(def ^{:stratum 0} ^:private d-line-staged "D\tsome/file.clj")

(def ^{:stratum 0} ^:private exists-done #{"work/done/a.spec.edn"})

(def ^{:stratum 0} ^:private exists-in-progress #{"work/in-progress/b.spec.edn"})

(def ^{:stratum 0} ^:private exists-nothing (constantly false))

(deftest ^{:stratum 0} test-shipped-default-backend-is-one-a-run-accepts
  (testing "given the shipped CLI catalog and runtime registry → the catalog's default is in the registry"
    (let [default-backend (get-in (sut/read-edn-file sut/backends-edn-path) [:backend/defaults :current])
          registry (sut/read-edn-file sut/runtime-backends-path)]
      (is (sut/known-backend? registry default-backend)))))

(deftest ^{:stratum 0} test-git-clean-reports-status
  (testing "clean tree → {:clean? true :kanban-moves nil}"
    (with-redefs [p/sh      (fn [_opts & _cmd] {:exit 0 :out "" :err ""})
                  fs/exists? (constantly false)]
      (is (= {:clean? true :kanban-moves nil}
             (sut/git-clean?)))))

  (testing "only kanban moves → {:clean? true :kanban-moves [paths]}"
    (with-redefs [p/sh      (fn [_opts & cmd]
                               (if (some #{"--cached"} cmd)
                                 {:exit 0 :out "" :err ""}
                                 {:exit 0 :out "D\twork/a.spec.edn\n" :err ""}))
                  fs/exists? #{"work/done/a.spec.edn"}]
      (is (= {:clean? true :kanban-moves ["work/a.spec.edn"]}
             (sut/git-clean?)))))

  (testing "modified file → {:clean? false :kanban-moves nil}"
    (with-redefs [p/sh      (fn [_opts & cmd]
                               (if (some #{"--cached"} cmd)
                                 {:exit 0 :out "" :err ""}
                                 {:exit 0 :out "M\tsome/file.clj\n" :err ""}))
                  fs/exists? (constantly false)]
      (is (= {:clean? false :kanban-moves nil}
             (sut/git-clean?))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-kanban-moves-identifies-spec-promotions
  (testing "D of work/a.spec.edn with work/done/a.spec.edn existing → [path]"
    (is (= ["work/a.spec.edn"]
           (sut/kanban-moves [d-line-work-spec] [] exists-done))))

  (testing "D of work/a.spec.edn with no kanban folder holding it → nil"
    (is (nil? (sut/kanban-moves [d-line-work-spec] [] exists-nothing))))

  (testing "D and M both unstaged → nil (modification is not a kanban move)"
    (is (nil? (sut/kanban-moves [d-line-work-spec m-line-work-spec] [] exists-done))))

  (testing "any staged change → nil, regardless of unstaged lines"
    (is (nil? (sut/kanban-moves [d-line-work-spec] [d-line-staged] exists-done))))

  (testing "D outside work/ → nil, even when a kanban folder holds the basename"
    (is (nil? (sut/kanban-moves [d-line-outside-work] [] exists-done))))

  (testing "no changes → [] (vacuously clean)"
    (is (= [] (sut/kanban-moves [] [] exists-nothing))))

  (testing "D of work/failed/b.spec.edn with work/in-progress/b.spec.edn existing → passes (re-running a failed spec)"
    (is (= ["work/failed/b.spec.edn"]
           (sut/kanban-moves [d-line-failed-spec] [] exists-in-progress)))))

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
