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
(ns ai.miniforge.cli.webhook-serve-smoke-test
  "`mf webhook serve` as a real Babashka process: a signed delivery starts
   a triggered run, SIGTERM arrives while that run is in flight, and the
   process must cancel the run, wait for it and its artifact store, exit
   143 and release its port.

   The child runs the CLI on the `miniforge` bb task's classpath, as
   `bb miniforge` does. Two functions differ from the shipped CLI:
   runner/run-pipeline, the seam create-event-trigger reads, is a run
   that blocks until interrupted, then cleans up for `cleanup-ms` and
   saves an artifact to its run's store; artifact/close-store records
   what it returns, then returns it. The listener, the signature check,
   the trigger, the workflow loader, the run options, the transit
   artifact store, the shutdown hook and the stop are the shipped code."
  (:require [ai.miniforge.cli.messages :as messages]
            [ai.miniforge.webhook-intake.interface :as intake]
            [babashka.fs :as fs]
            [babashka.process :as process]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [org.httpkit.client :as http-client]
            [slingshot.slingshot :refer [try+]])
  (:import [java.net InetSocketAddress ServerSocket]
           [java.util.concurrent TimeUnit]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} secret
  "Webhook secret the server verifies deliveries against."
  "smoke-secret")

(def ^{:stratum 0} rule
  "Starts the shipped minimal-test workflow when a PR merges."
  {:on :pr/merged :repo "miniforge-ai/miniforge" :run {:workflow-id :minimal-test}})

(def ^{:stratum 0} merged-delivery
  "A minimal merged pull_request delivery body that `rule` matches."
  (str "{\"action\":\"closed\",\"number\":7,\"repository\":{\"full_name\":\"miniforge-ai/miniforge\"},"
       "\"pull_request\":{\"number\":7,\"merged\":true,\"merge_commit_sha\":\"abc\","
       "\"head\":{\"ref\":\"feat/x\",\"sha\":\"def\",\"repo\":{\"full_name\":\"miniforge-ai/miniforge\"}},"
       "\"base\":{\"ref\":\"main\",\"repo\":{\"full_name\":\"miniforge-ai/miniforge\"}}}}"))

(def ^{:stratum 0} sigterm-exit
  "The exit status `mf webhook serve` documents for SIGTERM: 128 + 15."
  143)

(def ^{:stratum 0} cleanup-ms
  "How long the fake run cleans up once interrupted: longer than a stop
   that does not wait for it takes to let the process exit."
  1500)

(def ^{:stratum 0} start-wait-ms
  "Bound on the child loading the CLI and binding its port; a cold
   dependency cache makes the first start slow."
  180000)

(def ^{:stratum 0} step-wait-ms
  "Bound on the delivery being answered and on the run starting."
  15000)

(def ^{:stratum 0} poll-ms
  "How often a wait checks its condition."
  100)

(def ^{:stratum 0} exit-margin-ms
  "Time the process may take to exit beyond the configured stop waits."
  10000)

(def ^{:stratum 0} driver
  "Babashka source for the child. Arguments: the trace directory,
   `cleanup-ms`, then the CLI's arguments."
  '(do
     (require 'babashka.classpath 'babashka.deps 'clojure.edn 'clojure.java.io 'clojure.string)
     (let [[trace-dir cleanup-ms & cli-args] *command-line-args*
           task (get-in (clojure.edn/read-string (slurp "bb.edn")) [:tasks 'miniforge])
           trace! (fn [k v] (spit (clojure.java.io/file trace-dir (name k)) (pr-str v)))]
       (babashka.deps/add-deps {:deps (:extra-deps task)})
       (babashka.classpath/add-classpath
        (clojure.string/join java.io.File/pathSeparator
                             (map #(.getAbsolutePath (clojure.java.io/file %)) (:extra-paths task))))
       (require 'ai.miniforge.cli.main 'ai.miniforge.workflow.runner 'ai.miniforge.artifact.interface)
       (let [save! (resolve 'ai.miniforge.artifact.interface/save!)
             close-var (resolve 'ai.miniforge.artifact.interface/close-store)
             close (deref close-var)]
         (alter-var-root close-var
                         (constantly (fn [store]
                                       (let [closed (close store)]
                                         (trace! :store-closed closed)
                                         closed))))
         (alter-var-root (resolve 'ai.miniforge.workflow.runner/run-pipeline)
                         (constantly
                          (fn [_ _ {:keys [artifact-store]}]
                            (trace! :run-started true)
                            (try (deref (promise))
                                 (catch InterruptedException _
                                   (Thread/sleep (parse-long cleanup-ms))
                                   (let [id (random-uuid)]
                                     (save! artifact-store {:artifact/id id :artifact/type :smoke
                                                            :artifact/content "cancelled"})
                                     (trace! :run-cancelled id))
                                   {:execution/status :cancelled}))))))
       (apply (resolve 'ai.miniforge.cli.main/-main) cli-args))))

(defn ^{:stratum 0} workspace-root
  "The directory holding workspace.edn, above the current one."
  []
  (loop [directory (fs/canonicalize ".")]
    (cond
      (fs/exists? (fs/path directory "workspace.edn")) (str directory)
      (nil? (fs/parent directory)) nil
      :else (recur (fs/parent directory)))))

(defn ^{:stratum 0} configured-stop-ms
  "The listener's stop wait plus the trigger's run stop wait, as shipped."
  []
  (let [read-resource #(edn/read-string (slurp (io/resource %)))]
    (+ (:webhook-intake/stop-timeout-ms (read-resource "config/webhook-intake/listener.edn"))
       (get-in (read-resource "config/workflow/trigger/defaults.edn") [:trigger/defaults :run-stop-timeout-ms]))))

(defn ^{:stratum 0} trace
  "The value the child recorded under `k` in `dir`, or nil."
  [dir k]
  (let [f (io/file dir (name k))]
    (when (.exists f) (edn/read-string (slurp f)))))

(defn ^{:stratum 0} listening-port
  "The port in the listening URL the server printed to `out`, or nil."
  [out]
  (some->> (when (fs/exists? out) (slurp out)) (re-find #"http://127\.0\.0\.1:(\d+)/") second parse-long))

(defn ^{:stratum 0} port-free?
  "True when 127.0.0.1:`port` can be bound for listening. SO_REUSEADDR is
   set, so a closed connection lingering in TIME_WAIT does not count."
  [port]
  (try+ (with-open [socket (ServerSocket.)]
          (.setReuseAddress socket true)
          (.bind socket (InetSocketAddress. "127.0.0.1" (int port)))
          true)
        (catch java.io.IOException _ false)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} wait-for
  "Call `f` every `poll-ms` until it returns a truthy value or
   `timeout-ms` passes. Returns that value, or nil."
  [timeout-ms f]
  (let [deadline (+ (System/currentTimeMillis) timeout-ms)]
    (loop []
      (or (f) (when (< (System/currentTimeMillis) deadline) (Thread/sleep poll-ms) (recur))))))

(defn ^{:stratum 1} post-delivery!
  "POST `merged-delivery`, signed with `secret`, to the intake on `port`."
  [port]
  (deref (http-client/post (str "http://127.0.0.1:" port intake/github-path)
                           {:headers {"X-GitHub-Event" "pull_request"
                                      "X-GitHub-Delivery" "smoke-1"
                                      "X-Hub-Signature-256"
                                      (intake/sign secret (.getBytes ^String merged-delivery "UTF-8"))
                                      "Content-Type" "application/json"}
                            :body merged-delivery
                            :timeout step-wait-ms})
         step-wait-ms nil))

(defn ^{:stratum 1} start-server!
  "Start `mf webhook serve --port 0` in a bb child with a MINIFORGE_HOME
   of its own. Returns {:proc :dir :out :err :home :traces}."
  [dir]
  (let [path #(str (fs/path dir %))]
    (spit (path "triggers.edn") (pr-str {:triggers [rule]}))
    (spit (path "secret") secret)
    (fs/create-dirs (path "trace"))
    {:proc (:proc (process/process ["bb" "-e" (pr-str driver) (path "trace") (str cleanup-ms)
                                    "webhook" "serve" "--triggers" (path "triggers.edn")
                                    "--secret-file" (path "secret") "--port" "0"]
                                   {:dir (workspace-root)
                                    :out :write :out-file (io/file (path "out.log"))
                                    :err :write :err-file (io/file (path "err.log"))
                                    :extra-env {"MINIFORGE_HOME" (path "home")}}))
     :out (path "out.log") :err (path "err.log") :home (path "home") :traces (path "trace")}))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} sigterm-stops-an-in-flight-run-test
  (testing "SIGTERM during a triggered run: the run is cancelled and waited for, its store closes, the process exits"
    (let [dir (str (fs/create-temp-dir {:prefix "webhook-serve-smoke-"}))
          {:keys [^Process proc out err home traces]} (start-server! dir)]
      (try
        (let [port (wait-for start-wait-ms #(or (listening-port out) (when-not (.isAlive proc) :exited)))]
          (is (int? port) (str "premise: the server listens\n" (slurp out) (slurp err)))
          (when (int? port)
            (is (= 202 (:status (post-delivery! port))))
            (is (wait-for step-wait-ms #(trace traces :run-started)) "premise: the delivery started a run")
            (.destroy proc)
            (let [exited? (.waitFor proc (+ (configured-stop-ms) exit-margin-ms) TimeUnit/MILLISECONDS)
                  run-id (trace traces :run-cancelled)]
              (is exited? "exits within the configured stop waits plus a margin")
              (when exited? (is (= sigterm-exit (.exitValue proc)) (slurp err)))
              (is (str/includes? (slurp out) (messages/t :webhook/stopping)) "the shutdown hook ran")
              (is (uuid? run-id) "the run saw its cancellation and finished its cleanup before the exit")
              (is (fs/exists? (fs/path home "artifacts" (str run-id ".transit.json"))) "the run's artifact is on disk")
              (is (true? (trace traces :store-closed)) "the run's store closed, its write flushed and indexed")
              (is (port-free? port) "the port is released"))))
        (finally
          (when (.isAlive proc) (.destroyForcibly proc) (.waitFor proc step-wait-ms TimeUnit/MILLISECONDS))
          (fs/delete-tree dir))))))
