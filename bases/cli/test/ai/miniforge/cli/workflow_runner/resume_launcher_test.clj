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
(ns ai.miniforge.cli.workflow-runner.resume-launcher-test
  (:require
   [ai.miniforge.cli.app-config :as app-config]
   [ai.miniforge.cli.main :as main]
   [ai.miniforge.cli.main.commands.resume :as cmd-resume]
   [ai.miniforge.cli.workflow-runner.posix-host :as posix]
   [ai.miniforge.cli.workflow-runner.resume-launcher :as sut]
   [ai.miniforge.cli.workflow-runner.resume-records :as records]
   [ai.miniforge.event-stream.interface :as es]
   [ai.miniforge.operator.interface :as operator]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} with-temp-home
  [f]
  (let [home (.toFile (java.nio.file.Files/createTempDirectory
                       "mf-launcher" (make-array java.nio.file.attribute.FileAttribute 0)))]
    (with-redefs [es/default-events-dir (constantly (io/file home "events"))
                  app-config/logs-dir (constantly (str (io/file home "logs")))]
      (f))))

(defn- ^{:stratum 0} write-event!
  "An event under `run-id` carrying `correlation-id`, as the resumed run's
   lifecycle events do."
  [run-id correlation-id]
  (let [f (io/file (records/run-dir run-id) (str (random-uuid) ".json"))]
    (io/make-parents f)
    (spit f (es/serialize-event {:event/id (random-uuid)
                                 :event/type :workflow/started
                                 :event/timestamp (java.util.Date.)
                                 :event/sequence-number 0
                                 :workflow/id run-id
                                 :workflow-run/correlation-id correlation-id}))))

(defn- ^{:stratum 0} retry-plan
  [workflow-id]
  {:resume/workflow-id workflow-id :resume/intervention-id (random-uuid)})

(defn- ^{:stratum 0} deps
  "Launcher deps whose spawn records its call and reports this JVM's pid
   (a live process), with a short deadline."
  [{:keys [spawned alive? killed]
    :or {spawned (atom []) alive? true killed (atom [])}}]
  {:command ["mf"]
   :spawn! (fn [argv _log-file _pid-file dir] (swap! spawned conj [argv dir]) (.pid (java.lang.ProcessHandle/current)))
   :alive? (constantly alive?)
   :kill! (fn [pid _started] (swap! killed conj pid))
   :timeout-ms 200
   :poll-ms 10})

(defn- ^{:stratum 0} process-group
  "`pid`'s process group, as `ps -o pgid=` prints it. A `ps` that fails or
   prints no group throws, naming its exit code and stderr, so a comparison
   of two groups never runs on a missing one."
  [pid]
  (let [p (.start (ProcessBuilder. ^java.util.List ["ps" "-o" "pgid=" "-p" (str pid)]))
        out (str/trim (slurp (.getInputStream p)))
        err (str/trim (slurp (.getErrorStream p)))
        exit (.waitFor p)]
    (if (and (zero? exit) (re-matches #"\d+" out))
      out
      (throw (ex-info (str "`ps -o pgid= -p " pid "` gave no process group (exit " exit "): "
                           (if (str/blank? err) (pr-str out) err))
                      {:pid pid :exit exit :out out :err err})))))

(defn- ^{:stratum 0} failure-code
  [result]
  (get-in result [:anomaly/data :failure/code]))

(defn- ^{:stratum 0} dead-pid
  []
  (let [p (.start (ProcessBuilder. ^java.util.List ["true"]))] (.waitFor p) (.pid p)))

(defn- ^{:stratum 0} origin!
  "The run's recorded origin: this directory, no runner pid."
  [workflow-id]
  (spit (doto (io/file (records/run-dir workflow-id) "origin.edn") io/make-parents)
        (pr-str {:cwd (System/getProperty "user.dir")})))

(deftest ^{:stratum 0} self-command-test
  (testing "MINIFORGE_CMD wins"
    (is (= ["/opt/mf"] (sut/self-command "/opt/mf" "bb" ["serve"] ["serve"]))))
  (testing "this process's command line minus the CLI arguments it was given"
    (is (= ["/usr/bin/bb" "--jar" "mf.jar" "-m" "ai.miniforge.cli.main"]
           (sut/self-command nil "/usr/bin/bb"
                             ["--jar" "mf.jar" "-m" "ai.miniforge.cli.main" "operator" "serve"]
                             '("operator" "serve")))))
  (testing "no command is guessed when the arguments cannot be split"
    (is (nil? (sut/self-command nil "bb" ["a" "b"] '("c"))))
    (is (nil? (sut/self-command nil "bb" ["a"] nil)))))

(deftest ^{:stratum 0} there-is-no-launcher-on-native-windows-test
  (let [facts {:env-command "/opt/mf" :arguments [] :cli-args nil}]
    (is (some? (sut/launcher (assoc facts :os-name "Linux"))))
    (is (some? (sut/launcher (assoc facts :os-name "Mac OS X"))))
    (is (nil? (sut/launcher (assoc facts :os-name "Windows 11"))) "no /bin/sh to detach through")))

(deftest ^{:stratum 0} resume-argv-test
  (let [intervention-id (random-uuid)
        plan {:resume/workflow-id "wf-1" :resume/intervention-id intervention-id}]
    (is (= ["mf" "resume" "wf-1" "--run-id" "r1" "--correlation-id" (str intervention-id)]
           (sut/resume-argv ["mf"] plan "r1")))
    (is (= ["--from-phase" "implement"]
           (take-last 2 (sut/resume-argv ["mf"] (assoc plan :resume/from-phase :implement) "r1"))))))

(deftest ^{:stratum 0} the-cli-parses-the-child-argv-as-a-resume-test
  (let [intervention-id (random-uuid)
        run-id (random-uuid)
        plan {:resume/workflow-id "wf-1" :resume/intervention-id intervention-id :resume/from-phase :implement}
        resumed (atom nil)]
    (with-redefs [cmd-resume/resume-workflow (fn [workflow-id opts]
                                               (reset! resumed [workflow-id opts])
                                               {:execution/status :completed})]
      (apply main/-main (rest (sut/resume-argv ["mf"] plan run-id))))
    (is (= "wf-1" (first @resumed)))
    (is (= {:from-phase :implement :run-id (str run-id) :correlation-id (str intervention-id)}
           (select-keys (second @resumed) [:from-phase :run-id :correlation-id])))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} a-retry-is-launched-once-where-the-run-started-test
  (with-temp-home
    (fn []
      (let [workflow-id (str (random-uuid))
            plan (retry-plan workflow-id)
            spawned (atom [])]
        (records/record-origin! workflow-id)
        (is (= :resume-target-live (failure-code (sut/launch! (deps {:spawned spawned}) plan)))
            "the run's recorded runner (this process) has not let go of it")
        (records/release-origin! workflow-id)
        (let [launch (sut/launch! (deps {:spawned spawned}) plan)]
          (is (= (System/getProperty "user.dir") (second (first @spawned)))
              "the child runs in the directory the run was started from")
          (is (= (.pid (java.lang.ProcessHandle/current)) (:resume/pid launch)))
          (testing "a redelivered intervention gets its launch back, not a second child"
            (is (= launch (sut/launch! (deps {:spawned spawned}) plan)))
            (is (= 1 (count @spawned))))
          (testing "another retry of the workflow is refused while that launch runs"
            (is (= :resume-in-flight (failure-code (sut/launch! (deps {:spawned spawned})
                                                                (retry-plan workflow-id)))))
            (is (= 1 (count @spawned)))))))))

(deftest ^{:stratum 1} a-retry-is-refused-over-a-live-run-or-an-unknown-origin-test
  (with-temp-home
    (fn []
      (let [workflow-id (str (random-uuid))]
        (is (= :resume-origin-unknown (failure-code (sut/launch! (deps {}) (retry-plan workflow-id)))))
        (records/record-origin! workflow-id)
        (records/release-origin! workflow-id)
        (with-redefs [operator/live-runner? (constantly true)]
          (is (= :resume-target-live
                 (failure-code (sut/launch! (deps {}) (retry-plan workflow-id))))))))))

(deftest ^{:stratum 1} a-lineage-retries-only-its-newest-attempt-test
  (posix/on-posix-host with-temp-home
                       (fn []
                         (let [root (str (random-uuid))
                               finished (assoc (deps {}) :spawn! (fn [& _] (dead-pid)))
                               ran! #(.mkdirs (records/run-dir %))
                               attempt-of #(:resume/run-id (sut/launch! finished (retry-plan %)))]
                           (origin! root)
                           (let [a1 (str (attempt-of root))]
                             (is (= root (records/lineage-root a1)))
                             (is (some? (attempt-of root)) "an attempt that never recorded a run does not supersede its run")
                             (ran! a1)
                             (testing "a retry of the run after an attempt of it ran is refused, naming the attempt"
                               (let [refused (sut/launch! finished (retry-plan root))]
                                 (is (= :resume-superseded (failure-code refused)))
                                 (is (= a1 (get-in refused [:anomaly/data :resume/latest-attempt])))))
                             (testing "and once that attempt's run is archived"
                               (.renameTo (records/run-dir a1)
                                          (doto (io/file (es/default-events-dir) "archived" a1) io/make-parents))
                               (is (= a1 (get-in (sut/launch! finished (retry-plan root))
                                                 [:anomaly/data :resume/latest-attempt]))))
                             (let [a2 (str (attempt-of a1))]
                               (ran! a2)
                               (is (= root (records/lineage-root a2)) "an attempt of an attempt keeps the root")
                               (is (= a2 (get-in (sut/launch! finished (retry-plan a1)) [:anomaly/data :resume/latest-attempt])))
                               (testing "one launch at a time per lineage, whichever member it targets"
                                 (let [running (sut/launch! (deps {}) (retry-plan a2))]
                                   (is (pos-int? (:resume/pid running)))
                                   (is (= :resume-in-flight (failure-code (sut/launch! finished (retry-plan root)))))))
                               (testing "a live runner of any member refuses a retry of the lineage"
                                 (with-redefs [records/launch-running? (constantly false)
                                               operator/live-runner? #(= root %)]
                                   (is (= :resume-target-live
                                          (failure-code (sut/launch! finished (retry-plan (records/latest-attempt
                                                                                           (records/launch-record root)))))))))))))))

(deftest ^{:stratum 1} only-this-childs-event-counts-as-started-test
  (with-temp-home
    (fn []
      (let [run-id (random-uuid)
            intervention-id (random-uuid)
            launch {:resume/run-id run-id
                    :resume/intervention-id (str intervention-id)
                    :resume/pid 4242
                    :resume/pid-started "2026-09-27T00:00:00Z"
                    :resume/launched-at-ms (System/currentTimeMillis)
                    :resume/log "/tmp/resume.log"}
            killed (atom [])]
        (write-event! run-id (random-uuid))
        (testing "another child's event is not evidence; silent at the deadline is killed"
          (let [result (sut/await-start! (deps {:killed killed}) launch)]
            (is (= :resume-not-started (failure-code result)))
            (is (= :timeout (get-in result [:anomaly/data :failure/reason])))
            (is (= "/tmp/resume.log" (get-in result [:anomaly/data :failure/log])))
            (is (= [4242] @killed))))
        (testing "an exited child did not start and is not killed"
          (reset! killed [])
          (is (= :exited (get-in (sut/await-start! (deps {:alive? false :killed killed}) launch)
                                 [:anomaly/data :failure/reason])))
          (is (empty? @killed)))
        (testing "an event carrying this intervention id is the start"
          (write-event! run-id intervention-id)
          (is (= launch (sut/await-start! (deps {}) launch))))))))

(deftest ^{:stratum 1} a-child-with-no-start-instant-is-not-killed-at-the-deadline-test
  (posix/on-posix-host with-temp-home
                       (fn []
                         (let [child (.exec (Runtime/getRuntime) (into-array String ["/bin/sleep" "30"]))
                               launch {:resume/run-id (random-uuid)
                                       :resume/intervention-id (str (random-uuid))
                                       :resume/pid (.pid child)
                                       :resume/launched-at-ms (System/currentTimeMillis)}]
                           (try
                             (let [result (sut/await-start! (assoc (deps {}) :kill! records/destroy-process!) launch)]
                               (is (= :timeout (get-in result [:anomaly/data :failure/reason]))
                                   "with no start instant, only the deadline decides")
                               (is (.isAlive child) "a pid alone may name any process by then, so none is killed"))
                             (finally (.destroy child)))))))

(deftest ^{:stratum 1} an-interrupted-wait-leaves-the-child-running-test
  (with-temp-home
    (fn []
      (let [killed (atom [])
            launch {:resume/run-id (random-uuid)
                    :resume/intervention-id (str (random-uuid))
                    :resume/pid 4242
                    :resume/launched-at-ms (System/currentTimeMillis)}
            result (promise)
            waiter (Thread. #(deliver result (sut/await-start!
                                              (assoc (deps {:killed killed}) :timeout-ms 60000)
                                              launch)))]
        (.start waiter)
        (Thread/sleep 50)
        (.interrupt waiter)
        (is (= {:resume/pending? true} (deref result 5000 nil))
            "left for a restart to finish, not reported as a failure")
        (is (empty? @killed))))))

(deftest ^{:stratum 1} a-check-that-throws-is-one-bad-poll-test
  (with-temp-home
    (fn []
      (let [polls (atom 0)
            launch {:resume/run-id (random-uuid)
                    :resume/intervention-id (str (random-uuid))
                    :resume/pid 4242
                    :resume/launched-at-ms (System/currentTimeMillis)}]
        (with-redefs [records/correlated-event? (fn [& _] (or (< 1 (swap! polls inc))
                                                              (throw (ex-info "unreadable" {}))))]
          (is (= launch (sut/await-start! (deps {}) launch)) "the next poll sees the start"))))))

(deftest ^{:stratum 1} a-check-that-keeps-throwing-names-its-error-at-the-timeout-test
  (with-temp-home
    (fn []
      (let [launch {:resume/run-id (random-uuid)
                    :resume/intervention-id (str (random-uuid))
                    :resume/pid 4242
                    :resume/launched-at-ms (System/currentTimeMillis)}]
        (with-redefs [records/correlated-event? (fn [& _] (throw (ex-info "events unreadable" {})))]
          (let [data (:anomaly/data (sut/await-start! (deps {}) launch))]
            (is (= :timeout (:failure/reason data)))
            (is (= "events unreadable" (:failure/poll-error data))
                "a timeout caused by a failing check says why")))))))

(deftest ^{:stratum 1} a-child-recorded-only-before-its-spawn-is-found-by-its-pid-file-test
  (posix/on-posix-host with-temp-home
                       (fn []
                         (let [killed (atom [])
                               launched-at-ms (System/currentTimeMillis)
                               child (.exec (Runtime/getRuntime) (into-array String ["/bin/sleep" "30"]))
                               pid-file (doto (io/file (app-config/logs-dir) "resume-r.pid") io/make-parents)
                               launch {:resume/run-id (random-uuid)
                                       :resume/intervention-id (str (random-uuid))
                                       :resume/pid-file (str pid-file)
                                       :resume/launched-at-ms launched-at-ms}]
                           (spit pid-file (str (.pid child) "\n"))
                           (try
                             (let [result (sut/await-start! (deps {:killed killed}) launch)]
                               (is (= :timeout (get-in result [:anomaly/data :failure/reason])))
                               (is (= [(.pid child)] @killed) "silent at the deadline, it is killed by the pid it wrote"))
                             (finally (.destroy child)))))))

(deftest ^{:stratum 1} a-child-whose-pid-file-lands-after-the-wait-is-still-killed-test
  (posix/on-posix-host with-temp-home
                       (fn []
                         (let [killed (atom [])
                               launched-at-ms (System/currentTimeMillis)
                               child (.exec (Runtime/getRuntime) (into-array String ["/bin/sleep" "30"]))
                               pid-file (doto (io/file (app-config/logs-dir) "resume-late.pid") io/make-parents)
                               launch {:resume/run-id (random-uuid)
                                       :resume/intervention-id (str (random-uuid))
                                       :resume/pid-file (str pid-file)
                                       :resume/launched-at-ms launched-at-ms}
                               reads (atom 0)
                               with-child-pid records/with-child-pid]
                           (try
          ;; The first read is before the wait and the second right after
          ;; it; the child renames its pid file in just after that one.
                             (with-redefs [records/with-child-pid (fn [l]
                                                                    (let [found (with-child-pid l)]
                                                                      (when (= 2 (swap! reads inc))
                                                                        (spit pid-file (str (.pid child) "\n")))
                                                                      found))]
                               (let [result (sut/await-start! (deps {:killed killed}) launch)]
                                 (is (= :timeout (get-in result [:anomaly/data :failure/reason])))
                                 (is (= [(.pid child)] @killed) "read again at the kill, it is killed by the pid it wrote")
                                 (is (= (.pid child) (get-in result [:anomaly/data :resume/pid])))))
                             (finally (.destroy child)))))))

(deftest ^{:stratum 1} an-observed-child-found-by-its-pid-file-is-returned-with-its-pid-test
  (posix/on-posix-host with-temp-home
                       (fn []
                         (let [launched-at-ms (System/currentTimeMillis)
                               child (.exec (Runtime/getRuntime) (into-array String ["/bin/sleep" "30"]))
                               pid-file (doto (io/file (app-config/logs-dir) "resume-o.pid") io/make-parents)
                               run-id (random-uuid)
                               intervention-id (random-uuid)
                               launch {:resume/run-id run-id
                                       :resume/intervention-id intervention-id
                                       :resume/pid-file (str pid-file)
                                       :resume/launched-at-ms launched-at-ms}]
                           (spit pid-file (str (.pid child) "\n"))
                           (write-event! run-id intervention-id)
                           (try
                             (let [result (sut/await-start! (deps {}) launch)]
                               (is (= (.pid child) (:resume/pid result))
                                   "the pid recovered from the pid file travels with the launch to settlement")
                               (is (some? (:resume/pid-started result))))
                             (finally (.destroy child)))))))

(deftest ^{:stratum 1} the-child-is-detached-and-gets-its-argv-verbatim-test
  (posix/on-posix-host with-temp-home
                       (fn []
                         (let [log (io/file (app-config/logs-dir) "spawn.log")
                               pid-file (io/file (app-config/logs-dir) "s.pid")
                               echo-pid (#'sut/spawn-detached! ["/bin/echo" "two words" "it's \"quoted\""] log (io/file (app-config/logs-dir) "e.pid") "/")
                               read-log #(do (Thread/sleep 10) (when (.exists log) (slurp log)))
                               sleeper (#'sut/spawn-detached! ["/bin/sleep" "5"] (io/file (app-config/logs-dir) "s.log") pid-file "/")]
                           (is (pos-int? echo-pid))
                           (is (some #{(str sleeper "\n")} (repeatedly 200 #(do (Thread/sleep 10) (when (.exists pid-file) (slurp pid-file)))))
                               "the child writes its own pid before it runs the command")
                           (is (some #{"two words it's \"quoted\"\n"} (repeatedly 200 read-log)))
                           (.waitFor (.exec (Runtime/getRuntime) (into-array String ["kill" "-HUP" (str sleeper)])))
                           (Thread/sleep 200)
                           (is (records/process-running? sleeper (records/start-instant (records/process-handle sleeper)))
                               "a hangup does not stop it")
                           (is (not= (process-group (.pid (java.lang.ProcessHandle/current))) (process-group sleeper))
                               "it is not in this process's group, so a signal to the group misses it")
                           (records/destroy-process! sleeper (records/start-instant (records/process-handle sleeper)))))))
