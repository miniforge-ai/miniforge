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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.gateway-sidecar-test
  "The model gateway sidecar's start and release (N11-delta-2 §5.8.9)
   against a fake runtime CLI: the order of the steps, the ownership label
   on each resource, the secret on stdin only, and removal of what a
   failed start made."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.descriptor :as descriptor]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.acquisition :as acq]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.dir-trust :as dir-trust]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.gateway :as gateway]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.gateway-acquire :as gateway-acquire]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.gateway-image :as gateway-image]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.gateway-sidecar :as sidecar]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.gateway-topology :as topology]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.process :as process]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.session-files :as session-files]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.throwables :as throwables]
   [ai.miniforge.dag-executor.protocols.impl.runtime.process :as runtime-process]
   [ai.miniforge.dag-executor.result :as result]
   [ai.miniforge.subprocess.interface :as subprocess]
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [slingshot.slingshot :refer [try+]])
  (:import
   (java.nio.file Files LinkOption)
   (java.nio.file.attribute FileAttribute PosixFilePermissions)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} podman (descriptor/make-descriptor {:runtime-kind :podman}))

(def ^{:stratum 0} image-id (str "sha256:" (apply str (repeat 64 "c"))))

(def ^{:stratum 0} container-id "A full container id, as `run -d` prints one." (apply str (repeat 64 "d")))

(def ^{:stratum 0} token "FAKEtokenFAKEtokenFAKEtokenFAKEtokenFAKEtok")

(def ^{:stratum 0} attempt "0123abcd-4567-89ef-0123-456789abcdef")

(def ^{:stratum 0} capsule "miniforge-task-0123abcd")

(def ^{:stratum 0} program-files
  "Classpath files that stand in for the gateway program."
  ["config/dag-executor/runtime/images.edn" "executor/docker/Dockerfile.task-gateway"])

(def ^{:stratum 0} resolved
  {:backend     :claude
   :declaration {:credential-env "ANTHROPIC_API_KEY" :token-env "ANTHROPIC_AUTH_TOKEN"
                 :base-url-env "ANTHROPIC_BASE_URL" :upstream "https://api.anthropic.com"}
   :upstream    "https://api.anthropic.com"
   :build-timeout-ms 900000
   :value       (constantly "sk-ant-api03-FAKE-TEST-VALUE-notarealkey0notarealkey0")})

(def ^{:stratum 0} evidence-line {:route "POST /v1/messages" :status 200 :reason nil :ms 12})

(def ^{:stratum 0} nanos-per-ms 1000000)

(def ^{:stratum 0} ready-wait-ms "The ready wait the clock test gives." 20)

(def ^{:stratum 0} read-ms "How long the clock test's fake read of the logs takes." 30)

(defn- ^{:stratum 0} mode
  [path]
  (PosixFilePermissions/toString (Files/getPosixFilePermissions (.toPath (io/file path)) (make-array LinkOption 0))))

(defn- ^{:stratum 0} program-root
  "The program directory with name prefix `prefix` that `path` is in, or is."
  [prefix path]
  (->> (iterate #(.getParentFile ^java.io.File %) (io/file (str path)))
       (take-while some?)
       (filter #(sidecar/owned-dir? % prefix))
       first))

(defn- ^{:stratum 0} staged-dir
  "The program directory the sidecar's `run` mounted, from `rt`'s calls."
  [rt]
  (some (fn [args] (when (= "run" (first args))
                     (first (str/split (second (drop-while #(not= "-v" %) args)) #":"))))
        @(:calls rt)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} fake-runtime
  "A runtime CLI that keeps the networks and the sidecar it creates, with
   their labels, and answers as Podman does. `fail` is a set of the steps
   that exit 1: :create, :run, :deliver, :inspect or :network-rm; with
   :create-stopped the create makes its network, then its runner's
   timeout stops it (`:timed-out?`). The
   gateway reports ready once its secret arrives, unless `never-ready?`;
   `inspect` reports it stopped when `exits?`. `interrupt` names where the thread is
   interrupted: :run ends that command as the real helpers do (exit 130,
   the flag left set) and :logs sets the flag during a read of the logs.
   `throws` names the step that throws: :deliver throws an IOException,
   :deliver-wrapped an ex-info whose cause is an AssertionError. While
   the flag is set, every command ends at once with exit 130, as a real
   one does. Each `run` prints a new full id, kept in `:ids` by name; the
   secret's `exec` and `logs` reach the container a name holds now, or the
   one an id names, and `:delivered` holds the ids the secret reached.
   Once stopped, the gateway's stdout ends with its drained line, counting
   `requests` (default 1), unless `undrained?`. `timeouts` holds each
   command's runtime timeout. An unfiltered `ps` or `network ls` lists
   every name it holds. Returns
   `{:calls atom :stdin atom :ids atom :delivered atom :timeouts atom :timed f :process f}`."
  [{:keys [fail never-ready? exits? interrupt throws undrained? requests] :or {fail #{} requests 1}}]
  (let [calls    (atom [])
        timeouts (atom {})
        stopped  (atom false)
        stdin    (atom [])
        networks (atom {})
        sidecars (atom {})
        ids      (atom {})
        delivered (atom #{})
        logs-read (atom false)
        target   (fn [container] (get @ids container container))
        answer   (fn [args]
                   (let [[a b] args
                         label (some (fn [[k v]] (when (= "--label" k) v)) (partition 2 1 args))]
                     (cond
                       (= ["ps" "-a" "--format" "{{.Names}}"] args)
                       {:exit 0 :out (apply str (map #(str % "\n") (keys @sidecars)))}

                       (= ["network" "ls" "--format" "{{.Name}}"] args)
                       {:exit 0 :out (apply str (map #(str % "\n") (keys @networks)))}

                       (= ["network" "create"] [a b])
                       (if (fail :create)
                         {:exit 1 :err "FAKE create error"}
                         (do (swap! networks assoc (last args) {:id (str "net-" (count @networks)) :label label})
                             (if (fail :create-stopped) {:exit 124 :timed-out? true} {:exit 0})))

                       (= ["network" "ls"] [a b])
                       {:exit 0 :out (apply str (for [[n {:keys [id] l :label}] @networks
                                                      :when (str/ends-with? (last args) (str l))]
                                                  (str n " " id "\n")))}

                       (= ["network" "rm"] [a b])
                       (if (fail :network-rm)
                         {:exit 1 :err "FAKE in use"}
                         (do (swap! networks #(into {} (remove (fn [[_ v]] (= (last args) (:id v)))) %))
                             {:exit 0}))

                       (= "run" a)
                       (cond
                         (fail :run)          {:exit 1 :err "FAKE run error"}
                         (= :run interrupt)   (do (.interrupt (Thread/currentThread))
                                                  {:exit 130 :err "FAKE interrupted"})
                         :else
                         (let [n  (second (drop-while #(not= "--name" %) args))
                               id (format "%064x" (inc (count @calls)))]
                           (swap! sidecars assoc n label)
                           (swap! ids assoc n id)
                           {:exit 0 :out (str id "\n")}))

                       (= "logs" a)
                       (do (when (and (= :logs interrupt) (compare-and-set! logs-read false true))
                             (.interrupt (Thread/currentThread)))
                           {:exit 0 :out (str (when (and (@delivered (target (last args))) (not never-ready?))
                                                (str "{:model-gateway/ready true}\n" (pr-str evidence-line) "\n"))
                                              (when (and @stopped (not undrained?))
                                                (str (pr-str {:model-gateway/drained true
                                                              :model-gateway/requests requests})
                                                     "\n")))})

                       (= "stop" a)
                       (do (reset! stopped true) {:exit 0})

                       (= "inspect" a)
                       (if (fail :inspect)
                         {:exit 1 :err "FAKE inspect error"}
                         {:exit 0 :out (if exits? "false\n" "true\n")})

                       (= "ps" a)
                       {:exit 0 :out (apply str (for [[n l] @sidecars
                                                      :when (some #{(str "name=^" n "$")} args)
                                                      :when (some #{(str "label=" l)} args)]
                                                  (str (get @ids n) "\n")))}

                       (= "rm" a)
                       (do (swap! sidecars #(into {} (remove (fn [[n _]] (= (last args) (get @ids n)))) %)) {:exit 0})

                       :else {:exit 0})))]
    {:calls    calls
     :timeouts timeouts
     :stdin    stdin
     :networks networks
     :sidecars sidecars
     :ids      ids
     :delivered delivered
     :timed    (fn [ms _d & args]
                 (swap! calls conj (vec args))
                 (swap! timeouts assoc (first args) ms)
                 (if (.isInterrupted (Thread/currentThread))
                   {:exit 130 :out "" :err "FAKE interrupted"}
                   (merge {:out "" :err ""} (answer (vec args)))))
     :process  (fn [_ms _d args & {:keys [stdin-bytes]}]
                 (swap! calls conj (vec args))
                 (when stdin-bytes (swap! stdin conj (String. ^bytes stdin-bytes "UTF-8")))
                 (cond
                   (.isInterrupted (Thread/currentThread)) {:exit 130 :out "" :err "FAKE interrupted"}
                   (and stdin-bytes (= :deliver throws))   (throw (java.io.IOException. "FAKE pipe closed"))
                   (and stdin-bytes (= :deliver-wrapped throws))
                   (throw (ex-info "FAKE wrapped" {} (AssertionError. "FAKE fatal")))
                   (and stdin-bytes (fail :deliver))       {:exit 1 :out "" :err "FAKE exec error"}
                   :else (do (when stdin-bytes (swap! delivered conj (target (nth args 2))))
                             (merge {:out "" :err ""} (answer (vec args))))))}))

(defn- ^{:stratum 1} launch
  []
  {:attempt        attempt
   :container-name capsule
   :topology       (result/unwrap (topology/topology :standard capsule attempt :claude))
   :resolved       resolved
   :token          token
   :lifetime-ms    725000
   :program-files  program-files
   :image-wait-ms  1000})

(defn- ^{:stratum 1} with-runtime
  "Calls `f` with the fake runtime `rt` and an image build that gives
   `image-id`."
  [rt f]
  (with-redefs [process/run-runtime-timed         (:timed rt)
                process/run-runtime-process-timed (:process rt)
                gateway-image/ensure-image!       (fn [_d _wait _build] (result/ok {:image image-id :built? false}))]
    (f)))

(deftest ^{:stratum 1} test-the-program-directory-holds-the-files-and-config-readable-by-all
  (let [config {:port 8790 :upstream {:host "upstream.invalid" :port 443} :headers ["x-api-key" "anthropic-version"]}
        r      (binding [*print-length* 1 *print-level* 1] (sidecar/stage-program! program-files config attempt))
        dir    (get-in r [:data :dir])]
    (try
      (is (result/ok? r))
      (is (sidecar/owned-dir? dir (sidecar/program-dir-prefix attempt)) "the name records the attempt")
      (is (= (slurp (io/resource (first program-files))) (slurp (io/file dir "src" (first program-files)))))
      (is (= config (edn/read-string (slurp (io/file dir gateway/config-name))))
          "the caller's printer bindings do not truncate the configuration")
      (is (= "rwxr-xr-x" (mode dir)))
      (is (= "rwxr-xr-x" (mode (io/file dir "src" "config"))))
      (is (= "rw-r--r--" (mode (io/file dir gateway/config-name))))
      (finally (some-> dir session-files/delete-tree!))))
  (testing "a file not on the classpath is refused, naming it"
    (let [r (sidecar/stage-program! ["no/such/gateway.clj"] {} attempt)]
      (is (= :egress/gateway-program-missing (get-in r [:error :code])))
      (is (str/includes? (get-in r [:error :message]) "no/such/gateway.clj"))))
  (testing "a throw while the directory is filled removes it and propagates"
    (let [made (atom nil)]
      (with-redefs [session-files/set-mode! (fn [path _]
                                              (reset! made (str path))
                                              (throw (java.io.IOException. "FAKE chmod")))]
        (is (thrown-with-msg? java.io.IOException #"FAKE chmod" (sidecar/stage-program! program-files {} attempt))))
      (is (not (.exists (io/file @made)))))))

(deftest ^{:stratum 1} test-the-program-directory-opens-to-others-only-after-its-contents
  ;; With a umask such as 000, the copied files and the directories under
  ;; the root are writable by all until their modes are set.
  (testing "given nested program files → the directory stays owner-only until every path in it has its mode, and opens last"
    (let [prefix (sidecar/program-dir-prefix attempt)
          calls  (atom [])
          real   session-files/set-mode!
          r      (with-redefs [session-files/set-mode! (fn [path m]
                                                         (swap! calls conj [(str path) (mode (program-root prefix path))])
                                                         (real path m))]
                   (sidecar/stage-program! program-files {} attempt))
          dir    (get-in r [:data :dir])]
      (try
        (is (result/ok? r))
        (is (= dir (first (last @calls))) "the directory's own mode is set last")
        (is (every? #(= "rwx------" (second %)) @calls) "no path's mode is set after the directory opens")
        (finally (some-> dir session-files/delete-tree!))))))

(deftest ^{:stratum 1} test-a-temp-root-others-could-change-is-refused-before-any-directory
  (let [root  (Files/createTempDirectory "gateway-root-" (make-array FileAttribute 0))
        stage #(with-redefs [sidecar/temp-root (constantly (str root))]
                 (sidecar/stage-program! program-files {} attempt))]
    (try
      (Files/setAttribute root "unix:mode" (int 0777) dir-trust/no-follow)
      (testing "given a temp root writable by all without the sticky bit → refused, naming it, and nothing is made in it"
        (let [r (stage)]
          (is (= :egress/gateway-program-dir-unsafe (get-in r [:error :code])))
          (is (str/includes? (get-in r [:error :message])
                             (str (.toRealPath root (make-array LinkOption 0)) ", the model gateway's temp root")))
          (is (str/includes? (get-in r [:error :message]) "mode 777"))
          (is (empty? (.list (.toFile root))))))
      (testing "given a file system with no owner and mode to check → refused, and nothing is made"
        (let [r (with-redefs [dir-trust/unix-view? (constantly false)] (stage))]
          (is (= :egress/gateway-program-dir-unsafe (get-in r [:error :code])))
          (is (str/includes? (get-in r [:error :message]) "gives no POSIX owner and mode"))
          (is (empty? (.list (.toFile root))))))
      (testing "given no process uid to read → refused, naming the id program, and nothing is made"
        (let [r (with-redefs [dir-trust/process-uid (constantly nil)] (stage))]
          (is (= :egress/gateway-program-dir-unsafe (get-in r [:error :code])))
          (is (str/includes? (get-in r [:error :message]) (str "could not be read from " dir-trust/id-program " -u")))
          (is (empty? (.list (.toFile root))))))
      (finally (Files/deleteIfExists root)))))

(deftest ^{:stratum 1} test-the-program-directory-is-made-in-the-temp-roots-real-path
  (let [base (Files/createTempDirectory "gateway-base-" (make-array FileAttribute 0))
        root (Files/createTempDirectory base "gateway-root-" (make-array FileAttribute 0))
        link (Files/createSymbolicLink (.resolve base "link") root (make-array FileAttribute 0))]
    (try
      (let [r (with-redefs [sidecar/temp-root (constantly (str link))]
                (sidecar/stage-program! program-files {} attempt))]
        (testing "given a temp root reached through a link → the directory is made in the root's real path"
          (is (result/ok? r))
          (is (= (str (.toRealPath root (make-array LinkOption 0)))
                 (.getParent (io/file (get-in r [:data :dir])))))))
      (finally (session-files/delete-tree! (str base))))))

(deftest ^{:stratum 1} test-a-program-directory-that-is-not-this-users-directory-is-refused-and-nothing-is-written-through-it
  (let [root   (Files/createTempDirectory "gateway-root-" (make-array FileAttribute 0))
        target (Files/createTempDirectory root "gateway-target-" (make-array FileAttribute 0))
        kept   (io/file (.toFile target) "kept")
        check  dir-trust/check-made-dir]
    (try
      (spit kept "FAKE kept")
      (session-files/set-mode! (.toPath kept) "rw-------")
      (let [r (with-redefs [sidecar/temp-root        (constantly (str root))
                            dir-trust/check-made-dir (fn [made own]
                                                       (Files/delete made)
                                                       (Files/createSymbolicLink made target (make-array FileAttribute 0))
                                                       (check made own))]
                (sidecar/stage-program! program-files {} attempt))]
        (testing "given the program directory's name holding a link to a directory of this user → refused, naming it"
          (is (= :egress/gateway-program-dir-unsafe (get-in r [:error :code])))
          (is (str/includes? (get-in r [:error :message]) "is not a directory that this process's user owns")))
        (testing "given the same → nothing in the link's target is written or has its mode changed, and the link is removed"
          (is (= ["kept"] (vec (.list (.toFile target)))))
          (is (= "FAKE kept" (slurp kept)))
          (is (= "rw-------" (mode kept)))
          (is (= "rwx------" (mode (str target))))
          (is (= [(str (.getFileName target))] (vec (.list (.toFile root)))))))
      (finally (session-files/delete-tree! (str root))))))

(deftest ^{:stratum 1} test-a-refused-program-directory-that-cannot-be-deleted-keeps-the-refusal
  (let [root   (Files/createTempDirectory "gateway-root-" (make-array FileAttribute 0))
        delete session-files/delete-tree!]
    (try
      (let [r   (with-redefs [sidecar/temp-root          (constantly (str root))
                              dir-trust/check-made-dir   (constantly {:status :not-own-dir
                                                                      :row    {:path "FAKE" :uid 4242 :mode 040755 :dir? true}})
                              session-files/delete-tree! (fn [_] (throw (java.io.IOException. "FAKE cannot delete")))]
                  (sidecar/stage-program! program-files {} attempt))
            dir (get-in r [:error :data :release-record :program-dir])]
        (testing "given a refused program directory whose deletion throws → the refusal is returned, not a throw"
          (is (= :egress/gateway-program-dir-unsafe (get-in r [:error :code]))))
        (testing "given the same refusal → the failed deletion and the record to release again ride on it"
          (is (= :egress/gateway-release-failed (get-in r [:error :data :cleanup :code])))
          (is (str/includes? (get-in r [:error :message]) "FAKE cannot delete"))
          (is (= attempt (get-in r [:error :data :release-record :attempt])))
          (is (sidecar/owned-dir? dir (sidecar/program-dir-prefix attempt)))))
      (finally (delete (str root))))))

(deftest ^{:stratum 1} test-a-refused-program-directory-whose-delete-throws-an-error-keeps-the-refusal-and-the-record
  (let [root   (Files/createTempDirectory "gateway-root-" (make-array FileAttribute 0))
        delete session-files/delete-tree!]
    (try
      (let [e    (with-redefs [sidecar/temp-root          (constantly (str root))
                               dir-trust/check-made-dir   (constantly {:status :not-own-dir
                                                                       :row    {:path "FAKE" :uid 4242 :mode 040755 :dir? true}})
                               session-files/delete-tree! (fn [_] (throw (AssertionError. "FAKE disk")))]
                   (try+ (sidecar/stage-program! program-files {} attempt) nil
                         (catch Object _ (:throwable &throw-context))))
            tree (throwables/suppressed-tree e)]
        (testing "given a refused program directory whose delete throws an Error → that Error, the refusal on it"
          (is (= "FAKE disk" (ex-message e)))
          (is (= [:egress/gateway-program-dir-unsafe]
                 (keep #(get-in (::acq/outcome (ex-data %)) [:error :code]) tree))))
        (testing "given the same → the directory's record on it, for a release to retry"
          (is (some #(sidecar/owned-dir? % (sidecar/program-dir-prefix attempt))
                    (keep #(get-in (ex-data %) [:release-record :program-dir]) tree)))))
      (finally (delete (str root))))))

(deftest ^{:stratum 1} test-the-ready-wait-bounds-each-read-and-ignores-a-late-ready-line
  (let [limits (atom [])
        now    (atom 0)
        clock  {:clock/now-ns (partial deref now)
                :clock/pause! (fn [ms] (swap! now + (* ms nanos-per-ms)))}]
    (with-redefs [process/run-runtime-timed (fn [ms _d & args]
                                              (swap! limits conj ms)
                                              (swap! now + (* read-ms nanos-per-ms))
                                              {:exit 0 :err ""
                                               :out  (if (= "logs" (first args)) "{:model-gateway/ready true}\n" "true\n")})]
      (let [r (sidecar/await-ready! podman (gateway/sidecar-name-for capsule) container-id ready-wait-ms clock)]
        (testing "given a read of the logs that takes longer than the whole wait → its ready line is not counted"
          (is (str/includes? (get-in r [:error :message]) "did not report ready within 20 ms")))
        (testing "given the same wait → each read is bounded by the time left"
          (is (= [ready-wait-ms] @limits)))))))

(deftest ^{:stratum 1} test-the-no-record-check-matches-whole-names-and-fails-on-a-failed-listing
  (let [names   ["c-gateway" "c-net"]
        check   (fn [answers]
                  (with-redefs [process/run-runtime-timed
                                (fn [_ms _d & args] (merge {:exit 0 :out "" :err ""} (get answers (first args))))]
                    (sidecar/check-unowned podman "c" names)))]
    (testing "given names that only contain an expected one → nil"
      (is (nil? (check {"ps"      {:out "c-gateway-2\nold-c-gateway\n"}
                        "network" {:out "c-net0\nc\n"}}))))
    (testing "given a container listed with several names, one expected → that name is found"
      (is (= ["c-gateway"] (get-in (check {"ps" {:out "x,c-gateway\n"}}) [:error :data :containers]))))
    (doseq [kind ["ps" "network"]]
      (testing (str "given a " kind " listing that fails → :egress/gateway-release-failed")
        (is (= :egress/gateway-release-failed
               (get-in (check {kind {:exit 125 :err "FAKE no runtime"}}) [:error :code])))))))

(deftest ^{:stratum 1} test-a-ready-line-counts-only-with-a-state-read-that-reports-running
  (testing "given a ready line and a state read that fails each time → readiness is not accepted and the wait runs out"
    (let [now   (atom 0)
          reads (atom [])
          clock {:clock/now-ns (partial deref now)
                 :clock/pause! (fn [ms] (swap! now + (* ms nanos-per-ms)))}
          r     (with-redefs [process/run-runtime-timed (fn [_ms _d & args]
                                                          (swap! reads conj [(first args) (last args)])
                                                          (if (= "logs" (first args))
                                                            {:exit 0 :out "{:model-gateway/ready true}\n" :err ""}
                                                            {:exit 1 :out "" :err "FAKE inspect error"}))]
                  (sidecar/await-ready! podman (gateway/sidecar-name-for capsule) container-id ready-wait-ms clock))]
      (is (str/includes? (get-in r [:error :message]) "did not report ready within 20 ms"))
      (is (str/includes? (get-in r [:error :message]) (gateway/sidecar-name-for capsule)) "the message names the sidecar")
      (is (= [["logs" container-id] ["inspect" container-id]] @reads)
          "the state is read after the logs, both by the id, and once the wait is over nothing is read"))))

(deftest ^{:stratum 1} test-the-run-step-returns-the-full-id-the-runtime-printed
  (doseq [[label r expected] [["given a full id and a newline → that id"
                               {:exit 0 :out (str container-id "\n") :err ""} {:sidecar/id container-id}]
                              ["given a short id → refused" {:exit 0 :out (subs container-id 0 12) :err ""}
                               "printed no full container id"]
                              ["given a name → refused" {:exit 0 :out "sidecar-id\n" :err ""}
                               "printed no full container id"]
                              ["given a line before the id → refused"
                               {:exit 0 :out (str "FAKE notice\n" container-id "\n") :err ""}
                               "printed no full container id"]
                              ["given nothing → refused" {:exit 0 :out "" :err ""} "printed no full container id"]
                              ["given a failed run → refused with the runtime's stderr"
                               {:exit 1 :out "" :err "FAKE run error"} "FAKE run error"]]]
    (testing label
      (let [out (with-redefs [process/run-runtime-process-timed (fn [_ms _d _args & _] r)]
                  (sidecar/run-sidecar! podman "miniforge-task-0123abcd-gw" ["run" "-d"]))]
        (if (map? expected)
          (is (= expected (:data out)))
          (do (is (= :egress/gateway-start-failed (get-in out [:error :code])))
              (is (str/includes? (get-in out [:error :message]) expected))
              (is (str/includes? (get-in out [:error :message]) "miniforge-task-0123abcd-gw"))))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-start-creates-the-network-then-the-sidecar-delivers-on-stdin-and-waits-for-ready
  (let [rt (fake-runtime {})
        r  (with-runtime rt #(sidecar/start! podman (launch)))
        {:keys [program-dir] :as record} (:data r)
        side (gateway/sidecar-name-for capsule)
        id   (get @(:ids rt) side)
        net  (str capsule "-net")]
    (try
      (is (result/ok? r))
      (is (= {:attempt attempt :sidecar side :drain-ms gateway/default-drain-ms :networks [net] :capsule-attach [net]}
             (dissoc record :program-dir)))
      (is (= 725000 (:lifetime-ms (edn/read-string (slurp (io/file program-dir gateway/config-name)))))
          "the staged config holds the launch's lifetime")
      (let [[create run deliver logs state & more] @(:calls rt)]
        (is (= ["network" "create" "--opt" "isolate=strict" "--opt" "metric=200"] (take 6 create)))
        (is (= ["--label" (str "ai.miniforge.launch-attempt=" attempt) net] (take-last 3 create)))
        (is (= (gateway/sidecar-run-args podman image-id side [net] attempt program-dir) run))
        (is (= (gateway/deliver-args id) deliver) "the secret goes to the id the run printed")
        (is (= ["logs" id] logs))
        (is (= ["inspect" "--format" "{{.State.Running}}" id] state) "the state is read after the ready line")
        (is (empty? more) "ready at the first read"))
      (is (= [(String. ^bytes (gateway/secret-bytes resolved token) "UTF-8")] @(:stdin rt))
          "the secret goes to stdin, once")
      (is (not-any? #(some (fn [a] (or (str/includes? a token) (str/includes? a ((:value resolved))))) %) @(:calls rt))
          "no argv holds the token or the value")
      (testing "release stops the sidecar, reads the evidence, then removes the sidecar, the network and the directory"
        (reset! (:calls rt) [])
        (let [released (with-runtime rt #(sidecar/release! podman record))]
          (is (= {:released? true :evidence/model-gateway [evidence-line]} (:data released)))
          (is (= [["stop" "-t" "6" id] ["logs" id] ["rm" "-f" id]]
                 (filter #(#{"stop" "logs" "rm"} (first %)) @(:calls rt)))
              "stopped, read and removed in that order, by the id of the sidecar that carries the label")
          (is (= (+ 6000 process/default-release-timeout-ms) (get @(:timeouts rt) "stop"))
              "the stop's runtime timeout is its grace and the release timeout")
          (is (empty? @(:sidecars rt)))
          (is (empty? @(:networks rt)))
          (is (not (.exists (io/file program-dir))))))
      (finally (some-> program-dir session-files/delete-tree!)))))

(deftest ^{:stratum 2} test-a-container-that-takes-the-sidecars-name-after-its-run-gets-nothing
  (testing "given another container that takes the sidecar's name once its run returns → the secret, the logs and the state read reach the container the run printed"
    (let [rt      (fake-runtime {})
          side    (gateway/sidecar-name-for capsule)
          printed (atom nil)
          rt2     (assoc rt :process (let [f (:process rt)]
                                       (fn [ms d args & opts]
                                         (let [r (apply f ms d args opts)]
                                           (when (= "run" (first args))
                                             (reset! printed (str/trim (:out r)))
                                             (swap! (:ids rt) assoc side (format "%064x" 999)))
                                           r))))
          r       (with-redefs [sidecar/ready-timeout-ms 200]
                    (with-runtime rt2 #(sidecar/start! podman (launch))))]
      (try
        (is (result/ok? r))
        (is (= #{@printed} @(:delivered rt)) "the secret reached only the container the run started")
        (is (= [(gateway/deliver-args @printed) ["logs" @printed] ["inspect" "--format" "{{.State.Running}}" @printed]]
               (filter #(#{"exec" "logs" "inspect"} (first %)) @(:calls rt))))
        (finally (some-> r :data :program-dir session-files/delete-tree!))))))

(deftest ^{:stratum 2} test-a-failed-start-removes-what-it-made
  (doseq [[fail code text] [[:create :egress/network-create-failed "FAKE create error"]
                            [:run :egress/gateway-start-failed "FAKE run error"]
                            [:deliver :egress/gateway-start-failed "FAKE exec error"]]]
    (let [rt (fake-runtime {:fail #{fail}})
          r  (with-runtime rt #(sidecar/start! podman (launch)))]
      (is (= code (get-in r [:error :code])) (pr-str fail))
      (is (str/includes? (get-in r [:error :message]) text) (pr-str fail))
      (is (empty? @(:sidecars rt)) (pr-str fail))
      (is (empty? @(:networks rt)) (pr-str fail))))
  (testing "given a network create its runner's 120 s timeout stops, after the runtime made the network → :timeout
            naming the network and the bound, no sidecar run, and the network removed"
    (let [rt (fake-runtime {:fail #{:create-stopped}})
          r  (with-runtime rt #(sidecar/start! podman (launch)))]
      (is (= :timeout (get-in r [:error :code])))
      (is (= process/default-release-timeout-ms (get-in r [:error :data :timeout-ms])))
      (is (not-any? #(= "run" (first %)) @(:calls rt)))
      (is (empty? @(:sidecars rt)))
      (is (empty? @(:networks rt)))))
  (testing "a gateway that never reports ready is removed too"
    (let [rt (fake-runtime {:never-ready? true})]
      (with-redefs [sidecar/ready-timeout-ms 20]
        (let [r (with-runtime rt #(sidecar/start! podman (launch)))]
          (is (str/includes? (get-in r [:error :message]) "did not report ready within 20 ms"))
          (is (empty? @(:sidecars rt)))
          (is (empty? @(:networks rt))))))))

(deftest ^{:stratum 2} test-a-throw-or-an-interrupt-during-start-removes-what-it-made
  (doseq [[label opts thrown] [["an interrupt while it waits for ready" {:never-ready? true :interrupt :logs}
                                InterruptedException]
                               ["a step that throws" {:throws :deliver} java.io.IOException]]]
    (let [rt       (fake-runtime opts)
          [e flag] (with-runtime rt #(let [e (try (sidecar/start! podman (launch)) nil (catch Throwable t t))]
                                       [e (Thread/interrupted)]))]
      (is (instance? thrown e) label)
      (is (= (= InterruptedException thrown) flag) (str label ": the interrupt flag"))
      (is (empty? @(:sidecars rt)) label)
      (is (empty? @(:networks rt)) label)
      (is (not (.exists (io/file (staged-dir rt)))) label))))

(deftest ^{:stratum 2} test-a-step-an-interrupt-ended-is-removed-with-the-flag-cleared
  (let [rt       (fake-runtime {:interrupt :run})
        [r flag] (with-runtime rt #(let [r (sidecar/start! podman (launch))] [r (Thread/interrupted)]))]
    (is (= :egress/gateway-start-failed (get-in r [:error :code])))
    (is flag "the interrupt is set again for the caller")
    (is (nil? (get-in r [:error :data :cleanup])))
    (is (empty? @(:networks rt)))
    (is (not (.exists (io/file (staged-dir rt)))))))

(deftest ^{:stratum 2} test-a-removal-that-fails-after-a-failed-start-is-reported
  (let [rt (fake-runtime {:fail #{:run :network-rm}})
        r  (with-runtime rt #(sidecar/start! podman (launch)))]
    (is (= :egress/gateway-start-failed (get-in r [:error :code])))
    (is (= :egress/network-remove-failed (get-in r [:error :data :cleanup :code])))
    (is (str/includes? (get-in r [:error :message]) "FAKE run error"))
    (is (str/includes? (get-in r [:error :message]) (str capsule "-net")) "the message names what stayed")
    (is (= [(str capsule "-net")] (get-in r [:error :data :release-record :networks])) "the record to release again")
    (is (not-any? #(str/includes? (pr-str r) %) [token ((:value resolved))]) "no secret in the failure")
    (is (not (.exists (io/file (staged-dir rt)))))))

(deftest ^{:stratum 2} test-a-sidecar-that-exits-fails-without-waiting
  (let [rt (fake-runtime {:never-ready? true :exits? true})
        r  (with-runtime rt #(sidecar/start! podman (launch)))]
    (is (str/includes? (get-in r [:error :message]) "exited during its start"))
    (is (= 1 (count (filter #(= "inspect" (first %)) @(:calls rt)))) "one state check, no waiting")
    (is (empty? @(:sidecars rt)))
    (is (empty? @(:networks rt)))))

(deftest ^{:stratum 2} test-a-sidecar-that-prints-ready-then-exits-is-not-started
  (testing "given a ready line in the logs and a sidecar the runtime then reports stopped → the start fails and removes it"
    (let [rt (fake-runtime {:exits? true})
          r  (with-runtime rt #(sidecar/start! podman (launch)))]
      (is (= :egress/gateway-start-failed (get-in r [:error :code])))
      (is (str/includes? (get-in r [:error :message]) "exited during its start"))
      (is (empty? @(:sidecars rt)))
      (is (empty? @(:networks rt)))
      (is (not (.exists (io/file (staged-dir rt))))))))

(deftest ^{:stratum 2} test-a-start-whose-state-reads-all-fail-ends-at-the-deadline-and-removes-the-sidecar
  (testing "given a ready line and an inspect that fails on every read → the start fails at the deadline, not past it, and leaves nothing"
    (let [rt    (fake-runtime {:fail #{:inspect}})
          now   (atom 0)
          clock {:clock/now-ns (partial deref now)
                 :clock/pause! (fn [ms] (swap! now + (* ms nanos-per-ms)))}
          r     (with-redefs [sidecar/ready-timeout-ms ready-wait-ms
                              sidecar/system-clock     clock]
                  (with-runtime rt #(sidecar/start! podman (launch))))]
      (is (str/includes? (get-in r [:error :message]) "did not report ready within 20 ms"))
      (is (= (* ready-wait-ms nanos-per-ms) @now) "the wait ends at the deadline")
      (is (= 1 (count (filter #(= "inspect" (first %)) @(:calls rt)))) "no state read after the deadline")
      (is (empty? @(:sidecars rt)))
      (is (empty? @(:networks rt)))
      (is (not (.exists (io/file (staged-dir rt))))))))

(deftest ^{:stratum 2} test-a-refused-image-or-gate-creates-nothing
  (let [rt (fake-runtime {})]
    (with-redefs [process/run-runtime-timed         (:timed rt)
                  process/run-runtime-process-timed (:process rt)
                  gateway-image/ensure-image!       (fn [_d _wait _build] (result/err :egress/gateway-image-building "FAKE" {}))]
      (is (= :egress/gateway-image-building (get-in (sidecar/start! podman (launch)) [:error :code]))))
    (with-runtime rt #(is (= :security-policy-violation
                             (get-in (sidecar/start! podman (assoc (launch) :token (subs image-id 7 50))) [:error :code]))
                          "a token the gate finds in the argv"))
    (is (empty? @(:calls rt)) "no runtime command ran")))

(deftest ^{:stratum 2} test-start-gives-the-image-build-the-resolved-gateways-ceiling
  (testing "given a resolved gateway whose :build-timeout-ms is 1800000 → the image build is given 1800000"
    (let [seen (atom [])
          rt   (fake-runtime {})]
      (with-redefs [process/run-runtime-timed         (:timed rt)
                    process/run-runtime-process-timed (:process rt)
                    gateway-image/ensure-image!       (fn [_d wait build]
                                                        (swap! seen conj [wait build])
                                                        (result/err :egress/gateway-image-building "FAKE" {}))]
        (sidecar/start! podman (assoc-in (launch) [:resolved :build-timeout-ms] 1800000)))
      (is (= [[1000 1800000]] @seen) "the acquisition's wait and the declared ceiling")
      (is (empty? @(:calls rt)) "no runtime command ran"))))

(deftest ^{:stratum 2} test-a-gate-refusal-keeps-the-refusal-when-its-directory-cannot-be-removed
  (let [rt     (fake-runtime {})
        delete session-files/delete-tree!
        r      (with-redefs [session-files/delete-tree! (fn [_] (throw (java.io.IOException. "FAKE cannot delete")))]
                 (with-runtime rt #(sidecar/start! podman (assoc (launch) :token (subs image-id 7 50)))))
        dir    (get-in r [:error :data :release-record :program-dir])]
    (try
      (testing "given a gate refusal whose program directory cannot be deleted → the refusal is returned, not a throw"
        (is (= :security-policy-violation (get-in r [:error :code]))))
      (testing "given the same refusal → the failed removal and the record to release again ride on it"
        (is (= :egress/gateway-release-failed (get-in r [:error :data :cleanup :code])))
        (is (str/includes? (get-in r [:error :message]) "FAKE cannot delete"))
        (is (sidecar/owned-dir? dir (sidecar/program-dir-prefix attempt))))
      (testing "given the same refusal → no runtime command ran"
        (is (empty? @(:calls rt))))
      (finally (some-> dir delete)))))

(deftest ^{:stratum 2} test-release-removes-only-what-carries-its-label-and-reports-a-network-in-use
  (let [rt     (fake-runtime {})
        record (:data (with-runtime rt #(sidecar/start! podman (launch))))]
    (testing "another acquisition's record removes nothing and reads no evidence"
      (doseq [other ["another-attempt" (subs attempt 0 8)]]
        (reset! (:calls rt) [])
        (let [r (with-runtime rt #(sidecar/release! podman (assoc record :attempt other)))]
          (is (= {:reason :no-sidecar} (get-in r [:data :evidence/model-gateway-unavailable])) other)
          (is (not (contains? (:data r) :evidence/model-gateway)) other)
          (is (not-any? #(= "logs" (first %)) @(:calls rt)) other))
        (is (= 1 (count @(:sidecars rt))) other)
        (is (= 1 (count @(:networks rt))) other)
        (is (.exists (io/file (:program-dir record))) (str other ": the directory stays"))))
    (testing "a network that cannot be removed fails release; the sidecar and the directory still go"
      (let [rt2 (assoc rt :timed (let [f (:timed rt)]
                                   (fn [ms d & args]
                                     (if (= ["network" "rm"] (take 2 args))
                                       {:exit 1 :out "" :err "FAKE in use"}
                                       (apply f ms d args)))))
            r   (with-runtime rt2 #(sidecar/release! podman record))]
        (is (not (result/ok? r)))
        (is (= [evidence-line] (get-in r [:error :data :evidence/model-gateway]))
            "the failure keeps the evidence, which no later release can read")
        (is (empty? @(:sidecars rt)))
        (is (not (.exists (io/file (:program-dir record)))))))))

(deftest ^{:stratum 2} test-release-names-the-sidecar-by-its-full-id
  ;; A runtime resolves an exact name before a short id, so a short id that
  ;; is also another container's name reaches that container.
  (testing "given another container named the sidecar's short id → release removes the sidecar and leaves the other"
    (let [rt     (fake-runtime {})
          record (:data (with-runtime rt #(sidecar/start! podman (launch))))
          short  #(subs % 0 (min 12 (count %)))
          other  (short (get @(:ids rt) (:sidecar record)))
          rt2    (assoc rt :timed (let [f (:timed rt)]
                                    (fn [ms d & args]
                                      (let [r (apply f ms d args)]
                                        (if (and (= "ps" (first args)) (not-any? #{"--no-trunc"} args))
                                          (update r :out #(apply str (map (fn [l] (str (short l) "\n")) (str/split-lines %))))
                                          r)))))]
      (swap! (:sidecars rt) assoc other "another-label")
      (let [r (with-runtime rt2 #(sidecar/release! podman record))]
        (is (result/ok? r))
        (is (= {other "another-label"} @(:sidecars rt)))))))

(deftest ^{:stratum 2} test-with-no-record-a-gateways-names-are-found-and-nothing-is-removed
  (let [rt       (fake-runtime {})
        record   (:data (with-runtime rt #(sidecar/start! podman (launch))))
        names    (topology/expected-names capsule)
        removals #(filterv (comp #{"rm" "stop"} first) @(:calls rt))]
    (testing "given a started gateway whose record is lost → :egress/gateway-unowned naming the sidecar and network"
      (let [r (with-runtime rt #(sidecar/check-unowned podman capsule names))]
        (is (= :egress/gateway-unowned (get-in r [:error :code])))
        (is (= {:capsule capsule :containers [(first names)] :networks [(second names)]} (get-in r [:error :data])))
        (is (str/includes? (get-in r [:error :message]) (str (first names) ", " (second names))))))
    (testing "given the check → nothing stopped or removed, so the sidecar and network stay"
      (is (empty? (removals)))
      (is (= #{(first names)} (set (keys @(:sidecars rt)))))
      (is (= #{(second names)} (set (keys @(:networks rt))))))
    (testing "given the gateway released through its record → the check finds nothing"
      (is (result/ok? (with-runtime rt #(sidecar/release! podman record))))
      (is (nil? (with-runtime rt #(sidecar/check-unowned podman capsule names)))))))

(deftest ^{:stratum 2} test-unreadable-evidence-is-marked-missing-and-release-still-removes-everything
  ;; The runner fails past its capture limit with the output-limit exit
  ;; code and drops the output (oci-cli-test's
  ;; runtime-runners-stop-a-child-past-the-capture-limit-test).
  (doseq [[exit why] [[1 {:reason :runtime-failed :exit 1}]
                      [runtime-process/timeout-exit-code {:reason :timed-out :ms process/default-release-timeout-ms}]
                      [runtime-process/output-limit-exit-code
                       {:reason :capture-limit :limit-bytes subprocess/max-captured-bytes}]]]
    (let [rt     (fake-runtime {})
          record (:data (with-runtime rt #(sidecar/start! podman (launch))))
          rt2    (assoc rt :timed (let [f (:timed rt)]
                                    (fn [ms d & args]
                                      (if (= "logs" (first args))
                                        {:exit exit :out "" :err (str "FAKE logs error " token)}
                                        (apply f ms d args)))))
          r      (with-runtime rt2 #(sidecar/release! podman record))]
      (is (= {:released? true :evidence/model-gateway-unavailable why} (:data r)) (pr-str why))
      (let [rt3 (fake-runtime {})
            rec (:data (with-runtime rt3 #(sidecar/start! podman (launch))))
            r   (with-runtime (assoc rt3 :timed (let [f (:timed rt3)]
                                                  (fn [ms d & args]
                                                    (cond (= "logs" (first args))         {:exit exit :out "" :err ""}
                                                          (= ["network" "rm"] (take 2 args)) {:exit 1 :out "" :err "FAKE in use"}
                                                          :else                           (apply f ms d args)))))
                  #(sidecar/release! podman rec))]
        (is (= why (get-in r [:error :data :evidence/model-gateway-unavailable]))
            (str (pr-str why) ": a failed release keeps the reason too"))
        (is (not (.exists (io/file (:program-dir rec)))) (pr-str why)))
      (is (not (str/includes? (pr-str r) token)) "the runtime's stderr is not copied")
      (is (empty? @(:sidecars rt)) (pr-str why))
      (is (empty? @(:networks rt)) (pr-str why))
      (is (not (.exists (io/file (:program-dir record)))) (pr-str why)))))

(deftest ^{:stratum 2} test-a-removal-that-fails-after-a-throw-is-suppressed-on-what-propagates
  (doseq [[label throws thrown]
          [["given a step that throws → the record suppressed on the throw" :deliver java.io.IOException]
           ["given a step whose throw has an Error cause → the record suppressed on the Error, which propagates"
            :deliver-wrapped AssertionError]]]
    (testing label
      (let [rt (fake-runtime {:throws throws :fail #{:network-rm}})
            e  (with-runtime rt #(try+ (sidecar/start! podman (launch)) nil
                                       (catch Object _ (:throwable &throw-context))))
            s  (first (.getSuppressed ^Throwable e))]
        (is (instance? thrown e))
        (is (= :egress/network-remove-failed (get-in (ex-data s) [:cleanup :code])))
        (is (= [(str capsule "-net")] (get-in (ex-data s) [:release-record :networks])))
        (is (not-any? #(str/includes? (pr-str (ex-data s)) %) [token ((:value resolved))]))))))

(deftest ^{:stratum 2} test-the-acquire-reports-the-first-release-of-a-start-that-throws
  (let [rt       (fake-runtime {:throws :deliver :fail #{:network-rm}})
        gateways (atom {})
        e        (with-runtime rt #(try+ (gateway-acquire/start! podman gateways (launch) 1000) nil
                                         (catch Object _ (:throwable &throw-context))))
        r        (#'acq/acquire-failed-result e)
        released (filter #(= :egress/network-remove-failed (get-in % [:error :code])) (get-in r [:error :data :outcomes]))]
    (testing "given a step that throws and a first release whose network removal fails → that release's failure, once, in the acquire's :outcomes"
      (is (instance? java.io.IOException e))
      (is (= :acquire-failed (get-in r [:error :code])))
      (is (= 1 (count released)))
      (is (= [(str capsule "-net")] (:networks (get @gateways capsule))) "the record a release can retry")
      (is (not-any? #(str/includes? (pr-str r) %) [token ((:value resolved))])))
    (some-> (staged-dir rt) session-files/delete-tree!)))

(deftest ^{:stratum 2} test-the-acquire-keeps-the-record-of-a-start-that-throws-with-an-error-cause
  (let [delete session-files/delete-tree!]
    (doseq [[label opts delete!]
            [["given a removal that fails → the record on the Error, kept" {:fail #{:network-rm}} delete]
             ["given a removal that throws an Error → the record on that throw, suppressed on the Error, kept" {}
              (fn [_] (throw (AssertionError. "FAKE disk")))]]]
      (let [rt       (fake-runtime (assoc opts :throws :deliver-wrapped))
            gateways (atom {})
            e        (with-redefs [session-files/delete-tree! delete!]
                       (with-runtime rt #(try+ (gateway-acquire/start! podman gateways (launch) 1000) nil
                                               (catch Object _ (:throwable &throw-context)))))]
        (testing label
          (is (= "FAKE fatal" (ex-message e)))
          (is (= [(str capsule "-net")] (:networks (get @gateways capsule))) "the record a release can retry"))
        (some-> (staged-dir rt) delete)))))

(deftest ^{:stratum 2} test-the-acquire-keeps-the-record-of-a-failed-start-whose-release-throws
  (let [delete   session-files/delete-tree!
        rt       (fake-runtime {:fail #{:deliver}})
        gateways (atom {})
        e        (with-redefs [session-files/delete-tree! (fn [_] (throw (AssertionError. "FAKE disk")))]
                   (with-runtime rt #(try+ (gateway-acquire/start! podman gateways (launch) 1000) nil
                                           (catch Object _ (:throwable &throw-context)))))]
    (testing "given a delivery that fails and a release that throws an Error → that throw, the record kept"
      (is (= "FAKE disk" (ex-message e)))
      (is (= [(str capsule "-net")] (:networks (get @gateways capsule))) "the record a release can retry"))
    (testing "given the same → the delivery's failure on the throw, for the acquire's :outcomes"
      (is (= [:egress/gateway-start-failed]
             (keep #(get-in (::acq/outcome (ex-data %)) [:error :code]) (throwables/suppressed-tree e)))))
    (some-> (staged-dir rt) delete)))

(deftest ^{:stratum 2} test-a-staging-throw-whose-delete-throws-keeps-the-directorys-record
  (let [delete   session-files/delete-tree!
        gateways (atom {})
        e        (with-redefs [sidecar/fill-program!       (fn [& _] (throw (java.io.IOException. "FAKE write")))
                               session-files/delete-tree! (fn [_] (throw (java.io.IOException. "FAKE disk")))]
                   (with-runtime (fake-runtime {})
                     #(try+ (gateway-acquire/start! podman gateways (launch) 1000) nil
                            (catch Object _ (:throwable &throw-context)))))
        kept     (get @gateways capsule)]
    (testing "given a program file's write that throws and a delete that throws → the write's throw, the directory's record kept"
      (is (= "FAKE write" (ex-message e)))
      (is (= attempt (:attempt kept)))
      (is (str/includes? (str (:program-dir kept)) (sidecar/program-dir-prefix attempt)) "the record a release can retry")
      (is (some-> (:program-dir kept) io/file .isDirectory)))
    (testing "given the same → the delete's throw marked as a cleanup's, for the acquire's :cleanup-throws"
      (is (= ["java.io.IOException"] (keep #(::acq/cleanup-throw (ex-data %)) (throwables/suppressed-tree e)))))
    (testing "given that record → its release lists no container and deletes the directory"
      (let [rt       (fake-runtime {})
            released (with-runtime rt #(sidecar/release! podman kept))]
        (is (:ok? released) (pr-str released))
        (is (= [] @(:calls rt)))
        (is (not (some-> (:program-dir kept) io/file .exists)))))
    (when-let [dir (:program-dir kept)]
      (when (.exists (io/file dir)) (delete dir)))))

(deftest ^{:stratum 2} test-a-gate-failure-whose-delete-throws-keeps-the-directorys-record
  (let [delete session-files/delete-tree!
        start  (fn [gateways launch thrown]
                 (with-redefs [session-files/delete-tree! (fn [_] (throw thrown))]
                   (with-runtime (fake-runtime {})
                     #(try+ (gateway-acquire/start! podman gateways launch 1000) nil
                            (catch Object _ (:throwable &throw-context))))))
        kept?  (fn [record] (sidecar/owned-dir? (:program-dir record) (sidecar/program-dir-prefix attempt)))]
    (testing "given a gate refusal whose delete throws an Error → that throw, the directory's record kept, the refusal on it"
      (let [gateways (atom {})
            e        (start gateways (assoc (launch) :token (subs image-id 7 50)) (AssertionError. "FAKE disk"))
            kept     (get @gateways capsule)]
        (is (= "FAKE disk" (ex-message e)))
        (is (kept? kept) "the record a release can retry")
        (is (= [:security-policy-violation]
               (keep #(get-in (::acq/outcome (ex-data %)) [:error :code]) (throwables/suppressed-tree e))))
        (some-> (:program-dir kept) delete)))
    (testing "given a gate that throws and a delete that throws → the gate's throw, the directory's record kept"
      (let [gateways (atom {})
            e        (with-redefs [sidecar/gated-argv (fn [& _] (throw (java.io.IOException. "FAKE gate")))]
                       (start gateways (launch) (java.io.IOException. "FAKE disk")))
            kept     (get @gateways capsule)]
        (is (= "FAKE gate" (ex-message e)))
        (is (kept? kept) "the record a release can retry")
        (is (= ["java.io.IOException"] (keep #(::acq/cleanup-throw (ex-data %)) (throwables/suppressed-tree e)))
            "the delete's throw marked as a cleanup's")
        (some-> (:program-dir kept) delete)))
    (testing "given a gate refusal whose delete fails, not throws → the directory's record alone, no sidecar or network"
      (let [gateways (atom {})
            r        (with-redefs [session-files/delete-tree! (fn [_] (throw (java.io.IOException. "FAKE disk")))]
                       (with-runtime (fake-runtime {})
                         #(gateway-acquire/start! podman gateways (assoc (launch) :token (subs image-id 7 50)) 1000)))
            kept     (get @gateways capsule)]
        (is (= :security-policy-violation (get-in r [:error :code])))
        (is (= #{:attempt :program-dir} (set (keys kept))))
        (is (kept? kept) "the record a release can retry")
        (some-> (:program-dir kept) delete)))))

(deftest ^{:stratum 2} test-a-directory-that-cannot-be-removed-is-a-release-failure-not-a-throw
  (let [rt     (fake-runtime {})
        failed (fake-runtime {:fail #{:run}})
        record (:data (with-runtime rt #(sidecar/start! podman (launch))))
        delete session-files/delete-tree!]
    (try
      (with-redefs [session-files/delete-tree! (fn [_] (throw (java.io.IOException. "FAKE cannot delete")))]
        (let [r (with-runtime rt #(sidecar/release! podman record))]
          (is (= :egress/gateway-release-failed (get-in r [:error :code])))
          (is (str/includes? (get-in r [:error :message]) "FAKE cannot delete"))
          (is (empty? @(:sidecars rt)))
          (is (empty? @(:networks rt))))
        (testing "after a failed start, the start's failure is kept"
          (let [r (with-runtime failed #(sidecar/start! podman (launch)))]
            (is (str/includes? (get-in r [:error :message]) "FAKE run error"))
            (is (= :egress/gateway-release-failed (get-in r [:error :data :cleanup :code]))))))
      (finally
        (delete (:program-dir record))
        (some-> (staged-dir failed) delete)))))

(deftest ^{:stratum 2} test-a-directory-delete-that-throws-keeps-the-releases-evidence
  (let [rt     (fake-runtime {})
        record (:data (with-runtime rt #(sidecar/start! podman (launch))))
        delete session-files/delete-tree!]
    (try
      (testing "given a sidecar removed and a directory delete that throws an Error → that Error, carrying the evidence"
        (let [e (with-redefs [session-files/delete-tree! (fn [_] (throw (AssertionError. "FAKE disk")))]
                  (with-runtime rt #(try+ (sidecar/release! podman record) nil
                                          (catch Object _ (:throwable &throw-context)))))]
          (is (= "FAKE disk" (ex-message e)))
          (is (= [{:released? true :evidence/model-gateway [evidence-line]}]
                 (keep #(:data (::acq/outcome (ex-data %))) (throwables/suppressed-tree e))))
          (is (empty? @(:sidecars rt)))
          (is (empty? @(:networks rt)))))
      (finally
        (delete (:program-dir record))))))

(deftest ^{:stratum 2} test-release-finishes-under-an-interrupt-and-sets-it-again
  (doseq [[label pending?] [["an interrupt pending before release" true]
                            ["an interrupt while release reads the logs" false]]]
    (let [rt     (fake-runtime {})
          record (:data (with-runtime rt #(sidecar/start! podman (launch))))
          caller (Thread/currentThread)
          rt2    (assoc rt :timed (let [f (:timed rt)]
                                    (fn [ms d & args]
                                      (when (and (not pending?) (= "logs" (first args))) (.interrupt caller))
                                      (apply f ms d args))))
          [r flag] (with-runtime rt2 #(do (when pending? (.interrupt caller))
                                          (let [r (sidecar/release! podman record)] [r (Thread/interrupted)])))]
      (is (= {:released? true :evidence/model-gateway [evidence-line]} (:data r)) label)
      (is flag (str label ": the flag is set again"))
      (is (empty? @(:sidecars rt)) label)
      (is (empty? @(:networks rt)) label)
      (is (not (.exists (io/file (:program-dir record)))) label))))

(deftest ^{:stratum 2} test-release-keeps-the-evidence-only-when-the-gateway-drained-whole
  (doseq [[opts why] [[{:undrained? true} {:reason :not-drained}]
                      [{:requests 2} {:reason :count-mismatch :requests 2 :lines 1}]
                      [{:requests 0} {:reason :count-mismatch :requests 0 :lines 1}]]]
    (let [rt     (fake-runtime opts)
          record (:data (with-runtime rt #(sidecar/start! podman (launch))))
          r      (with-runtime rt #(sidecar/release! podman record))]
      (is (= {:released? true :evidence/model-gateway-unavailable why} (:data r)) (pr-str opts))
      (is (empty? @(:sidecars rt)) (pr-str opts))
      (is (empty? @(:networks rt)) (pr-str opts))
      (is (not (.exists (io/file (:program-dir record)))) (pr-str opts))))
  (testing "a stop the runtime fails or times out keeps its cause under :stop, without its stderr"
    (doseq [[exit stop] [[1 {:reason :runtime-failed :exit 1}]
                         [runtime-process/timeout-exit-code
                          {:reason :timed-out :ms (+ 6000 process/default-release-timeout-ms)}]]]
      (let [rt     (fake-runtime {})
            record (:data (with-runtime rt #(sidecar/start! podman (launch))))
            rt2    (assoc rt :timed (let [f (:timed rt)]
                                      (fn [ms d & args]
                                        (if (= "stop" (first args))
                                          {:exit exit :out "" :err (str "FAKE stop error " token)}
                                          (apply f ms d args)))))
            r      (with-runtime rt2 #(sidecar/release! podman record))]
        (is (= {:released? true :evidence/model-gateway-unavailable {:reason :not-drained :stop stop}} (:data r))
            (pr-str stop))
        (is (not (str/includes? (pr-str r) token)) "the stop's stderr is not copied")
        (is (empty? @(:sidecars rt)) (pr-str stop)))))
  (testing "a record without a drain time is not stopped, gives :not-drained and is still removed"
    (let [rt     (fake-runtime {})
          record (:data (with-runtime rt #(sidecar/start! podman (launch))))
          r      (with-runtime rt #(sidecar/release! podman (dissoc record :drain-ms)))]
      (is (= {:released? true :evidence/model-gateway-unavailable {:reason :not-drained}} (:data r)))
      (is (not-any? #(= "stop" (first %)) @(:calls rt)))
      (is (empty? @(:sidecars rt)))))
  (testing "the declaration's :drain-ms sets the stop's grace and its timeout"
    (let [rt     (fake-runtime {})
          record (:data (with-runtime rt #(sidecar/start! podman (assoc-in (launch) [:resolved :declaration :drain-ms] 12500))))]
      (is (= 12500 (:drain-ms record)))
      (with-runtime rt #(sidecar/release! podman record))
      (is (some #{["stop" "-t" "14" (get @(:ids rt) (:sidecar record))]} @(:calls rt)))
      (is (= (+ 14000 process/default-release-timeout-ms) (get @(:timeouts rt) "stop"))))))
