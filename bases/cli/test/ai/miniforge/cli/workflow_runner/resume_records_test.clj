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
(ns ai.miniforge.cli.workflow-runner.resume-records-test
  (:require
   [ai.miniforge.cli.app-config :as app-config]
   [ai.miniforge.cli.workflow-runner.posix-host :as posix]
   [ai.miniforge.cli.workflow-runner.resume-records :as sut]
   [ai.miniforge.event-stream.interface :as es]
   [ai.miniforge.operator.interface :as operator]
   [ai.miniforge.workflow.interface :as workflow]
   [cheshire.core :as json]
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} with-temp-home
  [f]
  (let [home (.toFile (java.nio.file.Files/createTempDirectory
                       "mf-records" (make-array java.nio.file.attribute.FileAttribute 0)))]
    (with-redefs [es/default-events-dir (constantly (io/file home "events"))
                  app-config/logs-dir (constantly (str (io/file home "logs")))]
      (f))))

(def ^{:stratum 0} this-pid (.pid (java.lang.ProcessHandle/current)))

(def ^{:stratum 0} concurrent-writer-count
  "Writers racing on one record. More than the two a launcher and a
   restarted process make, so a shared temp file is contended every run."
  16)

(defn- ^{:stratum 0} write-failure
  "The exception a writer future ended with, or nil."
  [writer]
  (try @writer nil (catch java.util.concurrent.ExecutionException e e)))

(defn- ^{:stratum 0} file-names
  [^java.io.File dir]
  (mapv #(.getName ^java.io.File %) (.listFiles dir)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} origin-test
  (with-temp-home
    (fn []
      (let [workflow-id (str (random-uuid))]
        (is (nil? (sut/recorded-origin workflow-id)) "unrecorded")
        (sut/record-origin! workflow-id)
        (is (= (System/getProperty "user.dir") (sut/recorded-origin workflow-id)))
        (testing "the recorded runner is a live target until it lets go"
          (is (sut/target-live? workflow-id))
          (sut/release-origin! workflow-id)
          (is (not (sut/target-live? workflow-id))))
        (testing "an archived run keeps its origin"
          (.renameTo (sut/run-dir workflow-id)
                     (doto (io/file (es/default-events-dir) "archived" workflow-id) io/make-parents))
          (is (= (System/getProperty "user.dir") (sut/recorded-origin workflow-id))))
        (spit (io/file (es/default-events-dir) "archived" workflow-id "origin.edn") (pr-str {:cwd "/no/such/dir"}))
        (is (nil? (sut/recorded-origin workflow-id)) "an origin that no longer exists is unknown")))))

(deftest ^{:stratum 1} a-launch-is-recorded-before-and-after-the-spawn-test
  (with-temp-home
    (fn []
      (let [workflow-id (str (random-uuid))
            intervention-id (random-uuid)
            at-spawn (atom nil)
            stale-pid-file (atom nil)
            snapshot-id (random-uuid)
            launch (sut/start! {:resume/workflow-id workflow-id :resume/intervention-id intervention-id
                                :resume/machine-snapshot {:execution/id snapshot-id}}
                               (fn [_run-id _log pid-file]
                                 (reset! at-spawn (sut/launch-record workflow-id))
                                 (reset! stale-pid-file (.exists (io/file pid-file)))
                                 this-pid))]
        (is (= [(str intervention-id) nil] ((juxt :resume/intervention-id :resume/pid) @at-spawn)))
        (is (= (:resume/pid-file launch) (:resume/pid-file @at-spawn)) "where the child writes its pid")
        (is (false? @stale-pid-file))
        (is (uuid? (:resume/run-id launch)))
        (is (not= snapshot-id (:resume/run-id launch)) "a new attempt, not the snapshot's run")
        (is (= launch (sut/launch-record workflow-id)))
        (is (sut/launch-running? launch 60000) "the recorded pid is alive and is that process")
        (is (not (sut/launch-running? (assoc launch :resume/pid-started "1970-01-01T00:00:00Z") 60000)))))))

(deftest ^{:stratum 1} a-launch-without-a-live-pid-test
  (posix/on-posix-host with-temp-home
                       (fn []
                         (let [now (System/currentTimeMillis)
                               dead-pid (let [p (.start (ProcessBuilder. ^java.util.List ["true"]))] (.waitFor p) (.pid p))
                               launch (sut/start! {:resume/workflow-id (str (random-uuid)) :resume/intervention-id (random-uuid)}
                                                  (constantly dead-pid))]
                           (testing "no pid recorded: in flight until the start timeout has passed"
                             (is (sut/launch-running? {:resume/launched-at-ms now} 60000))
                             (is (not (sut/launch-running? {:resume/launched-at-ms (- now 61000)} 60000))))
                           (testing "a pid with no start instant to check it by: the same window"
                             (is (sut/launch-running? {:resume/pid this-pid :resume/launched-at-ms now} 60000))
                             (is (not (sut/launch-running? {:resume/pid this-pid :resume/launched-at-ms (- now 61000)} 60000))))
                           (testing "a record with no launch time has no window, and does not throw"
                             (is (not (sut/launch-running? {:resume/intervention-id "i"} 60000))))
                           (testing "a child gone before it was recorded is recorded as exited, never running"
                             (is (:resume/exited? launch))
                             (is (not (sut/launch-running? launch 60000))))))))

(deftest ^{:stratum 1} a-pid-needs-its-start-instant-test
  (posix/on-posix-host with-temp-home
                       (fn []
                         (let [child (.exec (Runtime/getRuntime) (into-array String ["/bin/sleep" "30"]))
                               pid (.pid child)
                               started (sut/start-instant (sut/process-handle pid))]
                           (try
                             (testing "a live pid is running only as the process started at the recorded instant"
                               (is (sut/process-running? pid started))
                               (is (not (sut/process-running? pid nil)) "a pid alone is no evidence")
                               (is (not (sut/process-running? pid "1970-01-01T00:00:00Z"))))
                             (testing "it is destroyed only by that pair"
                               (sut/destroy-process! pid nil)
                               (sut/destroy-process! pid "1970-01-01T00:00:00Z")
                               (Thread/sleep 100)
                               (is (.isAlive child))
                               (sut/destroy-process! pid started)
                               (is (.waitFor child 5 java.util.concurrent.TimeUnit/SECONDS))
                               (is (not (.isAlive child))))
                             (finally (.destroy child)))))))

(deftest ^{:stratum 1} a-live-target-test
  (with-temp-home
    (fn []
      (let [workflow-id (str (random-uuid))
            manifest! (fn write-manifest!
                        ([status] (write-manifest! status (java.time.Instant/now)))
                        ([status renewed]
                         (spit (doto (io/file (sut/run-dir workflow-id) "manifest.json") io/make-parents)
                               (json/generate-string {:status status
                                                      :owner {:pid (str this-pid)
                                                              :lease_renewed_at (str renewed)
                                                              :lease_ttl_seconds 30}}))))]
        (is (not (sut/target-live? workflow-id)))
        (with-redefs [operator/live-runner? (constantly true)]
          (is (sut/target-live? workflow-id) "a runner in this process"))
        (with-redefs [workflow/run-owner (constantly {:owner/pid 1})]
          (is (sut/target-live? workflow-id) "a process holding the run's owner lock"))
        (manifest! "active")
        (is (sut/target-live? workflow-id) "an active manifest whose owner is alive")
        (manifest! "active" (.minusSeconds (java.time.Instant/now) 120))
        (is (not (sut/target-live? workflow-id))
            "a lapsed lease: the owner stopped renewing, so a live pid may be a reused one")
        (manifest! "completed")
        (is (not (sut/target-live? workflow-id)))
        (testing "an origin whose runner left no start instant does not claim a live pid"
          (spit (io/file (sut/run-dir workflow-id) "origin.edn") (pr-str {:cwd "/" :pid this-pid}))
          (is (not (sut/target-live? workflow-id))
              "the pid may belong to any process by now, so the retry is not refused forever"))))))

(deftest ^{:stratum 1} only-an-event-carrying-the-intervention-id-is-evidence-test
  (with-temp-home
    (fn []
      (let [run-id (random-uuid)
            intervention-id (random-uuid)
            since (System/currentTimeMillis)
            event! (fn [correlation-id]
                     (spit (doto (io/file (sut/run-dir run-id) (str (random-uuid) ".json")) io/make-parents)
                           (es/serialize-event {:event/id (random-uuid)
                                                :event/type :workflow/started
                                                :event/timestamp (java.util.Date.)
                                                :event/sequence-number 0
                                                :workflow/id run-id
                                                :workflow-run/correlation-id correlation-id})))]
        (event! (random-uuid))
        (is (not (sut/correlated-event? run-id intervention-id since)) "another child's event")
        (event! intervention-id)
        (is (sut/correlated-event? run-id intervention-id since))
        (is (not (sut/correlated-event? (random-uuid) intervention-id since)) "no run directory yet")
        (testing "a run archived before the first poll is still evidence"
          (.renameTo (sut/run-dir run-id)
                     (doto (io/file (es/default-events-dir) "archived" (str run-id)) io/make-parents))
          (is (sut/correlated-event? run-id intervention-id since)))))))

(deftest ^{:stratum 1} an-unsettled-launch-is-pending-until-settled-test
  (with-temp-home
    (fn []
      (let [workflow-id (str (random-uuid))
            dispatched {:intervention/id (random-uuid) :intervention/state :dispatched}
            launch (sut/start! {:resume/workflow-id workflow-id
                                :resume/intervention-id (:intervention/id dispatched)
                                :resume/intervention dispatched}
                               (constantly this-pid))]
        (is (= [dispatched] (map :resume/intervention (sut/pending-launches))))
        (sut/settle! (assoc launch :resume/intervention-id "a later launch") {:intervention/state :failed})
        (is (= 1 (count (sut/pending-launches))) "settling another launch leaves this one pending")
        (sut/settle! launch {:intervention/state :verified})
        (is (empty? (sut/pending-launches)))
        (is (= :verified (:resume/settled (sut/launch-record workflow-id))))))))

(deftest ^{:stratum 1} settling-a-launch-settles-its-lineage-record-test
  (posix/on-posix-host with-temp-home
                       (fn []
                         (let [root (str (random-uuid))
                               child (.exec (Runtime/getRuntime) (into-array String ["/bin/sleep" "30"]))
                               plan {:resume/workflow-id "attempt-1" :resume/root root
                                     :resume/intervention-id (random-uuid) :resume/intervention {:intervention/id 1}}]
                           (try
                             (try (sut/start! plan (fn [_run-id _log pid-file]
                                                     (spit (doto (io/file pid-file) io/make-parents) (str (.pid child)))
                                                     (throw (ex-info "the launcher died here" {}))))
                                  (catch clojure.lang.ExceptionInfo _ nil))
                             (let [pre-spawn (sut/launch-record root)]
                               (is (nil? (:resume/pid pre-spawn)))
                               (sut/settle! pre-spawn {:intervention/state :verified})
                               (let [settled (sut/launch-record root)]
                                 (is (= :verified (:resume/settled settled)) "the record is the lineage's, under its root")
                                 (is (= (.pid child) (:resume/pid settled)) "the pid the child wrote is kept")
                                 (is (not (.exists (io/file (:resume/pid-file settled)))) "and its pid file removed")
                                 (is (sut/launch-running? settled 60000))))
                             (finally (.destroy child)))))))

(deftest ^{:stratum 1} a-launch-without-a-recorded-pid-is-found-by-its-pid-file-test
  (posix/on-posix-host with-temp-home
                       (fn []
                         (let [record {:resume/intervention-id "i"
                                       :resume/pid-file (str (io/file (app-config/logs-dir) "resume-x.pid"))
                                       :resume/launched-at-ms (System/currentTimeMillis)}
                               child (.exec (Runtime/getRuntime) (into-array String ["/bin/sleep" "30"]))
                               pid-file! #(spit (doto (io/file (:resume/pid-file record)) io/make-parents) %)]
                           (try
                             (is (= record (sut/with-child-pid record)) "no pid file yet: nothing is known")
                             (is (sut/launch-running? record 60000) "so in flight while its start window lasts")
                             (is (not (sut/launch-running? (update record :resume/launched-at-ms - 61000) 60000)))
                             (pid-file! "")
                             (is (= record (sut/with-child-pid record)) "a pid file still being written")
                             (pid-file! (str (.pid child) "\n"))
                             (is (= (.pid child) (:resume/pid (sut/with-child-pid record))))
                             (is (sut/launch-running? record 60000))
                             (pid-file! (str this-pid "\n"))
                             (is (:resume/exited? (sut/with-child-pid record)) "a process older than the launch is not its child")
                             (is (not (sut/launch-running? record 60000)))
                             (finally (.destroy child)))))))

(deftest ^{:stratum 1} write-edn-concurrent-writers-test
  (with-temp-home
    (fn []
      (let [f (io/file (es/default-events-dir) "concurrent" "record.edn")
            writers (doall (for [n (range concurrent-writer-count)]
                             (future (#'sut/write-edn! f {:writer n}))))]
        (is (empty? (keep write-failure writers)) "no writer loses its temp file to another")
        (is (integer? (:writer (edn/read-string (slurp f)))) "the record is whole")
        (is (= ["record.edn"] (file-names (.getParentFile f))) "no temp file is left behind")))))

(deftest ^{:stratum 1} write-edn-failed-write-removes-its-temp-file-test
  (with-temp-home
    (fn []
      (let [f (doto (io/file (es/default-events-dir) "blocked" "record.edn") io/make-parents)]
        (.mkdir f)
        (spit (io/file f "occupant") "")
        (is (thrown? java.io.IOException (#'sut/write-edn! f {:writer 0}))
            "a non-empty directory cannot be replaced by the record")
        (is (= ["record.edn"] (file-names (.getParentFile f))) "the failed write's temp file is gone")))))
