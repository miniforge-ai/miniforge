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
(ns catalog-isolation-test
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [catalog-container :as container]
            [catalog-host :as host]
            [catalog-isolation :as isolation]
            [catalog-policy :as policy]
            [catalog-search :as search]
            [clojure.edn :as edn]
            [oss-operations :as operations]
            [clojure.string :as str]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} fixture
  "Pin the entire mount allowlist independently of the command builder."
  (delay (edn/read-string (slurp "development/test/fixtures/catalog/isolation.edn"))))

(defn- ^{:stratum 0} options [flag command]
  (for [[option value] (partition 2 1 command) :when (= option flag)] value))

(defn- ^{:stratum 0} stub-binary [tool] (str "/bin/" tool))

(defn- ^{:stratum 0} fail-worker! [& _] (throw (ex-info (str :worker) {})))

(defn- ^{:stratum 0} fail-startup! [& _] (throw (ex-info (str :startup) {})))

(defn- ^{:stratum 0} runner [expected]
  (assoc (:runner expected) :policy (policy/load-policy policy/resource)))

(defn- ^{:stratum 0} load-settings! [path settings]
  (spit path (pr-str settings))
  (policy/load-policy path))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1 :integration true} test-closed-digest-pinned-policy
  (fs/with-temp-dir [root {}]
    (let [path (str (fs/path root "policy.edn"))
          {:keys [policy] :as settings} (runner @fixture)
          description-field 4
          digest-width 64
          alternate (str "docker.io/library/node@sha256:" (apply str (repeat digest-width "a")))
          changed (load-settings! path (assoc policy :catalog/image alternate))]
      (doseq [bad [(dissoc policy :catalog/image) (assoc policy :catalog/image "docker.io/library/node:latest")
                   (assoc policy :catalog/socket "/root.sock") (assoc-in policy [:catalog/root-account description-field] "root\n")
                   (dissoc policy :catalog/ripgrep)
                   (assoc-in policy [:catalog/ripgrep :sha256] "")
                   (assoc-in policy [:catalog/ripgrep :member] "../rg")
                   (assoc-in policy [:catalog/ripgrep :url] "http://invalid.example/rg")
                   (assoc-in policy [:catalog/ripgrep :max-bytes] 0)
                   (assoc-in policy [:catalog/worker-env "LC_ALL"] "C")
                   (assoc policy :catalog/extra true) (assoc policy :catalog/startup-attempts 0)
                   (assoc-in policy [:catalog/inspector :cpus] -1) (assoc policy :catalog/job "/x,src=/")]]
        (is (thrown? Exception (load-settings! path bad))))
      (with-redefs [fs/which stub-binary fs/canonicalize identity]
        (let [updated (assoc settings :policy changed)]
          (is (some #{alternate} (container/inspector updated)))
          (is (some #{alternate} (container/worker updated (:catalog/worker changed) []))))))))

(deftest ^{:stratum 1 :integration true} test-worker-search-preflight
  (let [tool (get-in (runner @fixture) [:policy :catalog/ripgrep])
        calls (atom [])
        charset (atom "UTF-8")
        checksum (atom (:sha256 tool))]
    (letfn [(process! [& args]
              (let [[program & argv] (if (map? (first args)) (rest args) args)]
                (swap! calls conj program)
                (case program
                  "curl" (spit (second (drop-while #(not= "--output" %) argv)) :archive)
                  "sha256sum" {:out (str @checksum "  archive")}
                  "locale" {:out @charset}
                  "tar" (is (= (:member tool) (last argv)))
                  "rg" (is (= (last (butlast argv)) (slurp (last argv)))))))]
      (fs/with-temp-dir [prefix {}]
        (let [binary (fs/path prefix "bin" search/executable)
              prepare! #(search/prepare! % (str prefix))]
          (with-redefs [p/shell process! fs/which (constantly binary)]
            (prepare! tool)
            (is (= ["curl" "sha256sum" "tar" "locale" "rg"] @calls))
            (reset! calls [])
            (is (thrown? Exception (prepare! (assoc tool :max-bytes 1))))
            (is (= ["curl"] @calls))
            (reset! calls [])
            (reset! checksum "")
            (is (thrown? Exception (prepare! tool)))
            (is (= ["curl" "sha256sum"] @calls))
            (reset! charset "ANSI_X3.4-1968")
            (is (thrown? Exception (search/verify! prefix binary)))
            (reset! charset "UTF-8")
            (is (thrown? Exception (search/verify! prefix nil)))))))))

(deftest ^{:stratum 1 :integration true} test-factory-setup-stops-before-model-refresh
  (let [tool (get-in (runner @fixture) [:policy :catalog/ripgrep])
        calls (atom [])]
    (letfn [(stop! [settings _] (swap! calls conj settings) (fail-worker!))
            (git! [_ & argv] (swap! calls conj argv) (fail-worker!))]
      (with-redefs [operations/command! git!]
        (is (thrown-with-msg? Exception #"worker" (operations/setup-factory!)))
        (is (= [["git" "--no-lazy-fetch" "rev-parse" "--verify" "HEAD"]] @calls)))
      (reset! calls [])
      (with-redefs [operations/command! (fn [_ program & _] (swap! calls conj program))
                    search/prepare! stop!
                    p/shell (fn [& args] (swap! calls conj args))]
        (is (thrown? Exception (operations/setup-factory!)))
        (is (= ["git" "npm" tool] @calls))))))

(deftest ^{:stratum 1 :integration true} test-inspector-can-write-only-the-socket-directory
  (with-redefs [fs/which stub-binary fs/canonicalize identity]
    (let [expected @fixture
          command (container/inspector (runner expected))]
      (is (every? (set command) (concat (:isolation expected) (:offline expected))))
      (is (= ["HOME=/tmp"] (options "--env" command)))
      (is (= (:inspector expected) (options "--mount" command)))
      (is (= (:listener expected) (take-last (count (:listener expected)) command)))
      (let [{:keys [pids memory-mib cpus]} (:catalog/inspector (:policy (runner expected)))]
        (is (= [(str pids)] (options "--pids-limit" command)))
        (is (= [(str memory-mib "m")] (options "--memory" command)))
        (is (= [(str cpus)] (options "--cpus" command)))))))

(deftest ^{:stratum 1 :integration true} test-worker-only-inherits-secrets-during-execution
  (with-redefs [fs/which stub-binary fs/canonicalize identity]
    (let [expected @fixture
          {:keys [policy uid] :as settings} (runner expected)
          phases (concat (:catalog/prepare policy) [(:catalog/worker policy)])]
      (is (= (:accounts expected) (str/split-lines (container/accounts policy uid))))
      (doseq [task phases
              :let [execute? (= task (:catalog/worker policy))
                    command (container/worker (assoc settings :execute? execute?) task [])
                    inherited (remove #(str/includes? % "=") (options "--env" command))]]
        (is (every? (set command) (:isolation expected)))
        (is (= (:worker expected) (options "--mount" command)))
        (is (some #(str/starts-with? % (str "PATH=" (:catalog/binaries policy) ":")) command))
        (is (some #{(:tls expected)} command))
        (is (some #{(:locale expected)} (options "--env" command)))
        (is (every? (set (options "--env" command)) (:lint-env expected)))
        (is (= (if execute? (:model-env expected) #{}) (set inherited)))))))

(deftest ^{:stratum 1 :integration true} test-phase-selects-credentials-and-verification-never-starts-a-worker
  (let [{:keys [policy] :as settings} (runner @fixture)
        observed (atom [])]
    (letfn [(worker! [options task & _] (swap! observed conj [task (:execute? options)]))]
      (with-redefs [host/worker! worker! host/signed-worker! worker! fs/copy (constantly nil)
                    host/export! (constantly nil) p/shell (fn [& args] (swap! observed conj args))]
        (host/prepare! settings)
        (host/execute! settings)
        (host/verify! settings)))
    (is (= (conj (mapv #(vector % nil) (:catalog/prepare policy))
                 [(:catalog/worker policy) true] (:verification @fixture)) @observed))))

(deftest ^{:stratum 1 :integration true} test-retry-inputs-end-at-the-factory-invocation
  (let [{:keys [retry-id proposal execution setup runner]} @fixture
        issued "fixture.sock"
        env {"RUNNER_TEMP" (:job runner) "PATH" "/bin" "GH_TOKEN" "fixture"}
        child (assoc env "SSH_AUTH_SOCK" issued)
        retry (assoc env "OSS_RETRY_ID" retry-id)
        proposed (assoc retry "OSS_RETRY_PROPOSAL" proposal)
        calls (atom [])]
    (letfn [(configure! [args] (swap! calls conj args) issued)
            (launch! [opts & args] (swap! calls conj [(:env opts) args]))]
      (with-redefs [operations/configure! configure! p/shell launch!]
        (doseq [input [env retry (assoc retry "OSS_RETRY_PROPOSAL" "") proposed]]
          (reset! calls [])
          (isolation/execute-worker! input)
          (let [expected (cond-> execution
                           (= input proposed) (conj "--retry-id" retry-id "--proposal-sha" proposal))]
            (is (= [setup [child expected]] @calls))))
        (reset! calls [])
        (doseq [bad [(dissoc proposed "OSS_RETRY_ID")
                     (assoc proposed "OSS_RETRY_ID" "--output")
                     (assoc proposed "OSS_RETRY_PROPOSAL" "--source")]]
          (is (thrown? Exception (isolation/execute-worker! bad))))
        (is (empty? @calls))))))

(deftest ^{:stratum 1 :integration true} test-inspector-removed-on-startup-and-worker-failure
  (fs/with-temp-dir [root {}]
    (doseq [failure [:startup :worker]]
      (let [calls (atom [])
            id-width 64
            id (apply str (repeat id-width "d"))
            settings (assoc (runner @fixture) :job (fs/path root "job"))
            wait! (if (= failure :startup) fail-startup! (constantly nil))]
        (letfn [(record! [& args] (swap! calls conj args) {:out id})]
          (with-redefs [fs/which stub-binary fs/canonicalize identity fs/regular-file? (constantly true)
                        host/wait-for-socket! wait! p/shell record!]
            (is (thrown-with-msg? Exception (re-pattern (name failure))
                                  (host/with-inspector! settings fail-worker!)))))
        (is (= 2 (count @calls)))
        (is (= ["docker" "rm" "--force" id] (last @calls)))
        (is (not (fs/exists? (fs/path root "ipc"))))))))

(deftest ^{:stratum 1 :integration true} test-export-rejects-worker-links-and-oversize-files
  (fs/with-temp-dir [root {}]
    (let [job (fs/create-dir (fs/path root "job"))
          settings (assoc (runner @fixture) :job job)
          hidden (fs/path root "hidden")
          result (fs/path job container/result-name)
          export! #(host/export! settings (fs/path root %))]
      (spit (str hidden) "never export")
      (fs/create-sym-link result hidden)
      (is (thrown? Exception (export! "bad")))
      (is (not (fs/exists? (fs/path root "bad" container/result-name))))
      (fs/delete result)
      (p/shell "mkfifo" (str result))
      (let [invocations (atom [])]
        (with-redefs [host/output (fs/path root "fifo") p/shell (fn [& args] (swap! invocations conj args))]
          (is (thrown? Exception (host/verify! (assoc settings :job job))))
          (is (empty? @invocations))))
      (fs/delete result)
      (spit (str result) "{}")
      (let [limited (assoc-in settings [:policy :catalog/artifact-limit-bytes] 1)]
        (is (thrown? Exception (host/export! limited (fs/path root "oversize")))))
      (fs/create-sym-link (fs/path job host/bundle) hidden)
      (is (thrown? Exception (export! "also-bad")))
      (is (not (fs/exists? (fs/path root "also-bad" host/bundle)))))))

(deftest ^{:stratum 1 :integration true} test-root-never-launches-a-container
  (with-redefs [p/shell (constantly {:out "0"}) fs/which stub-binary fs/canonicalize identity]
    (is (thrown-with-msg? Exception #"nonroot" (isolation/isolated! ["prepare"])))))
