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
(ns ai.miniforge.cli.main.commands.operator-serve-test
  (:require
   [ai.miniforge.cli.app-config :as app-config]
   [ai.miniforge.cli.app-config.profile :as profile]
   [ai.miniforge.cli.main.commands.operator-serve :as sut]
   [ai.miniforge.cli.workflow-runner.control :as control]
   [ai.miniforge.cli.workflow-runner.resume-records :as records]
   [ai.miniforge.config.interface :as config]
   [ai.miniforge.event-stream.interface :as es]
   [cheshire.core :as json]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} temp-home
  []
  (.toFile (java.nio.file.Files/createTempDirectory
            "mf-operator-serve" (make-array java.nio.file.attribute.FileAttribute 0))))

(defn- ^{:stratum 0} eventually
  "Whether PRED holds within 30 seconds, checked every 10 ms. A serve on a
   loaded machine (the full suite running beside agents, 4 CPUs) took more
   than 5 seconds to start its consumer. PRED holding returns at once, so
   only a failing check waits the whole budget."
  [pred]
  (let [budget-ns (* 30 1000 1000 1000)
        poll-ms   10
        deadline  (+ (System/nanoTime) budget-ns)]
    (loop []
      (cond
        (pred)                          true
        (< (System/nanoTime) deadline) (do (Thread/sleep poll-ms) (recur))
        :else                           false))))

(def ^{:stratum 0} acknowledge-request
  (str "{\"~:event/type\":\"~:supervisory/intervention-requested\","
       "\"~:intervention/id\":\"~u" (random-uuid) "\","
       "\"~:intervention/type\":\"~:acknowledge\","
       "\"~:intervention/target-type\":\"~:attention\","
       "\"~:intervention/target-id\":\"attention-1\","
       "\"~:intervention/requested-by\":\"op@example.invalid\","
       "\"~:intervention/request-source\":\"~:tui\"}"))

(defn- ^{:stratum 0} intervention-states
  [stream]
  (keep :intervention/state (filter #(= :supervisory/intervention-state-changed (:event/type %))
                                    (es/get-events stream))))

(defn- ^{:stratum 0} with-fresh-process-control
  "Fresh control singletons for `f`, events under `events-dir`, streams
   without file sinks, and no exit hook left behind."
  [events-dir f]
  (let [context-state (var-get #'control/meta-loop-ctx)
        consumer-state (var-get #'control/operator-consumer-handle)
        hook-state (var-get #'control/exit-hook-installed?)
        originals [@context-state @consumer-state @hook-state]
        create-stream es/create-event-stream]
    (reset! context-state nil)
    (reset! consumer-state nil)
    (reset! hook-state false)
    (try
      (with-redefs [es/default-events-dir (constantly events-dir)
                    es/create-event-stream (fn [& _] (create-stream {:sinks []}))
                    control/stop-at-exit! (constantly nil)]
        (f consumer-state))
      (finally
        (reset! context-state (first originals))
        (reset! consumer-state (second originals))
        ;; The stubbed stop-at-exit! installed no real hook, so a flag
        ;; left true would stop later consumers in this JVM installing one.
        (reset! hook-state (nth originals 2))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} serve-lifecycle-test
  (let [home (temp-home)
        discovery (io/file home sut/discovery-file-name)
        calls (atom [])
        release (promise)
        out (java.io.StringWriter.)
        err (java.io.StringWriter.)]
    (with-redefs [es/default-events-dir (constantly (io/file home "events"))
                  control/start-process-control! #(swap! calls conj :start)
                  control/stop-process-control! #(swap! calls conj :stop)]
      (let [first-server (future (binding [*out* out] (sut/serve-cmd {} #(deref release))))]
        (testing "start: the consumer runs, then one JSON ready line and the discovery file"
          (is (eventually #(str/includes? (str out) "ready")))
          (let [ready (json/parse-string (str/trim (str out)) true)]
            (is (true? (:ready ready)))
            (is (= (.pid (java.lang.ProcessHandle/current)) (:pid ready)))
            (is (= (dissoc ready :ready) (json/parse-string (slurp discovery) true))))
          (is (= [:start] @calls)))
        (testing "a second server for the same home is refused with the running pid"
          (is (= 1 (binding [*err* err] (sut/serve-cmd {} #(throw (ex-info "ran" {}))))))
          (is (str/includes? (str err) (str (.pid (java.lang.ProcessHandle/current)))))
          (is (= [:start] @calls)))
        (testing "clean stop: consumer stopped, discovery file gone, lock released"
          (deliver release :stop)
          (is (= 0 (deref first-server 5000 :timeout)))
          (is (= [:start :stop] @calls))
          (is (not (.exists discovery)))
          (is (= 0 (binding [*out* (java.io.StringWriter.)]
                     (sut/serve-cmd {} (constantly nil))))))))))

(deftest ^{:stratum 1} a-server-refused-during-a-start-names-the-owner-test
  (let [home (temp-home)
        starting (promise)
        finish-start (promise)
        err (java.io.StringWriter.)]
    (with-redefs [es/default-events-dir (constantly (io/file home "events"))
                  control/start-process-control! #(do (deliver starting true) @finish-start)
                  control/stop-process-control! (constantly nil)]
      (let [first-server (future (binding [*out* (java.io.StringWriter.)]
                                   (sut/serve-cmd {} (constantly nil))))]
        (deref starting 5000 :timeout)
        (testing "the discovery file names the owner before its consumer has started"
          (is (= 1 (binding [*err* err] (sut/serve-cmd {} (constantly nil)))))
          (is (str/includes? (str err) (str (.pid (java.lang.ProcessHandle/current))))))
        (deliver finish-start true)
        (is (= 0 (deref first-server 5000 :timeout)))))))

(deftest ^{:stratum 1} a-failed-start-still-releases-the-home-test
  (let [home (temp-home)
        calls (atom [])]
    (with-redefs [es/default-events-dir (constantly (io/file home "events"))
                  control/start-process-control! #(throw (ex-info "consumer would not start" {}))
                  control/stop-process-control! #(swap! calls conj :stop)]
      (testing "a start that throws still stops the consumer once and releases the lock"
        (is (thrown-with-msg? clojure.lang.ExceptionInfo #"would not start"
                              (binding [*out* (java.io.StringWriter.)]
                                (sut/serve-cmd {} (constantly nil)))))
        (is (= [:stop] @calls))
        (is (not (.exists (io/file home sut/discovery-file-name)))))
      (testing "an await that throws after a clean start cleans up once too"
        (reset! calls [])
        (with-redefs [control/start-process-control! #(swap! calls conj :start)]
          (is (thrown-with-msg? clojure.lang.ExceptionInfo #"await failed"
                                (binding [*out* (java.io.StringWriter.)]
                                  (sut/serve-cmd {} #(throw (ex-info "await failed" {}))))))
          (is (= [:start :stop] @calls))))
      (testing "so the next server for the same home is not refused"
        (with-redefs [control/start-process-control! (constantly nil)]
          (is (= 0 (binding [*out* (java.io.StringWriter.)]
                     (sut/serve-cmd {} (constantly nil))))))))))

(deftest ^{:stratum 1} a-setup-step-that-throws-still-releases-the-home-test
  (let [home (temp-home)]
    (with-redefs [es/default-events-dir (constantly (io/file home "events"))
                  sut/server-info #(throw (ex-info "operator layout unresolvable" {}))
                  control/stop-process-control! (constantly nil)]
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"unresolvable"
                            (sut/serve-cmd {} (constantly nil)))))
    (testing "the lock was released, so the next server for the home starts"
      (with-redefs [es/default-events-dir (constantly (io/file home "events"))
                    control/start-process-control! (constantly nil)
                    control/stop-process-control! (constantly nil)]
        (is (= 0 (binding [*out* (java.io.StringWriter.)]
                   (sut/serve-cmd {} (constantly nil)))))))))

(deftest ^{:stratum 1} a-second-stop-waits-for-the-first-to-finish-test
  (let [home (temp-home)
        hook (promise)
        in-cleanup (promise)
        finish-cleanup (promise)
        serve-returned (atom false)]
    (with-redefs [es/default-events-dir (constantly (io/file home "events"))
                  sut/add-shutdown-hook! #(deliver hook %)
                  sut/remove-shutdown-hook! (constantly nil)
                  control/start-process-control! (constantly nil)
                  control/stop-process-control! #(do (deliver in-cleanup true) @finish-cleanup)]
      (let [release (promise)
            server (future (let [code (binding [*out* (java.io.StringWriter.)]
                                        (sut/serve-cmd {} #(deref release)))]
                             (reset! serve-returned true)
                             code))
            ;; What SIGTERM does: the hook's stop wins and starts cleaning up.
            signal (doto ^Thread (deref hook 5000 nil) .start)]
        (deref in-cleanup 5000 :timeout)
        (deliver release :stop)
        (testing "the serve thread's own stop waits for the hook's cleanup"
          (Thread/sleep 200)
          (is (false? @serve-returned)))
        (deliver finish-cleanup true)
        (.join signal 5000)
        (is (= 0 (deref server 5000 :timeout)))
        (is (not (.exists (io/file home sut/discovery-file-name))))))))

(deftest ^{:stratum 1} a-stop-that-throws-still-releases-the-home-test
  (let [home (temp-home)
        discovery (io/file home sut/discovery-file-name)]
    (with-redefs [es/default-events-dir (constantly (io/file home "events"))
                  control/start-process-control! (constantly nil)
                  control/stop-process-control! #(throw (ex-info "consumer would not stop" {}))]
      (testing "the consumer's stop throws: the discovery file is still removed"
        (is (thrown-with-msg? clojure.lang.ExceptionInfo #"would not stop"
                              (binding [*out* (java.io.StringWriter.)]
                                (sut/serve-cmd {} #(is (.exists discovery))))))
        (is (not (.exists discovery))))
      (testing "and the lock released, so the next server for the same home is not refused"
        (with-redefs [control/stop-process-control! (constantly nil)]
          (is (= 0 (binding [*out* (java.io.StringWriter.)
                             *err* (java.io.StringWriter.)]
                     (sut/serve-cmd {} (constantly nil))))))))))

(deftest ^{:stratum 1} a-stop-during-start-leaves-nothing-behind-test
  (let [home (temp-home)
        discovery (io/file home sut/discovery-file-name)
        calls (atom [])
        hook (promise)
        starting (promise)
        finish-start (promise)
        out (java.io.StringWriter.)]
    (with-redefs [es/default-events-dir (constantly (io/file home "events"))
                  sut/add-shutdown-hook! #(deliver hook %)
                  sut/remove-shutdown-hook! (constantly nil)
                  control/start-process-control! #(do (deliver starting true)
                                                      @finish-start
                                                      (swap! calls conj :start))
                  control/stop-process-control! #(swap! calls conj :stop)]
      (let [server (future (binding [*out* out]
                             (sut/serve-cmd {} #(swap! calls conj :await))))
            _ (deref starting 5000 :timeout)
            ;; What SIGTERM does: the JVM starts the hook thread.
            stopper (doto ^Thread (deref hook 5000 nil) .start)]
        (testing "a stop while the consumer is starting waits for it, then stops it"
          (is (eventually #(contains? #{java.lang.Thread$State/BLOCKED java.lang.Thread$State/TERMINATED}
                                      (.getState stopper))))
          (deliver finish-start true)
          (.join stopper 5000)
          (is (= 0 (deref server 5000 :timeout)))
          (is (= [:start :stop] @calls) "nothing runs after the stop")
          (is (not (.exists discovery)))
          (is (not (str/includes? (str out) "ready"))))
        (testing "and releases the home"
          (with-redefs [control/start-process-control! (constantly nil)]
            (is (= 0 (binding [*out* (java.io.StringWriter.)
                               *err* (java.io.StringWriter.)]
                       (sut/serve-cmd {} (constantly nil)))))))))))

(deftest ^{:stratum 1} a-signal-during-the-final-stop-waits-for-its-cleanup-test
  (let [home (temp-home)
        discovery (io/file home sut/discovery-file-name)
        hook (promise)
        removed (atom false)
        stopping (promise)
        finish-stop (promise)]
    (with-redefs [es/default-events-dir (constantly (io/file home "events"))
                  sut/add-shutdown-hook! #(deliver hook %)
                  sut/remove-shutdown-hook! (fn [_] (reset! removed true))
                  control/start-process-control! (constantly nil)
                  control/stop-process-control! #(do (deliver stopping true) @finish-stop)]
      (let [server (future (binding [*out* (java.io.StringWriter.)]
                             (sut/serve-cmd {} (constantly nil))))
            _ (deref stopping 5000 :timeout)
            ;; What SIGTERM does: the JVM starts the hook thread.
            signal (doto ^Thread (deref hook 5000 nil) .start)]
        (testing "the hook is still registered while the serve's own stop cleans up"
          (is (false? @removed)))
        (testing "a signal then waits for that cleanup instead of cutting it short"
          (is (eventually #(contains? #{java.lang.Thread$State/BLOCKED java.lang.Thread$State/WAITING}
                                      (.getState signal))))
          (is (.isAlive signal))
          (is (.exists discovery)))
        (deliver finish-stop true)
        (.join signal 5000)
        (is (= 0 (deref server 5000 :timeout)))
        (testing "the cleanup completed, then the hook was removed"
          (is (not (.exists discovery)))
          (is (true? @removed)))))))

(deftest ^{:stratum 1} serve-consumes-with-its-real-consumer-test
  (let [home (temp-home)
        events-dir (io/file home "events")
        release (promise)]
    (with-fresh-process-control
      events-dir
      (fn [consumer-state]
        (let [server (future (binding [*out* (java.io.StringWriter.)]
                               (sut/serve-cmd {} #(deref release))))]
          (is (eventually #(some? @consumer-state)))
          (is (= (str (io/file events-dir "operator"))
                 (:operator-dir (json/parse-string (slurp (io/file home sut/discovery-file-name)) true)))
              "the discovery file names the directory the consumer reads")
          (spit (doto (io/file events-dir "operator" "ack.json") io/make-parents) acknowledge-request)
          (testing "an intervention written with no run active is carried to verified"
            (is (eventually #(= :verified (last (intervention-states
                                                 (:event-stream (control/meta-loop-context!)))))))
            (is (= [:approved :dispatched :applied :verified]
                   (intervention-states (:event-stream (control/meta-loop-context!))))))
          (testing "the same stop the shutdown hook runs stops the real consumer"
            (deliver release :stop)
            (is (= 0 (deref server 30000 :timeout)))
            (is (nil? @consumer-state))
            (is (not (.exists (io/file home sut/discovery-file-name))))))))))

(deftest ^{:stratum 1} one-home-for-everything-serve-and-its-retries-touch-test
  (let [home (temp-home)
        release (promise)
        discovery (io/file home sut/discovery-file-name)]
    ;; What MINIFORGE_HOME sets: the event stream's home, and the CLI's own.
    (with-redefs [config/miniforge-home (constantly (str home))
                  profile/getenv #(when (= "MINIFORGE_HOME" %) (str home))
                  control/start-process-control! (constantly nil)
                  control/stop-process-control! (constantly nil)]
      (let [server (future (binding [*out* (java.io.StringWriter.)] (sut/serve-cmd {} #(deref release))))]
        (is (eventually #(.exists discovery)))
        (is (.exists (io/file home sut/lock-file-name)))
        (is (= (str (io/file home "events" "operator"))
               (:operator-dir (json/parse-string (slurp discovery) true))))
        (testing "the consumer's events, the launch records and a retried child's log"
          (is (= (io/file home "events") (es/default-events-dir)))
          (is (= (io/file home "events" "operator" ".resume-launches") (#'records/launch-file)))
          (is (= (str (io/file home "logs")) (app-config/logs-dir))))
        (deliver release :stop)
        (is (= 0 (deref server 5000 :timeout)))))))
