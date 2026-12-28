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
(ns ai.miniforge.subprocess.termination-guard-test
  "The checks stop-group! makes before it signals anything, called as
   pure functions or through stop-group! with its listings, lookups and
   handles stubbed: these tests send no signal. Every pid is a real one,
   read from this process, its oldest ancestor or a child the test
   starts, except `init-pid`, which only a stub handle that records its
   signals is given."
  (:require
   [ai.miniforge.subprocess.config :as config]
   [ai.miniforge.subprocess.handles :as handles]
   [ai.miniforge.subprocess.pid-guard :as pid-guard]
   [ai.miniforge.subprocess.termination :as sut]
   [clojure.test :refer [deftest is testing]])
  (:import
   (java.io File)
   (java.lang ProcessHandle ProcessHandle$Info)
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute)
   (java.time Duration Instant)
   (java.util Optional)
   (java.util.concurrent CompletableFuture)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} init-pid
  "Init's pid, the one `pid-guard/signalable?` refuses whatever the host.
   Only `stub-handle`, whose signals are recorded and go nowhere, is
   given it."
  1)

(defn- ^{:stratum 0} oldest-ancestor-pid
  "The pid at the top of this process's parent chain: init or launchd."
  []
  (loop [^ProcessHandle h (ProcessHandle/current)]
    (if-let [parent (.orElse (.parent h) nil)]
      (recur parent)
      (.pid h))))

(defn- ^{:stratum 0} with-child
  "Call `f` with the handle of a child that waits on its stdin, then end
   the child by closing its stdin."
  [f]
  (let [p (.start (ProcessBuilder. ^java.util.List ["sh" "-c" "read x"]))]
    (try
      (f (.toHandle p))
      (finally
        (.close (.getOutputStream p))
        (.waitFor p)))))

(defn- ^{:stratum 0} start-of
  [^ProcessHandle h]
  (.orElse (.startInstant (.info h)) nil))

(defn- ^{:stratum 0} exited-pids
  "The pids of `n` children the test starts and lets exit."
  [n]
  (mapv (fn [_] (let [p (.start (ProcessBuilder. ^java.util.List ["true"]))]
                  (.waitFor p)
                  (.pid p)))
        (range n)))

(defn- ^{:stratum 0} stub-handle
  "A handle for no process: pid `pid`, start time `start` (nil: none),
   alive until signalled when `alive?`, else dead from the start. Each
   signal is recorded in `signals` and goes nowhere."
  ^ProcessHandle [pid start signals alive?]
  (let [alive (atom alive?)]
    (reify ProcessHandle
      (pid [_] pid)
      (info [_] (reify ProcessHandle$Info
                  (startInstant [_] (Optional/ofNullable start))))
      (isAlive [_] @alive)
      (destroy [_] (swap! signals conj [:term pid]) (reset! alive false) true)
      (destroyForcibly [_] (swap! signals conj [:kill pid]) (reset! alive false) true)
      (onExit [_] (CompletableFuture/completedFuture nil)))))

(deftest ^{:stratum 0} process-groups-test
  (testing "ps lists this process with a group id"
    (is (pos? (get (sut/process-groups nil sut/listing-timeout-ms) (.pid (ProcessHandle/current)) 0)))))

(deftest ^{:stratum 0} interrupted-listing-test
  (testing "an interrupt while ps runs gives no listing and is set again"
    (.interrupt (Thread/currentThread))
    (let [listing (sut/process-groups nil sut/listing-timeout-ms)
          still-interrupted? (Thread/interrupted)]
      (is (nil? listing))
      (is (true? still-interrupted?)))))

(deftest ^{:stratum 0} process-sessions-test
  (let [own (.pid (ProcessHandle/current))
        sessions #(with-redefs [sut/ps-column (constantly %)] (sut/process-sessions nil sut/listing-timeout-ms))]
    (testing "a listing that gives this process a session id above 0 is kept"
      (is (= {own own} (sessions {own own}))))
    (testing "no session ids: this process at 0, as macOS's ps gives, or unlisted, or no listing (ps rejects sid)"
      (is (nil? (sessions {own 0})))
      (is (nil? (sessions {})))
      (is (nil? (sessions nil))))))

(deftest ^{:stratum 0} group-leader-session-test
  (let [own (ProcessHandle/current)
        pid (.pid own)
        ;; The session the leader was started in, before its setsid ran:
        ;; this process's parent's pid, read, never written by hand.
        inherited (.pid ^ProcessHandle (.get (.parent own)))
        ;; A Process whose handle is this live process: group-leader only
        ;; reads it, and the session listing is stubbed.
        process (proxy [Process] [] (toHandle [] own))
        reads (atom 0)
        leader (fn [& ids]
                 (reset! reads 0)
                 (with-redefs [sut/process-sessions (fn [_ _]
                                                      (let [n (swap! reads inc)]
                                                        (some->> (nth ids (dec (min n (count ids)))) (hash-map pid))))]
                   (sut/group-leader process)))]
    (testing "a session id that is never the leader's pid in session-reads listings: no :session, and the stop is refused"
      (let [result (leader inherited)]
        (is (= sut/session-reads @reads))
        (is (= pid (:pid result)))
        (is (not (contains? result :session)))
        (is (= :session-unknown (sut/session-refusal result {pid inherited} [pid])))))
    (testing "the pid read once setsid has run: kept"
      (is (= pid (:session (leader inherited inherited pid))))
      (is (= 3 @reads)))
    (testing "no session ids, as on macOS: one listing, no :session"
      (is (not (contains? (leader nil) :session)))
      (is (= 1 @reads)))))

(deftest ^{:stratum 0} group-leader-start-before-listing-test
  (testing "the leader exits during the session listing, so its handle has no start time after it: the start time read before the listing is kept"
    (let [pid (.pid (ProcessHandle/current))
          started (Instant/now)
          start (atom started)
          ;; Only read: no signal method is implemented.
          handle (reify ProcessHandle
                   (pid [_] pid)
                   (info [_] (reify ProcessHandle$Info
                               (startInstant [_] (Optional/ofNullable @start))))
                   (isAlive [_] (some? @start)))
          process (proxy [Process] [] (toHandle [] handle))]
      (with-redefs [sut/process-sessions (fn [_ _] (reset! start nil) {pid pid})]
        (is (= {:pid pid :start started :session pid} (sut/group-leader process)))))))

(deftest ^{:stratum 0} an-unwritable-temp-dir-gives-no-listing-test
  (testing "the listing's temp file cannot be made, in a read-only or a missing directory: nil, which group-refusal refuses as :unlisted"
    (let [dir (.toFile (Files/createTempDirectory "ps-groups-ro" (make-array FileAttribute 0)))]
      (try
        (.setWritable dir false)
        ;; root can still write there
        (when-not (.canWrite dir)
          (is (nil? (sut/process-groups dir sut/listing-timeout-ms))))
        (is (nil? (sut/process-groups (File. dir "missing") sut/listing-timeout-ms)))
        (finally
          (.setWritable dir true)
          (.delete dir))))))

(deftest ^{:stratum 0} test-a-stop-does-not-wait-for-this-process
  (testing "this process among the handles to stop, whose wait the JDK refuses → not exited, and nothing thrown"
    (is (false? (handles/exit-slice (ProcessHandle/current) 0)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-init-and-this-process-are-never-signalable
  (testing "given pid 1, read as this process's oldest ancestor, or this JVM's own pid → not signalable"
    (is (false? (pid-guard/signalable? (oldest-ancestor-pid))))
    (is (false? (pid-guard/signalable? (.pid (ProcessHandle/current)))))))

(deftest ^{:stratum 1} test-a-signal-never-reaches-init-or-this-process
  (testing "given live stub handles for pid 1, this JVM and an exited child → only the child's handle is signalled:
            TERM, or KILL when forced"
    (let [[child] (exited-pids 1)
          pids    [init-pid (.pid (ProcessHandle/current)) child]]
      (doseq [[force? signal] [[false :term] [true :kill]]]
        (let [signals (atom [])]
          (handles/signal! force? (mapv #(stub-handle % nil signals true) pids))
          (is (= [[signal child]] @signals)))))))

(deftest ^{:stratum 1} group-refusal-test
  (with-child
    (fn [^ProcessHandle child]
      (let [own (.pid (ProcessHandle/current))
            pid (.pid child)
            start (start-of child)
            leader {:pid pid :start start}
            ;; this process listed in a group other than the leader's
            groups {own (oldest-ancestor-pid)}]
        (testing "what may not be stopped"
          (is (= :no-leader (sut/group-refusal nil groups own nil)))
          (is (= :unlisted (sut/group-refusal leader nil own nil)))
          (is (= :unlisted (sut/group-refusal leader {} own nil)))
          (is (= :not-a-group (sut/group-refusal {:pid (oldest-ancestor-pid) :start start} groups own nil)))
          (is (= :not-a-group (sut/group-refusal {:pid (str pid) :start start} groups own nil)))
          (is (= :not-a-group (sut/group-refusal {:start start} groups own nil)))
          (is (= :own-process (sut/group-refusal {:pid own :start start} groups own nil)))
          (is (= :own-group (sut/group-refusal leader {own pid} own nil)))
          (is (= :leader-unknown (sut/group-refusal {:pid pid :start nil} groups own nil)))
          (is (= :leader-pid-reused (sut/group-refusal {:pid pid :start (.minus start (Duration/ofSeconds 1))}
                                                       groups own {:start start})))
          (is (= :leader-alive (sut/group-refusal leader groups own {:start start}))))
        (testing "an exited leader of a group of its own"
          (is (nil? (sut/group-refusal leader groups own nil))))))))

(deftest ^{:stratum 1} group-members-test
  (with-child
    (fn [^ProcessHandle child]
      (let [own (.pid (ProcessHandle/current))
            pid (.pid child)
            root (oldest-ancestor-pid)]
        (testing "the leader's group only, never the oldest ancestor or this process"
          (is (= [pid] (sut/group-members {pid pid root pid own pid} pid own)))
          (is (= [] (sut/group-members {pid own} pid own))))))))

(defn- ^{:stratum 1} stubbed-stop!
  "stop-group! for a leader seen to exit at `exited`, whose group lists
   one member per start time in `starts`, with the group and session
   listings, the leader's pid lookup and the member handles stubbed:
   nothing is looked up or signalled. The pids are those of exited
   children. With `recorded?` the leader's :session is its pid, as for a
   session leader. `sessions` is nil for a session listing with no
   session ids, else one entry per member: :same (the leader's pid),
   :other (this process's pid), :missing, or, for a member whose handle
   is dead by the session listing, :gone (missing from it) or :reused
   (its pid in another session). Returns the result and the
   signals the stub handles got."
  ([exited starts] (stubbed-stop! exited starts false nil))
  ([exited starts recorded? sessions]
   (let [[leader-pid & member-pids] (exited-pids (inc (count starts)))
         own (.pid (ProcessHandle/current))
         signals (atom [])
         dead? #{:gone :reused}
         handles (mapv #(stub-handle %1 %2 signals (not (dead? %3))) member-pids starts (or sessions (repeat nil)))
         listing (into {own own} (map (fn [pid] [pid leader-pid])) member-pids)
         session-of {:same leader-pid :other own :reused own}
         session-listing (when sessions
                           (into {own own} (keep (fn [[pid s]] (when-let [v (session-of s)] [pid v])))
                                 (map vector member-pids sessions)))]
     (with-redefs [sut/process-groups (constantly listing)
                   sut/process-sessions (constantly session-listing)
                   sut/process-state (constantly nil)
                   sut/member-handles (fn [pids] (filterv #(some #{(.pid ^ProcessHandle %)} pids) handles))]
       [(sut/stop-group! (cond-> {:pid leader-pid :start (Instant/now) :exited exited}
                           recorded? (assoc :session leader-pid))
                         10)
        @signals]))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} ownership-test
  (let [exited (Instant/now)
        cutoff (.minusMillis exited config/ownership-margin-ms)
        early (.minusSeconds cutoff 1)
        late (.plusSeconds exited 1)
        refused {:stopped? false :refused :ownership-unknown}]
    (testing "the margin covers the second a Linux start time can be off by"
      (is (<= 1000 config/ownership-margin-ms)))
    (testing "a member that started at least the margin before the exit shows the group is the leader's: every member is stopped"
      (let [[result signals] (stubbed-stop! exited [early late])]
        (is (= {:stopped? true :members 2} result))
        (is (= 2 (count signals))))
      (is (= {:stopped? true :members 1} (first (stubbed-stop! exited [cutoff])))))
    (testing "a member that started within the margin before the exit, or at it, does not count: refused"
      (is (= [refused []] (stubbed-stop! exited [(.plusMillis cutoff 1)])))
      (is (= [refused []] (stubbed-stop! exited [exited]))))
    (testing "only members that started after the exit: refused, nothing signalled"
      (is (= [refused []] (stubbed-stop! exited [late late]))))
    (testing "a member with no start time does not count"
      (is (= [refused []] (stubbed-stop! exited [nil late]))))
    (testing "no exit instant shows nothing"
      (is (= [refused []] (stubbed-stop! nil [early late]))))))

(deftest ^{:stratum 2} session-test
  (let [exited (Instant/now)
        early (.minusSeconds (.minusMillis exited config/ownership-margin-ms) 1)
        late (.plusSeconds exited 1)
        refused #(vector {:stopped? false :refused %} [])]
    (testing "every member in the leader's recorded session: stopped"
      (let [[result signals] (stubbed-stop! exited [early early] true [:same :same])]
        (is (= {:stopped? true :members 2} result))
        (is (= 2 (count signals)))))
    (testing "a member in another session, even one that started before the exit, or missing from the session listing: refused, nothing signalled"
      (is (= (refused :session-mismatch) (stubbed-stop! exited [early early] true [:same :other])))
      (is (= (refused :session-mismatch) (stubbed-stop! exited [early early] true [:same :missing]))))
    (testing "a member whose handle is dead by the session listing, missing from it or with its pid in another session: not checked, and the live members are stopped"
      (let [[result signals] (stubbed-stop! exited [early early] true [:same :gone])]
        (is (true? (:stopped? result)))
        (is (= 1 (count signals))))
      (is (true? (:stopped? (first (stubbed-stop! exited [early early] true [:same :reused]))))))
    (testing "no session ids in the listing and none recorded, as on macOS: the start-time check alone decides"
      (is (= {:stopped? true :members 1} (first (stubbed-stop! exited [early] false nil))))
      (is (= (refused :ownership-unknown) (stubbed-stop! exited [late] false nil))))
    (testing "a session recorded at launch but no session ids in the listing, or the reverse: refused"
      (is (= (refused :session-unknown) (stubbed-stop! exited [early] true nil)))
      (is (= (refused :session-unknown) (stubbed-stop! exited [early] false [:same]))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.subprocess.termination-guard-test)
  :leave-this-here)
