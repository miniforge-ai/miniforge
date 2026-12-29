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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.network-test
  "The isolated per-capsule network's qualification, create and
   label-checked removal (N11-delta-2 §5.8.2, §5.8.9), with the runtime
   CLI stubbed."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.descriptor :as descriptor]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.network :as network]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.process :as oci-run]
   [ai.miniforge.dag-executor.result :as result]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} podman (descriptor/make-descriptor {:runtime-kind :podman}))

(def ^{:stratum 0} ls-argv
  "The labeled listing removal must use for attempt `attempt-1`."
  ["network" "ls" "--no-trunc" "--format" "{{.Name}} {{.ID}}"
   "--filter" "label=ai.miniforge.launch-attempt=attempt-1"])

(def ^{:stratum 0} own {:name "n1" :id "id-1" :attempt "attempt-1"})

(def ^{:stratum 0} foreign {:name "n1" :id "id-9" :attempt "attempt-2"})

(defn- ^{:stratum 0} runtime-with
  "A runtime CLI holding `networks` that answers `network ls` as a real
   one does: with a label filter, only the networks carrying that label;
   without one, every network. Other commands succeed with no output."
  [networks]
  (fn [argv]
    (if (= ["network" "ls"] (subvec argv 0 2))
      (let [label (some (fn [[k v]] (when (= "--filter" k) v)) (partition 2 1 argv))
            shown (if label
                    (filter #(= label (str "label=ai.miniforge.launch-attempt=" (:attempt %))) networks)
                    networks)]
        {:out (apply str (map #(str (:name %) " " (:id %) "\n") shown))})
      {})))

(def ^{:stratum 0} ps-argv
  "The listing of network `id-1`'s containers, running or not, that removal
   makes before `rm`."
  ["ps" "-a" "--filter" "network=id-1" "--format" "{{.Names}}"])

(def ^{:stratum 0} rm-argv ["network" "rm" "id-1"])

(def ^{:stratum 0} uuid "0123abcd-4567-89ef-0123-456789abcdef")

(def ^{:stratum 0} measured
  "The facts of the setup Test Obligation 31 ran on, in `:fields` order."
  ["false" "netavark" "netavark 1.17.2" "fedora" "coreos" "44" "7.0.9-205.fc44.aarch64" "5.8.3"])

(defn- ^{:stratum 0} run
  "Calls `f` with the runtime CLI answering each argv from `answers` (a fn of
   the argv). Returns `[result argvs]`."
  [answers f]
  (let [calls (atom [])]
    (with-redefs [oci-run/run-runtime-timed (fn [_ms _d & args]
                                              (swap! calls conj (vec args))
                                              (merge {:exit 0 :out "" :err ""} (answers (vec args))))]
      [(f) @calls])))

(deftest ^{:stratum 0} test-the-network-is-named-for-the-capsule
  (is (= "miniforge-task-0123abcd-net" (network/network-name-for "miniforge-task-0123abcd"))))

(deftest ^{:stratum 0} test-versions-compare-numerically
  (is (network/at-least? "5.8.3" "5.8.3"))
  (is (network/at-least? "5.10.0" "5.8.3"))
  (is (network/at-least? "6.0" "5.8.3"))
  (is (network/at-least? "5.9.0" "5.8.3"))
  (doseq [v ["5.8.2" "5.8.3-dev" "5.8.3-rc.1" "5.9.0-rc.1" "5.9.0-dev" "5.8.3+1" "5.8.3 " "unknown" ""]]
    (is (not (network/at-least? v "5.8.3")) (pr-str v))))

(deftest ^{:stratum 0} test-isolation-needs-the-capability
  (let [r (network/check-isolated (descriptor/make-descriptor {:runtime-kind :docker}) nil)]
    (is (= :egress/capability-missing (get-in r [:error :code])))))

(deftest ^{:stratum 0} test-kept-once-read-keeps-only-a-successful-read
  (let [reads (atom 0)
        facts (network/kept-once-read #(when (< 1 (swap! reads inc)) {:rootless "false"}))]
    (testing "given a read that fails, then one that succeeds → nil, then the facts, read twice"
      (is (nil? @facts))
      (is (= {:rootless "false"} @facts))
      (is (= 2 @reads)))
    (testing "given the facts kept → a later deref reads nothing"
      (is (= {:rootless "false"} @facts))
      (is (= 2 @reads)))))

(defn- ^{:stratum 0} waiting?
  "Whether `t` is parked, as a thread waiting on a lock is, within 5 s."
  [^Thread t]
  (let [end (+ (System/nanoTime) 5000000000)]
    (loop []
      (cond
        (#{Thread$State/WAITING Thread$State/TIMED_WAITING} (.getState t)) true
        (< (System/nanoTime) end) (do (Thread/onSpinWait) (recur))
        :else false))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} with-members
  "A runtime CLI holding `own` whose `ps` lists `members`, a map of
   container name to state, as Podman's does: with `-a`, every state;
   without it, only `:running` ones."
  [members]
  (fn [argv]
    (if (= "ps" (first argv))
      {:out (apply str (for [[n state] members :when (or (some #{"-a"} argv) (= :running state))]
                         (str n "\n")))}
      ((runtime-with [own]) argv))))

(defn- ^{:stratum 1} answering
  "A runtime CLI holding `own` whose nth `network <cmd>` or `<cmd>` call
   gets the nth answer in `answers`' vector for `cmd`, and the stand-in's
   answer (`runtime-with`) for a nil one or one past the vector's end."
  [answers]
  (let [seen (atom {})]
    (fn [argv]
      (let [cmd (if (= "network" (first argv)) (second argv) (first argv))
            n   (get (swap! seen update cmd (fnil inc 0)) cmd)]
        (or (get-in answers [cmd (dec n)]) ((runtime-with [own]) argv))))))

(defn- ^{:stratum 1} info-out
  "`info` output for the measured setup with the facts at `overrides`
   (index to value) replaced."
  [overrides]
  {:out (str (str/join "|" (reduce-kv assoc measured overrides)) "\n")})

(deftest ^{:stratum 1} test-bridge-names-are-the-executors-own-and-fit-linux
  (is (= "mfs0123abcd45" (network/bridge-name-for uuid "s")))
  (is (= "mfo0123abcd45" (network/bridge-name-for uuid "o")))
  (is (= "mfsab" (network/bridge-name-for "a-b" "s"))))

(defn- ^{:stratum 1} check
  "check-isolated for Podman whose `info` answers `info`."
  [info]
  (let [[facts] (run (constantly info) #(network/runtime-facts podman))]
    (network/check-isolated podman facts)))

(deftest ^{:stratum 1} test-create-uses-the-registry-options-and-the-ownership-label
  (let [[r [argv]] (run (constantly {}) #(network/create-network! podman "n1" "mfs0123abcd45" "attempt-1"
                                                                  [:isolated-network-create]))]
    (is (result/ok? r))
    (is (= ["network" "create" "--opt" "isolate=strict" "--interface-name" "mfs0123abcd45"
            "--label" "ai.miniforge.launch-attempt=attempt-1" "n1"]
           argv)))
  (testing "each option key the topology names, in order"
    (let [[_ [argv]] (run (constantly {}) #(network/create-network! podman "n1-net" "mfg0123abcd45" "attempt-1"
                                                                    [:isolated-network-create :gateway-route-metric]))]
      (is (= ["network" "create" "--opt" "isolate=strict" "--opt" "metric=200" "--interface-name" "mfg0123abcd45"
              "--label" "ai.miniforge.launch-attempt=attempt-1" "n1-net"]
             argv)))))

(deftest ^{:stratum 1} test-connect-attaches-the-container-and-names-a-failure
  (testing "given a runtime that attaches → ok naming the network, one `network connect` call"
    (let [[r calls] (run (constantly {}) #(network/connect! podman "c-net" "c"))]
      (is (= {:network "c-net"} (result/unwrap r)))
      (is (= [["network" "connect" "c-net" "c"]] calls))))
  (testing "given a runtime that cannot attach → attach failure naming both, with the runtime's reason"
    (let [[r _] (run (constantly {:exit 125 :err "no such network\n"}) #(network/connect! podman "c-net" "c"))]
      (is (= :egress/network-attach-failed (get-in r [:error :code])))
      (is (= {:network "c-net" :container "c"} (get-in r [:error :data])))
      (is (str/includes? (get-in r [:error :message]) "no such network")))))

(deftest ^{:stratum 1} test-the-create-and-the-facts-read-are-bounded-by-the-time-they-are-given
  (let [timed (fn [reply f]
                (let [seen (atom [])]
                  (with-redefs [oci-run/run-runtime-timed (fn [ms _d & args] (swap! seen conj [ms (first args)])
                                                            (merge {:exit 0 :out "" :err ""} reply))]
                    [(f) @seen])))
        create (fn [& ms] #(apply network/create-network! podman "n1" "mfs0123abcd45" "attempt-1"
                                  [:isolated-network-create] ms))]
    (testing "given no bound, as the gateway calls them → the create and the info call wait the release default"
      (is (= [[oci-run/default-release-timeout-ms "network"]] (second (timed {} (create)))))
      (is (= [[oci-run/default-release-timeout-ms "info"]] (second (timed {} #(network/runtime-facts podman))))))
    (testing "given a bound of 5 s → the create and the info call wait 5 s"
      (is (= [[5000 "network"]] (second (timed {} (create 5000)))))
      (is (= [[5000 "info"]] (second (timed {} #(network/read-runtime-facts podman 5000))))))
    (testing "given a create or an info call that bound stops → a :timeout failure naming the network and the
              bound, and facts marked :timed-out?"
      (let [[r] (timed {:exit 124 :timed-out? true} (create 5000))]
        (is (= :timeout (get-in r [:error :code])))
        (is (= {:network "n1" :timeout-ms 5000} (get-in r [:error :data]))))
      (is (= {:facts nil :timed-out? true}
             (first (timed {:exit 124 :timed-out? true} #(network/read-runtime-facts podman 5000))))))
    (testing "given a runtime that exits 124 itself → the create's own failure, not a timeout"
      (is (= :egress/network-create-failed (get-in (first (timed {:exit 124} (create 5000))) [:error :code]))))))

(deftest ^{:stratum 1} test-a-network-replaced-after-the-listing-survives
  ;; Between the listing and `rm`, the listed network goes and another
  ;; acquisition creates one under the same name. Removal names only the
  ;; listed id, so the replacement is never touched.
  (let [networks  (atom [own])
        [r calls] (run (fn [argv]
                         (case (second argv)
                           "rm" (do (reset! networks [foreign]) {:exit 1 :err "network not found"})
                           ((runtime-with @networks) argv)))
                       #(network/remove-network! podman "n1" "attempt-1"))]
    (is (= {:released? true :removed nil} (result/unwrap r)))
    (is (= [ls-argv ps-argv rm-argv ls-argv] calls))))

(deftest ^{:stratum 1} test-concurrent-derefs-make-one-read
  (let [reads   (atom 0)
        entered (promise)
        go      (promise)
        facts   (network/kept-once-read #(do (swap! reads inc) (deliver entered true) @go {:rootless "false"}))
        first-d (future @facts)
        _       (deref entered 5000 nil)
        waiter  (promise)
        t       (Thread. #(deliver waiter @facts))]
    (.start t)
    (testing "given a read in progress and a second deref → the second waits on the lock"
      (is (waiting? t)))
    (deliver go true)
    (testing "given the read done → both get its facts, read once"
      (is (= {:rootless "false"} (deref first-d 5000 nil)))
      (is (= {:rootless "false"} (deref waiter 5000 nil)))
      (is (= 1 @reads)))))

(deftest ^{:stratum 1} test-an-interrupted-wait-on-the-read-throws
  (let [reads   (atom 0)
        entered (promise)
        go      (promise)
        facts   (network/kept-once-read #(do (swap! reads inc) (deliver entered true) @go {:rootless "false"}))
        first-d (future @facts)
        _       (deref entered 5000 nil)
        outcome (promise)
        t       (Thread. #(deliver outcome (try+ @facts (catch InterruptedException e e))))]
    (.start t)
    (is (waiting? t))
    (.interrupt t)
    (testing "given a deref interrupted while it waits on the lock → InterruptedException, and it reads nothing"
      (is (instance? InterruptedException (deref outcome 5000 nil)))
      (is (= 1 @reads)))
    (deliver go true)
    (testing "given the first read done → its facts are kept"
      (is (= {:rootless "false"} (deref first-d 5000 nil)))
      (is (= {:rootless "false"} @facts))
      (is (= 1 @reads)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-removal-checks-the-label-and-never-forces
  (testing "given a network this attempt owns → listed by its label, its containers listed, removed by id without -f"
    (let [[r calls] (run (runtime-with [own]) #(network/remove-network! podman "n1" "attempt-1"))]
      (is (= {:released? true :removed "id-1"} (result/unwrap r)))
      (is (= [ls-argv ps-argv rm-argv] calls))))
  (testing "given a network with the name but another owner → it stays and counts as gone"
    (let [[r calls] (run (runtime-with [foreign]) #(network/remove-network! podman "n1" "attempt-1"))]
      (is (= {:released? true :removed nil} (result/unwrap r)))
      (is (= [ls-argv] calls))))
  (doseq [[state members] [["running" {"running-capsule" :running "other-capsule" :running}]
                           ["created, never started" {"created-capsule" :created}]
                           ["stopped" {"stopped-capsule" :stopped}]]]
    (testing (str "given a " state " container on the network → release fails naming it; nothing is removed")
      (let [[r calls] (run (with-members members) #(network/remove-network! podman "n1" "attempt-1"))]
        (is (= :egress/network-in-use (get-in r [:error :code])))
        (is (= (vec (keys members)) (get-in r [:error :data :containers])))
        (is (= [ls-argv ps-argv] calls)))))
  (testing "given a runtime that cannot list → release fails rather than guessing"
    (let [[r calls] (run (constantly {:exit 125}) #(network/remove-network! podman "n1" "attempt-1"))]
      (is (= :egress/network-remove-failed (get-in r [:error :code])))
      (is (= [ls-argv] calls))))
  (testing "given an rm that fails and a second listing that fails → a list failure"
    (let [[r calls] (run (answering {"rm" [{:exit 2}] "ls" [nil {:exit 125}]})
                         #(network/remove-network! podman "n1" "attempt-1"))]
      (is (= :egress/network-remove-failed (get-in r [:error :code])))
      (is (str/includes? (get-in r [:error :message]) "Could not list"))
      (is (= [ls-argv ps-argv rm-argv ls-argv] calls))))
  (testing "given an rm that fails, the network still owned and no container attached → a remove failure"
    (let [[r calls] (run (answering {"rm" [{:exit 2}]}) #(network/remove-network! podman "n1" "attempt-1"))]
      (is (= :egress/network-remove-failed (get-in r [:error :code])))
      (is (str/includes? (get-in r [:error :message]) "Could not remove"))
      (is (= [ls-argv ps-argv rm-argv ls-argv ps-argv] calls))))
  (testing "given an rm that fails after a container attached since the listing → in use, naming it"
    (let [[r calls] (run (answering {"rm" [{:exit 2}] "ps" [nil {:out "late-capsule\n"}]})
                         #(network/remove-network! podman "n1" "attempt-1"))]
      (is (= :egress/network-in-use (get-in r [:error :code])))
      (is (= ["late-capsule"] (get-in r [:error :data :containers])))
      (is (= [ls-argv ps-argv rm-argv ls-argv ps-argv] calls))))
  (testing "given a container listing that fails and the network still owned → a remove failure; nothing is removed"
    (let [[r calls] (run (answering {"ps" [{:exit 125}]}) #(network/remove-network! podman "n1" "attempt-1"))]
      (is (= :egress/network-remove-failed (get-in r [:error :code])))
      (is (str/includes? (get-in r [:error :message]) "Could not remove"))
      (is (= [ls-argv ps-argv ls-argv] calls))))
  (testing "given a container listing that fails and the network gone when listed again → released, removing nothing"
    (let [[r calls] (run (answering {"ps" [{:exit 125}] "ls" [nil {:out ""}]})
                         #(network/remove-network! podman "n1" "attempt-1"))]
      (is (= {:released? true :removed nil} (result/unwrap r)))
      (is (= [ls-argv ps-argv ls-argv] calls))))
  (testing "given a container listing that fails and a second network listing that fails → a list failure; nothing is removed"
    (let [[r calls] (run (answering {"ps" [{:exit 125}] "ls" [nil {:exit 125}]})
                         #(network/remove-network! podman "n1" "attempt-1"))]
      (is (= :egress/network-remove-failed (get-in r [:error :code])))
      (is (str/includes? (get-in r [:error :message]) "Could not list"))
      (is (= [ls-argv ps-argv ls-argv] calls)))))

(deftest ^{:stratum 2} test-facts-come-from-one-info-call
  (let [[facts calls] (run (constantly (info-out {})) #(network/runtime-facts podman))]
    (is (= {:rootless "false" :network-backend "netavark" :network-backend-version "netavark 1.17.2"
            :distribution "fedora" :distribution-variant "coreos" :distribution-version "44"
            :kernel "7.0.9-205.fc44.aarch64" :version "5.8.3"}
           facts))
    (is (= [["info" "--format" (str "{{.Host.Security.Rootless}}|{{.Host.NetworkBackend}}|"
                                    "{{.Host.NetworkBackendInfo.Version}}|{{.Host.Distribution.Distribution}}|"
                                    "{{.Host.Distribution.Variant}}|{{.Host.Distribution.Version}}|"
                                    "{{.Host.Kernel}}|{{.Version.Version}}")]]
           calls)))
  (testing "given an empty info field → the fields after it keep their places"
    (let [[facts] (run (constantly (info-out {4 ""})) #(network/runtime-facts podman))]
      (is (= "" (:distribution-variant facts)))
      (is (= "44" (:distribution-version facts))))))

(deftest ^{:stratum 2} test-only-a-qualified-runtime-gets-isolation
  (is (result/ok? (check (info-out {}))))
  (is (result/ok? (check (info-out {7 "5.9.0"}))))
  (doseq [[info fact] [[(info-out {0 "true"}) :rootless]
                       [(info-out {1 "cni"}) :network-backend]
                       [(info-out {2 "netavark 1.17.3"}) :network-backend-version]
                       [(info-out {3 "debian"}) :distribution]
                       [(info-out {4 ""}) :distribution-variant]
                       [(info-out {5 "45"}) :distribution-version]
                       [(info-out {6 "7.0.10-200.fc44.aarch64"}) :kernel]
                       [(info-out {7 "5.8.2"}) :version]
                       [(info-out {7 "5.8.3-dev"}) :version]
                       [(info-out {7 "5.9.0-rc.1"}) :version]
                       [{:out "false|netavark|5.8.3"} :info]
                       [{:out (str (str/join "|" measured) "|extra")} :info]
                       [{:exit 125 :out ""} :info]]]
    (testing (str "given info " (pr-str info) " → unqualified on " fact)
      (let [r (check info)]
        (is (= :egress/runtime-unqualified (get-in r [:error :code])))
        (is (= fact (get-in r [:error :data :fact])))
        (is (string? (get-in r [:error :message]))))))
  (is (str/includes? (get-in (check (info-out {7 "5.8.3-dev"})) [:error :message]) "not a release"))
  (is (str/includes? (get-in (check (info-out {7 "5.8.2"})) [:error :message]) "older than"))
  (is (str/includes? (get-in (check (info-out {3 "debian"})) [:error :message]) "fedora")))
