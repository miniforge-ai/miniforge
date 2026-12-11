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
(ns ai.miniforge.agent-environment-kubernetes.kind-conformance-test
  "Runs the Kubernetes provider against a real cluster through `bb test:kind`
   or `bb test:native`: a local kind cluster, or a native cluster named by
   its API server, as `cluster-target` selects. No cluster call is made
   before that selection; unconfigured, the suite fails rather than passing."
  (:require
   [ai.miniforge.agent-environment-kubernetes.checks :as checks]
   [ai.miniforge.agent-environment-kubernetes.cluster-target :as cluster-target]
   [ai.miniforge.agent-environment-kubernetes.interface :as kubernetes]
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.agent-environment.interface.protocol :as protocol]
   [ai.miniforge.anomaly.interface :as anomaly]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} absent-runtime-class
  "A RuntimeClass no cluster installs: the dedicated-kernel stand-in."
  "miniforge-absent-runtime-class")

(def ^{:stratum 0} target-cluster
  "The cluster this run may change, chosen once at load: its provider
   settings and checked API server, or nil when none is configured."
  (or (cluster-target/kind-target) (cluster-target/native-target)))

(def ^{:stratum 0} ready-attempts
  "Readiness polls before giving up: an image pull on a cold kind node."
  90)

(def ^{:stratum 0} ready-interval-ms
  "Pause between readiness polls; with `ready-attempts`, three minutes."
  2000)

(def ^{:stratum 0} admission-refusal
  "What the API server prints when admission refuses a pod."
  {:kubectl/exit 1 :kubectl/out "" :kubectl/err "Error from server (Forbidden): refused by the test"})

(def ^{:stratum 0} small-limits
  {:limits/cpu-millicores 100 :limits/memory-mib 64 :limits/ephemeral-storage-mib 64})

(defn- ^{:stratum 0} polled
  "Call `poll` until `done?` holds for its answer or `attempts` run out,
   `interval-ms` apart. Real pods start asynchronously; this is the one
   place these tests wait."
  [attempts interval-ms done? poll]
  (loop [n attempts]
    (let [r (poll)]
      (if (or (done? r) (zero? n))
        r
        (do (Thread/sleep (long interval-ms)) (recur (dec n)))))))

(def ^{:stratum 0} spawn-timeout-ms
  "Deadline for an exec that leaves a background process behind: kubectl
   exec does not return while it lives, so the call is cut here once the
   process is started."
  5000)

(def ^{:stratum 0} probe-timeout-ms
  "Deadline for a probe exec, which returns at once; generous for a loaded node."
  30000)

(def ^{:stratum 0} alive-marker "alive")

(def ^{:stratum 0} stopped-marker "stopped")

(def ^{:stratum 0} pid-files
  "Where each process the cancel test starts records its pid."
  ["/tmp/orphan.pid" "/tmp/named.pid" "/tmp/newline.pid"])

(def ^{:stratum 0} named-script
  "A script that records its pid in the file it is given, then runs until killed."
  "#!/bin/sh\necho $$ > \"$1\"\nwhile :; do sleep 1; done\n")

(def ^{:stratum 0} odd-names-command
  "Start /tmp/named.sh under two names a naive stat parse misreads: `w) Z x`,
   and the same followed by a newline and more text, which a first-line
   read takes for a zombie. Returns once both recorded their pids."
  (str "n=$(printf '/tmp/w) Z x\\nq'); chmod +x /tmp/named.sh && cp /tmp/named.sh '/tmp/w) Z x' && "
       "cp /tmp/named.sh \"$n\" && ('/tmp/w) Z x' /tmp/named.pid &) && (\"$n\" /tmp/newline.pid &) && "
       "until [ -s /tmp/named.pid ] && [ -s /tmp/newline.pid ]; do sleep 0.1; done"))

(def ^{:stratum 0} other-image
  "A pinned image other than the default: settings naming it give another
   profile. No pod is made from it."
  "docker.io/library/busybox@sha256:0000000000000000000000000000000000000000000000000000000000000000")

(def ^{:stratum 0} ran-file "/work/ran")

(def ^{:stratum 0} stuck-wait-seconds
  "The ready timeout for settings declaring a service that never passes its probe."
  15)

(def ^{:stratum 0} up-marker
  "The file the passing service writes in its own /tmp once started, and its probe looks for."
  "/tmp/up")

(def ^{:stratum 0} link-target-text "real")

(def ^{:stratum 0} decoy-text "decoy")

(def ^{:stratum 0} server-examples
  "API server URLs, each with whether it puts the cluster on this machine."
  {"https://127.0.0.1:6443" true
   "https://[::1]:6443" true
   "https://localhost:6443" true
   "https://10.0.0.5:6443" false
   "https://kind-shared.example.com" false
   "https://127.0.0.1.example.com:6443" false
   "https://127.0.0.1:6443@kind-shared.example.com:6443" false})

(def ^{:stratum 0} local-server "https://127.0.0.1:6443")

(def ^{:stratum 0} named-server
  "The API server a native run names, for the target selection tests."
  "https://cluster.example.com:6443")

(def ^{:stratum 0} named-tls-host
  "The synthetic hostname on an API server certificate for a forwarded context."
  "api.example.invalid")

(def ^{:stratum 0} named-context "kind-named")

(def ^{:stratum 0} named-kubeconfig
  "A kubeconfig path the target selection tests name. Their reads are
   stubbed, so it is never opened."
  "/named.kubeconfig")

(def ^{:stratum 0} elsewhere
  "A context and kubeconfig a settings file might carry, naming another cluster."
  {:kubernetes/context "elsewhere" :kubernetes/kubeconfig "/elsewhere.kubeconfig"})

(defn- ^{:stratum 0} named-settings [ctx config-file] (cluster-target/on-context {} ctx config-file))

(def ^{:stratum 0} check-bound-ms "The bound the checks below run under." 1000)

(def ^{:stratum 0} short-check-grace-ms
  "A grace shorter than the 10 s a check's leftover child sleeps, so a check whose child held kubectl open would
   outlive kubectl's deadline rather than end within it."
  5000)

(def ^{:stratum 0} leftover-check
  "A check that exits at once and leaves a child holding its output streams."
  {:check/name :leftover
   :check/kind :check/command
   :check/timeout-seconds 1
   :check/argv ["sh" "-c" "sleep 10 & exit 0"]
   :check/expect-exit-code 0})

(def ^{:stratum 0} unterminated-check
  "A check that writes stderr with no closing newline, then outlives its bound."
  {:check/name :unterminated
   :check/kind :check/command
   :check/timeout-seconds 1
   :check/argv ["sh" "-c" "printf partial >&2; sleep 10"]
   :check/expect-exit-code 0})

(def ^{:stratum 0} long-bound-ms
  "A bound far longer than a check that exits at once. Its seconds, 29.517, mark the script's processes in `ps`."
  29517)

(def ^{:stratum 0} fast-check-runs
  "How many fast checks run back to back, so cancels land at every point of the watchdog's start."
  50)

(def ^{:stratum 0} settle-ms
  "How long after the last fast check the probe waits: longer than the one second a cancelled watchdog's sleep
   may still run."
  2000)

(def ^{:stratum 0} slow-setsid-seconds
  "How long the planted `setsid` waits before it runs the real one: past `check-bound-ms`, so the bound ends while
   the check has no process group of its own."
  3)

(def ^{:stratum 0} slow-setsid-dir "Where the planted `setsid` lives, put first on the check's PATH." "/tmp/slow")

(def ^{:stratum 0} tr-less-dir "A PATH holding every program the check script needs but `tr`." "/tmp/no-tr")

(def ^{:stratum 0} zombie-probe
  "Print how many processes in the container are zombies: exited and not reaped, as under the keep-alive, which
   reaps none."
  (str "n=0; for p in /proc/[0-9]*; do v=$(cat \"$p/stat\" 2>/dev/null) || continue; set -- ${v##*) }; "
       "[ \"$1\" = Z ] && n=$((n+1)); done; echo $n"))

(def ^{:stratum 0} slow-check-argv "The check behind the planted `setsid`, which outlives the bound." ["sleep" "10"])

(def ^{:stratum 0} session-leaving-check
  "A check whose child leaves the check's session and holds its streams, while the check waits for it."
  {:check/name :session-leaving
   :check/kind :check/command
   :check/timeout-seconds 1
   :check/argv ["sh" "-c" "setsid sh -c 'sleep 30' & wait"]
   :check/expect-exit-code 0})

(def ^{:stratum 0} double-fork-check
  "A check that exits at once after a double fork whose grandchild leaves the session and holds the streams."
  {:check/name :double-fork
   :check/kind :check/command
   :check/timeout-seconds 1
   :check/argv ["sh" "-c" "(setsid sleep 30 &) ; exit 0"]
   :check/expect-exit-code 0})

(def ^{:stratum 0} dry-kills "Where the dry run writes each kill it would have sent." "/tmp/dry-kills")

(def ^{:stratum 0} dry-check-argv
  "The dry run's check: it exits at once and leaves a `sleep` with its streams closed."
  ["sh" "-c" "sleep 3 >/dev/null 2>&1 & exit 0"])

(def ^{:stratum 0} fast-check
  "A check that exits at once."
  {:check/name :fast
   :check/kind :check/command
   :check/timeout-seconds 30
   :check/argv ["true"]
   :check/expect-exit-code 0})

(defn- ^{:stratum 0} timed
  "Call `f`: its answer and the milliseconds it took."
  [f]
  (let [start (System/nanoTime)
        answer (f)]
    [answer (quot (- (System/nanoTime) start) 1000000)]))

(defn- ^{:stratum 0} settings-passed
  "A kubectl stand-in that answers with the settings it was called with."
  [settings _args _stdin]
  settings)

(defn- ^{:stratum 0} cleanup-outcomes
  "Deprovision `target` and return its step outcomes, so a test can require
   that its own cleanup applied rather than leave a namespace behind."
  [provider target]
  (mapv :step/outcome (:deprovision/steps (protocol/deprovision! provider target))))

(defn- ^{:stratum 0} on-another-cluster
  "`target` with its UID naming a cluster that does not exist, its
   namespace UID kept."
  [target]
  (update target :target/uid #(str (random-uuid) (subs % (str/index-of % "/")))))

(defn- ^{:stratum 0} container-running?
  "True when kubectl, through `run`, shows `container` running in the one pod of `leased`'s namespace."
  [run settings leased container]
  (let [query (str "jsonpath={.items[0].status.containerStatuses[?(@.name==\"" container "\")].state.running.startedAt}")
        listed (run settings ["get" "pods" "-n" (:target/namespace leased) "-o" query] nil)]
    (not (str/blank? (:kubectl/out listed)))))

(defn- ^{:stratum 0} forced-target
  "A target outside the lifecycle, for a provision forced past preflight."
  []
  {:target/namespace (str "mf-env-kind-" (subs (str (random-uuid)) 0 8)) :target/uid nil :target/generation 1})

(defn- ^{:stratum 0} busybox-service
  "A declared service on the shipped image, running `command` and probed by `probe-argv`."
  [service-name command probe-argv limits]
  {:service/name service-name
   :service/image (:kubernetes/image (kubernetes/default-settings))
   :service/command command
   :service/ready {:probe/exec probe-argv}
   :service/limits limits})

(def ^{:stratum 0} untagged-escape-check
  "A check whose child leaves its session, clears the check's tag and closes its streams; the check exits a second
   later, once the child has left."
  (let [command (str "setsid env -u " checks/tag-variable " sleep 30 >/dev/null 2>&1 & sleep 1; exit 0")]
    {:check/name :untagged-escape
     :check/kind :check/command
     :check/timeout-seconds 30
     :check/argv ["sh" "-c" command]
     :check/expect-exit-code 0}))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} local-endpoint {:cluster/server local-server})

(def ^{:stratum 1} native-endpoint {:cluster/server named-server :cluster/tls-server-name named-tls-host})

(defn- ^{:stratum 1} endpoint-from-result [result]
  (with-redefs [kubernetes/kubectl-run (constantly result)]
    (cluster-target/endpoint-of (named-settings named-context named-kubeconfig))))

(def ^{:stratum 1} up-service
  "A service that passes its probe once it has started."
  (busybox-service "up" ["sh" "-c" (str "touch " up-marker " && exec tail -f /dev/null")] ["test" "-e" up-marker] small-limits))

(def ^{:stratum 1} stuck-service
  "A service that runs but never passes its probe."
  (busybox-service "stuck" ["tail" "-f" "/dev/null"] ["false"] small-limits))

(def ^{:stratum 1} plant-command
  "Plant links a workload could leave in /work: two that leave the scratch
   volumes, two that cannot be resolved (into a missing directory outside,
   and a loop), and a plainly named one whose target's name ends in a
   newline, beside a decoy holding the same name without it."
  (str "ln -s /etc/hostname /work/link && ln -s /etc /work/etcdir && "
       "ln -s /etc/missing-directory/file /work/badlink && ln -s /work/loop /work/loop && "
       "n=$(printf '/work/report\\nx'); n=${n%x}; printf " link-target-text " > \"$n\" && "
       "printf " decoy-text " > /work/report && ln -s \"$n\" /work/nl-link"))

(defn- ^{:stratum 1} live-command
  "Print `alive` while the pid recorded in `file` names a running process,
   `stopped` once it is gone or a zombie, and exit 0 either way, so a probe
   that failed prints neither. A killed orphan stays a zombie under the
   keep-alive, which does not reap, so `kill -0` alone would count it alive."
  [file]
  (str "s=$(cat /proc/$(cat " file ")/stat 2>/dev/null) || { echo " stopped-marker "; exit 0; }; "
       "set -- ${s##*) }; if [ \"$1\" = Z ]; then echo " stopped-marker "; else echo " alive-marker "; fi"))

(defn- ^{:stratum 1} refusing-pods
  "`run`, except that creating a Pod is refused, as admission would."
  [run settings args stdin]
  (if (and (= "create" (first args)) (str/includes? (str stdin) "\"kind\":\"Pod\""))
    admission-refusal
    (run settings args stdin)))

(def ^{:stratum 1} sleeper-probe
  "Print `alive` while a `sleep` or a process holding the long bound's seconds runs in the container, `stopped`
   once none does. Busybox runs `sleep` inside a forked shell whose command line is the script's, with the bound;
   a `sleep` binary shows its own name. A zombie shows only its name in brackets, so neither pattern matches it,
   and the brackets in the patterns keep the probe's own command line from matching."
  (str "if ps | grep -q -e '[2]9.517' -e '[s]leep '; then echo " alive-marker "; else echo " stopped-marker "; fi"))

(def ^{:stratum 1} plant-slow-setsid
  "An exec that writes a `setsid` which sleeps, then execs the real one with its arguments, so the check's own pid
   makes its session late."
  (let [path (str slow-setsid-dir "/setsid")
        command (str "mkdir -p " slow-setsid-dir " && printf '#!/bin/sh\\nsleep " slow-setsid-seconds
                     "\\nexec /bin/setsid \"$@\"\\n' > " path " && chmod +x " path)]
    {:exec/argv ["sh" "-c" command]
     :exec/timeout-ms probe-timeout-ms}))

(def ^{:stratum 1} late-session-check
  "An exec of `bounded-script` with the planted `setsid` first on its PATH, running `slow-check-argv` under
   `check-bound-ms`."
  (let [script (str "PATH=" slow-setsid-dir ":$PATH; " checks/bounded-script)
        argv (into ["sh" "-c" script "sh" (checks/seconds check-bound-ms)] slow-check-argv)]
    {:exec/argv argv
     :exec/timeout-ms probe-timeout-ms}))

(def ^{:stratum 1} plant-tr-less-path
  "An exec that links every program `bounded-script` needs but `tr` into `tr-less-dir`."
  (let [command (str "mkdir -p " tr-less-dir " && for b in setsid grep cat sleep; do ln -sf /bin/busybox "
                     tr-less-dir "/$b; done")]
    {:exec/argv ["sh" "-c" command]
     :exec/timeout-ms probe-timeout-ms}))

(def ^{:stratum 1} tr-less-check
  "An exec of `bounded-script` with only `tr-less-dir` on its PATH, running `true` under `check-bound-ms`."
  (let [script (str "PATH=" tr-less-dir "; " checks/bounded-script)
        argv ["sh" "-c" script "sh" (checks/seconds check-bound-ms) "true"]]
    {:exec/argv argv
     :exec/timeout-ms probe-timeout-ms}))

(def ^{:stratum 1} late-session-probe
  "Print `alive` while the slow check's `sleep`, the planted `setsid` whose arguments carry it, or the planted
   `setsid`'s own `sleep` runs in the container, `stopped` once none does."
  (str "if ps | grep -q -e '[s]leep " (second slow-check-argv) "' -e '[s]leep " slow-setsid-seconds "'; "
       "then echo " alive-marker "; else echo " stopped-marker "; fi"))

(def ^{:stratum 1} escape-probe
  "Print `alive` while a process the escape checks started, whose command line holds `sleep 30`, runs, `stopped`
   once none does."
  (str "if ps | grep -q '[s]leep 30'; then echo " alive-marker "; else echo " stopped-marker "; fi"))

(defn- ^{:stratum 1} dry-run-guarded?
  "Run `bounded-script` with `kill` replaced by a function that writes its arguments to `dry-kills` and sends
   nothing, after a line naming the shell's pid. The sweep finds the tagged `sleep` the check leaves, which, with
   nothing sent, still runs. True only when every kill it would have sent named a positive pid other than 1 and the
   shell's own, the sweep named the tagged process, and the script reported it escaped. Nothing is signalled."
  [provider leased]
  (let [script (str "echo self $$ > " dry-kills "; kill() { echo \"$@\" >> " dry-kills "; }; " checks/bounded-script)
        argv (into ["sh" "-c" script "sh" (checks/seconds check-bound-ms)] dry-check-argv)
        dry-run {:exec/argv argv
                 :exec/timeout-ms probe-timeout-ms}
        reading {:exec/argv ["cat" dry-kills]
                 :exec/timeout-ms probe-timeout-ms}
        ran (protocol/exec! provider leased dry-run)
        record (protocol/exec! provider leased reading)
        [self & kills] (str/split-lines (str (:exec/stdout record)))
        pid (second (str/split (str self) #" "))
        targets (for [line kills word (str/split line #" ") :when (not= "-KILL" word)] (str/replace word #"^-" ""))]
    (every? true? [(is (= checks/escaped-exit (:exec/exit ran)))
                   (is (= checks/escaped-marker (last (str/split-lines (str (:exec/stderr ran))))))
                   (is (some? pid))
                   (is (every? #(re-matches #"[1-9][0-9]*" %) targets) (str targets))
                   (is (not-any? #{"1" pid} targets) (str targets))
                   (is (boolean (some #(re-matches #"-KILL [1-9][0-9]*" %) kills)) (str kills))])))

(defn- ^{:stratum 1} await-ready
  "Poll a readiness thunk until ready or out of attempts."
  [poll]
  (polled ready-attempts ready-interval-ms :readiness/ready? poll))

(defn- ^{:stratum 1} dedicated-request []
  {:environment/isolation :isolation/dedicated-kernel
   :environment/limits small-limits
   :environment/tenant-id (random-uuid)
   :environment/run-id (random-uuid)
   :environment/task-id (random-uuid)})

(defn- ^{:stratum 1} shared-request []
  {:environment/isolation :isolation/shared-kernel
   :environment/limits small-limits
   :environment/tenant-id (random-uuid)
   :environment/run-id (random-uuid)
   :environment/task-id (random-uuid)})

(defn- ^{:stratum 1} settings
  "The target's settings with the dedicated kernel mapped to a RuntimeClass
   no cluster installs."
  []
  (assoc-in (:cluster/settings target-cluster)
            [:kubernetes/runtimes :isolation/dedicated-kernel]
            {:runtime/class absent-runtime-class :runtime/node-selector {}}))

(def ^{:stratum 1} pinned-kubectl
  "Real kubectl, every call sent to the API server checked when the cluster was chosen."
  (partial cluster-target/pinned-run kubernetes/kubectl-run target-cluster))

(defn- ^{:stratum 1} await-observed
  "Poll `observe` until the target is ready or out of attempts."
  [provider target]
  (polled ready-attempts ready-interval-ms :observed/ready? #(protocol/observe provider target)))

(defn- ^{:stratum 1} process-state
  "What `probe-command` printed, `alive` or `stopped`, or nil when the probe
   itself failed, so a kubectl error never reads as stopped."
  [provider leased probe-command]
  (let [probe (protocol/exec! provider leased {:exec/argv ["sh" "-c" probe-command]
                                               :exec/timeout-ms probe-timeout-ms})]
    (when (= 0 (:exec/exit probe)) (str/trim (str (:exec/stdout probe))))))

(defn- ^{:stratum 1} zombies
  "How many zombies `zombie-probe` counted, or nil when the probe itself failed."
  [provider leased]
  (let [probe (protocol/exec! provider leased {:exec/argv ["sh" "-c" zombie-probe]
                                               :exec/timeout-ms probe-timeout-ms})]
    (when (= 0 (:exec/exit probe)) (parse-long (str/trim (str (:exec/stdout probe)))))))

(deftest ^{:stratum 1} test-only-a-loopback-api-server-counts-as-local
  (testing "given an API server URL → local only when its host is on loopback"
    (doseq [[server local?] server-examples]
      (is (= local? (cluster-target/loopback-server? server)) server))))

(deftest ^{:stratum 1} test-a-settings-file-cannot-move-a-run-to-another-cluster
  (let [moved (cluster-target/on-context (assoc elsewhere :kubernetes/image other-image) named-context named-kubeconfig)]
    (is (= named-context (:kubernetes/context moved)))
    (is (= named-kubeconfig (:kubernetes/kubeconfig moved)))
    (is (= other-image (:kubernetes/image moved)) "the file's other settings still apply")))

(deftest ^{:stratum 1} test-a-runtime-overlay-keeps-the-shared-kernel
  (let [dedicated {:runtime/class absent-runtime-class :runtime/node-selector {}}
        runtimes (:kubernetes/runtimes (cluster-target/on-context {:kubernetes/runtimes {:isolation/dedicated-kernel dedicated}}
                                                                  named-context named-kubeconfig))]
    (is (= dedicated (:isolation/dedicated-kernel runtimes)))
    (is (= (get-in (kubernetes/default-settings) [:kubernetes/runtimes :isolation/shared-kernel])
           (:isolation/shared-kernel runtimes)))))

(deftest ^{:stratum 1} test-a-target-cluster-is-configured
  (is (some? target-cluster)
      (str "set " cluster-target/kind-context-env " and " cluster-target/kind-kubeconfig-env
           " for a local kind cluster, or " cluster-target/native-context-env ", "
           cluster-target/native-kubeconfig-env " and " cluster-target/native-server-env
           " for a native one; not both")))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-read-the-endpoint-and-its-certificate-hostname-together
  (testing "a forwarded context keeps the TLS hostname"
    (let [reported (str named-server "\n" named-tls-host)]
      (is (= native-endpoint (endpoint-from-result {:kubectl/exit 0 :kubectl/out reported})))))
  (testing "a direct context can omit the hostname"
    (let [reported (str local-server "\n")]
      (is (= local-endpoint (endpoint-from-result {:kubectl/exit 0 :kubectl/out reported})))))
  (testing "a failed lookup or missing address does not select any endpoint"
    (is (nil? (endpoint-from-result {:kubectl/exit 1 :kubectl/out named-server})))
    (is (nil? (endpoint-from-result {:kubectl/exit 0 :kubectl/out (str "\n" named-tls-host)})))))

(deftest ^{:stratum 2} test-a-kind-run-needs-a-kind-context-on-loopback
  (let [reads-local (constantly local-endpoint)]
    (testing "given a kind-* context in a named file whose server is on loopback → selected"
      (is (= local-server (:cluster/server (cluster-target/local-kind (named-settings named-context named-kubeconfig) reads-local)))))
    (testing "given another context name, no file, or a remote server → none"
      (is (nil? (cluster-target/local-kind (named-settings (:kubernetes/context elsewhere) named-kubeconfig) reads-local)))
      (is (nil? (cluster-target/local-kind (named-settings named-context nil) reads-local)))
      (is (nil? (cluster-target/local-kind (named-settings named-context named-kubeconfig) (constantly native-endpoint)))))))

(deftest ^{:stratum 2} test-a-native-run-goes-only-to-the-named-server
  (let [settings (named-settings named-context named-kubeconfig)
        reads-named (constantly native-endpoint)]
    (testing "given the file names the server the operator named → selected"
      (is (= (assoc native-endpoint :cluster/settings settings) (cluster-target/named-native settings named-server reads-named))))
    (testing "given another server, or no server, context or file → none"
      (is (nil? (cluster-target/named-native settings local-server reads-named)))
      (is (nil? (cluster-target/named-native settings nil (constantly nil))) "no server named, and the file names none")
      (is (nil? (cluster-target/named-native settings nil (constantly {:cluster/server nil}))) "no server named, whatever the reader returns")
      (is (nil? (cluster-target/named-native (named-settings nil named-kubeconfig) named-server reads-named)))
      (is (nil? (cluster-target/named-native (named-settings named-context nil) named-server reads-named))))))

(deftest ^{:stratum 2} test-naming-both-clusters-selects-neither
  (let [kind-env {cluster-target/kind-context-env named-context
                  cluster-target/kind-kubeconfig-env named-kubeconfig}
        native-env {cluster-target/native-context-env named-context
                    cluster-target/native-kubeconfig-env named-kubeconfig
                    cluster-target/native-server-env named-server}
        both (merge kind-env native-env)
        reads-local (constantly local-endpoint)
        reads-named (constantly native-endpoint)]
    (testing "given only one cluster named → that one is selected"
      (is (= local-server (:cluster/server (cluster-target/kind-target kind-env reads-local))))
      (is (= named-server (:cluster/server (cluster-target/native-target native-env reads-named)))))
    (testing "given both named → neither, though each would pass its own check"
      (is (nil? (cluster-target/kind-target both reads-local)))
      (is (nil? (cluster-target/native-target both reads-named))))))

(deftest ^{:stratum 2} test-every-call-goes-to-the-checked-server
  (let [settings (named-settings named-context named-kubeconfig)
        retargeted (assoc settings :kubernetes/server local-server :kubernetes/tls-server-name "other.example.invalid")
        keys-to-check [:kubernetes/server :kubernetes/tls-server-name]
        forwarded (cluster-target/pinned-run settings-passed native-endpoint retargeted [] nil)
        direct (cluster-target/pinned-run settings-passed local-endpoint retargeted [] nil)]
    (is (= {:kubernetes/server named-server :kubernetes/tls-server-name named-tls-host}
           (select-keys forwarded keys-to-check)))
    (is (= {:kubernetes/server local-server :kubernetes/tls-server-name nil}
           (select-keys direct keys-to-check)))))

(deftest ^{:stratum 2} test-provider-passes-the-contract-suite-on-the-cluster
  (when target-cluster
    (let [results (env/run-conformance {:make-provider #(kubernetes/create-provider (settings) pinned-kubectl)
                                        :make-partial-provider #(kubernetes/create-provider (settings) (partial refusing-pods pinned-kubectl))
                                        :await-ready await-ready})]
      (is (some #(= :check/cleanup-confirmed (:check/id %)) results) "the suite reports a cleanup verdict")
      (doseq [{:check/keys [id outcome detail]} results]
        (is (= :check/passed outcome) (str id " " detail))))))

(deftest ^{:stratum 2} test-provider-passes-the-readiness-suite-on-the-cluster
  (when target-cluster
    (let [execs (atom {})
          counting (fn [run-settings args stdin]
                     (when (= "exec" (first args)) (swap! execs update (nth args 3) (fnil conj []) args))
                     (pinned-kubectl run-settings args stdin))
          results (env/run-readiness-conformance {:make-provider #(kubernetes/create-provider (settings) counting)
                                                  :checks-run (fn [_provider namespace] (get @execs namespace []))
                                                  :await-ready await-ready})]
      (is (some #(= :check/cleanup-confirmed (:check/id %)) results) "the suite reports a cleanup verdict")
      (doseq [{:check/keys [id outcome detail]} results]
        (is (= :check/passed outcome) (str id " " detail))))))

(deftest ^{:stratum 2} test-dedicated-kernel-never-falls-back-to-the-node-default
  (when target-cluster
    (let [provider (kubernetes/create-provider (settings) pinned-kubectl)
          request (dedicated-request)
          target (forced-target)]
      (testing "given no installed RuntimeClass → preflight refuses"
        (is (= [:anomalies.agent-environment-kubernetes/runtime-class-missing] (protocol/probe provider request))))
      (testing "given a provision forced past preflight → the API refuses the pod; nothing runs on runc"
        (let [provisioned (protocol/provision! provider target request)
              cleanup (protocol/deprovision! provider (assoc target :target/uid (:provision/uid provisioned)))]
          (is (= [:outcome/applied :outcome/applied :outcome/failed] (mapv :step/outcome (:provision/steps provisioned))))
          (is (= [:outcome/applied] (mapv :step/outcome (:deprovision/steps cleanup)))))))))

(deftest ^{:stratum 2} test-a-recreated-namespace-is-never-deleted-as-the-old-one
  (when target-cluster
    (let [provider (kubernetes/create-provider (settings) pinned-kubectl)
          target (forced-target)
          first-uid (:provision/uid (protocol/provision! provider target (dedicated-request)))
          _ (protocol/deprovision! provider (assoc target :target/uid first-uid))
          second-uid (:provision/uid (protocol/provision! provider target (dedicated-request)))
          stale (protocol/deprovision! provider (assoc target :target/uid first-uid))
          still-there (protocol/observe provider target)]
      (testing "given the name recreated → a release under the old UID leaves the newcomer"
        (is (every? some? [first-uid second-uid]) "both provisions created a namespace")
        (is (not= first-uid second-uid))
        (is (= [:outcome/applied] (mapv :step/outcome (:deprovision/steps stale))))
        (is (= second-uid (:observed/uid still-there))))
      (is (= [:outcome/applied] (cleanup-outcomes provider (assoc target :target/uid second-uid))) "the newcomer is removed"))))

(deftest ^{:stratum 2} test-cancel-stops-orphans-and-oddly-named-processes
  (when target-cluster
    (let [provider (kubernetes/create-provider (settings) pinned-kubectl)
          target (forced-target)
          uid (:provision/uid (protocol/provision! provider target (shared-request)))
          leased (assoc target :target/uid uid)
          spawn! #(protocol/exec! provider leased {:exec/argv ["sh" "-c" %] :exec/timeout-ms spawn-timeout-ms})]
      (try
        (await-observed provider leased)
        (spawn! "sleep 300 & echo $! > /tmp/orphan.pid")
        (protocol/write-file! provider leased "/tmp/named.sh" named-script)
        (spawn! odd-names-command)
        (testing "given all three started → each running before the cancel"
          (doseq [f pid-files] (is (= alive-marker (process-state provider leased (live-command f))) f)))
        (testing "given an orphan reparented to PID 1 and processes named `w) Z x`, one with a newline after it → all stopped, cancel applied"
          (is (= [:outcome/applied :outcome/applied] (mapv :step/outcome (:cancel/steps (protocol/cancel! provider leased)))))
          (doseq [f pid-files] (is (= stopped-marker (process-state provider leased (live-command f))) f)))
        (finally (is (= [:outcome/applied] (cleanup-outcomes provider leased)) "the environment is removed"))))))

(deftest ^{:stratum 2} test-a-check-ends-with-its-leader-and-reports-a-timeout-on-its-own-line
  (when target-cluster
    (let [provider (kubernetes/create-provider (assoc (settings) :kubernetes/check-grace-ms short-check-grace-ms)
                                               pinned-kubectl)
          target (forced-target)
          uid (:provision/uid (protocol/provision! provider target (shared-request)))
          leased (assoc target :target/uid uid)]
      (try
        (await-observed provider leased)
        (testing "given a check that leaves a child running → its exit, within the bound and grace"
          (let [[answer elapsed-ms] (timed #(protocol/run-check! provider leased leftover-check check-bound-ms))]
            (is (= {:result/check :leftover :result/exit-code 0} answer))
            (is (< elapsed-ms (+ check-bound-ms short-check-grace-ms)))))
        (testing "given stderr with no closing newline, then the bound → timed out"
          (is (= {:result/check :unterminated :result/timed-out? true}
                 (protocol/run-check! provider leased unterminated-check check-bound-ms))))
        (testing "given fast checks under a long bound, back to back → no watchdog sleep is left, not even a zombie"
          (let [passed {:result/check :fast :result/exit-code 0}
                before (zombies provider leased)
                results (doall (repeatedly fast-check-runs #(protocol/run-check! provider leased fast-check long-bound-ms)))]
            (is (= (repeat fast-check-runs passed) results))
            (Thread/sleep (long settle-ms))
            (is (= stopped-marker (process-state provider leased sleeper-probe)))
            (is (some? before))
            (is (= before (zombies provider leased)) "the watchdog reaps its own sleep")))
        (testing "given a check with no process group yet when its bound ends → a timeout at the bound, nothing left"
          (is (= 0 (:exec/exit (protocol/exec! provider leased plant-slow-setsid))))
          (let [[ran elapsed-ms] (timed #(protocol/exec! provider leased late-session-check))]
            (is (= checks/timed-out-exit (:exec/exit ran)))
            (is (= checks/timed-out-marker (last (str/split-lines (str (:exec/stderr ran))))))
            (is (< elapsed-ms (* 1000 slow-setsid-seconds)) "before the planted setsid makes the group"))
          (Thread/sleep (long settle-ms))
          (is (= stopped-marker (process-state provider leased late-session-probe))))
        (testing "given a PATH without `tr` → nothing runs, and the script says so on its own line"
          (is (= 0 (:exec/exit (protocol/exec! provider leased plant-tr-less-path))))
          (let [ran (protocol/exec! provider leased tr-less-check)]
            (is (= checks/unsupported-exit (:exec/exit ran)))
            (is (= checks/unsupported-marker (last (str/split-lines (str (:exec/stderr ran))))))))
        (finally (is (= [:outcome/applied] (cleanup-outcomes provider leased)) "the environment is removed"))))))

(deftest ^{:stratum 2} test-a-process-that-leaves-the-check-session-is-swept-by-its-tag
  (when target-cluster
    (let [provider (kubernetes/create-provider (assoc (settings) :kubernetes/check-grace-ms short-check-grace-ms)
                                               pinned-kubectl)
          target (forced-target)
          uid (:provision/uid (protocol/provision! provider target (shared-request)))
          leased (assoc target :target/uid uid)
          escaped-later #(do (Thread/sleep (long settle-ms)) (process-state provider leased escape-probe))]
      (try
        (await-observed provider leased)
        (if-not (testing "given kill replaced by a recorder → the sweep names the tagged process, never 0, 1 or the
                          shell, and the script reports it escaped"
                  (dry-run-guarded? provider leased))
          (is false "the dry run failed, so no check ran with real signals")
          (do
            (testing "given a child that leaves the session and holds the streams → a timeout, the child gone"
              (is (= {:result/check :session-leaving :result/timed-out? true}
                     (protocol/run-check! provider leased session-leaving-check check-bound-ms)))
              (is (= stopped-marker (escaped-later))))
            (testing "given a check that exits at once after a double fork → its exit, the grandchild gone"
              (is (= {:result/check :double-fork :result/exit-code 0}
                     (protocol/run-check! provider leased double-fork-check check-bound-ms)))
              (is (= stopped-marker (escaped-later))))
            (testing "given a child that leaves the session and clears the tag → not found, the known limit"
              (is (= {:result/check :untagged-escape :result/exit-code 0}
                     (protocol/run-check! provider leased untagged-escape-check long-bound-ms)))
              (is (= alive-marker (escaped-later))))))
        (finally (is (= [:outcome/applied] (cleanup-outcomes provider leased)) "the environment is removed"))))))

(deftest ^{:stratum 2} test-file-calls-stay-in-the-scratch-volumes
  (when target-cluster
    (let [provider (kubernetes/create-provider (settings) pinned-kubectl)
          target (forced-target)
          uid (:provision/uid (protocol/provision! provider target (shared-request)))
          leased (assoc target :target/uid uid)
          plant {:exec/argv ["sh" "-c" plant-command] :exec/timeout-ms probe-timeout-ms}]
      (try
        (await-observed provider leased)
        (is (= 0 (:exec/exit (protocol/exec! provider leased plant))))
        (testing "given a plain path in /work → written and read back"
          (is (= {:file/path "/work/out.txt"} (protocol/write-file! provider leased "/work/out.txt" "inside")))
          (is (= "inside" (protocol/read-file provider leased "/work/out.txt"))))
        (testing "given symlinks planted in /work → a read or write through them is refused in the container"
          (is (= :anomalies.agent-environment-kubernetes/path-escapes-scratch
                 (anomaly/subtype (protocol/read-file provider leased "/work/link"))))
          (is (= :anomalies.agent-environment-kubernetes/path-escapes-scratch
                 (anomaly/subtype (protocol/write-file! provider leased "/work/etcdir/planted" "x"))))
          (is (= :anomalies.agent-environment-kubernetes/path-escapes-scratch
                 (anomaly/subtype (protocol/write-file! provider leased "/work/link" "x")))))
        (testing "given a new directory under a symlinked parent → refused before any directory is made"
          (is (= :anomalies.agent-environment-kubernetes/path-escapes-scratch
                 (anomaly/subtype (protocol/write-file! provider leased "/work/etcdir/new/planted" "x"))))
          (is (= 0 (:exec/exit (protocol/exec! provider leased {:exec/argv ["sh" "-c" "[ ! -e /etc/new ]"] :exec/timeout-ms probe-timeout-ms})))))
        (testing "given a link that cannot be resolved → the read is refused, while a missing path inside is not found"
          (is (= :anomalies.agent-environment-kubernetes/path-escapes-scratch
                 (anomaly/subtype (protocol/read-file provider leased "/work/badlink"))))
          (is (= :anomalies.agent-environment-kubernetes/path-escapes-scratch
                 (anomaly/subtype (protocol/read-file provider leased "/work/loop"))))
          (is (= :anomalies.agent-environment-kubernetes/file-read-failed
                 (anomaly/subtype (protocol/read-file provider leased "/work/nodir/file")))))
        (testing "given a plainly named link to a target whose name ends in a newline → the read returns that target"
          (is (= link-target-text (protocol/read-file provider leased "/work/nl-link"))))
        (finally (is (= [:outcome/applied] (cleanup-outcomes provider leased)) "the environment is removed"))))))

(deftest ^{:stratum 2} test-a-handle-is-refused-off-its-cluster-and-profile
  (when target-cluster
    (let [provider (kubernetes/create-provider (settings) pinned-kubectl)
          restyled (kubernetes/create-provider (assoc (settings) :kubernetes/image other-image) pinned-kubectl)
          target (forced-target)
          uid (:provision/uid (protocol/provision! provider target (shared-request)))
          leased (assoc target :target/uid uid)
          elsewhere (on-another-cluster leased)
          touch {:exec/argv ["touch" ran-file] :exec/timeout-ms probe-timeout-ms}
          ran? #(:exec/exit (protocol/exec! provider leased {:exec/argv ["test" "-e" ran-file] :exec/timeout-ms probe-timeout-ms}))]
      (try
        (await-observed provider leased)
        (testing "given a handle naming another cluster → exec, file calls and observe refused, and nothing ran"
          (is (= :anomalies.agent-environment-kubernetes/cluster-mismatch (anomaly/subtype (protocol/exec! provider elsewhere touch))))
          (is (= :anomalies.agent-environment-kubernetes/cluster-mismatch (anomaly/subtype (protocol/write-file! provider elsewhere ran-file "x"))))
          (is (= :anomalies.agent-environment-kubernetes/cluster-mismatch (anomaly/subtype (protocol/observe provider elsewhere))))
          (is (= 1 (ran?)) "the file the refused calls would make is absent"))
        (testing "given a release under that handle → failed, and the environment stays"
          (is (= [:outcome/failed] (cleanup-outcomes provider elsewhere)))
          (is (= uid (:observed/uid (protocol/observe provider leased)))))
        (testing "given settings with another image → exec and file calls refused, not ready, and nothing ran"
          (is (= :anomalies.agent-environment-kubernetes/profile-changed (anomaly/subtype (protocol/exec! restyled leased touch))))
          (is (= :anomalies.agent-environment-kubernetes/profile-changed (anomaly/subtype (protocol/read-file restyled leased ran-file))))
          (is (false? (:observed/ready? (protocol/observe restyled leased))))
          (is (= 1 (ran?)) "the file the refused calls would make is absent"))
        (testing "given those settings → a cancel still stops the work"
          (is (= [:outcome/applied :outcome/applied] (mapv :step/outcome (:cancel/steps (protocol/cancel! restyled leased))))))
        (finally (is (= [:outcome/applied] (cleanup-outcomes restyled leased)) "the environment is removed under other settings"))))))

(deftest ^{:stratum 2} test-an-acquire-waits-for-every-declared-service
  (when target-cluster
    (let [base (settings)
          up (assoc up-service :service/image (:kubernetes/image base))
          stuck-up (assoc stuck-service :service/image (:kubernetes/image base))
          serving (kubernetes/create-provider (assoc base :kubernetes/services [up]) pinned-kubectl)
          stuck-settings (assoc base :kubernetes/services [up stuck-up] :kubernetes/ready-timeout-seconds stuck-wait-seconds)
          stuck (kubernetes/create-provider stuck-settings pinned-kubectl)]
      (testing "given a service that passes its probe → the acquire returns with it ready, every step applied"
        (let [target (forced-target)
              provisioned (protocol/provision! serving target (shared-request))
              leased (assoc target :target/uid (:provision/uid provisioned))]
          (try
            (is (= [:step/namespace :step/pod-access :step/workload :step/workload-ready :service-ready/up :step/pod-ready]
                   (mapv :step/name (:provision/steps provisioned))))
            (is (every? #{:outcome/applied} (map :step/outcome (:provision/steps provisioned))))
            (is (true? (:observed/ready? (protocol/observe serving leased))))
            (is (= 1 (:exec/exit (protocol/exec! serving leased {:exec/argv ["test" "-e" up-marker] :exec/timeout-ms probe-timeout-ms})))
                "the workload does not see the service's /tmp")
            (is (= [:outcome/applied :outcome/applied] (mapv :step/outcome (:cancel/steps (protocol/cancel! serving leased)))))
            (is (true? (:observed/ready? (protocol/observe serving leased))) "a cancel leaves the service running")
            (finally (is (= [:outcome/applied] (cleanup-outcomes serving leased)) "the environment is removed")))))
      (testing "given a service whose probe never passes → its step failed at the bound while it runs, and the environment is never ready"
        (let [target (forced-target)
              started (System/nanoTime)
              provisioned (protocol/provision! stuck target (shared-request))
              waited-seconds (/ (- (System/nanoTime) started) 1e9)
              leased (assoc target :target/uid (:provision/uid provisioned))]
          (try
            (is (= [:outcome/applied :outcome/applied :outcome/applied :outcome/applied :outcome/applied :outcome/failed :outcome/failed]
                   (mapv :step/outcome (:provision/steps provisioned))))
            (is (<= stuck-wait-seconds waited-seconds) "the acquire waited the whole bound")
            (is (container-running? pinned-kubectl stuck-settings leased (:service/name stuck-up)) "the stuck service is running")
            (is (false? (:observed/ready? (protocol/observe stuck leased))))
            (finally (is (= [:outcome/applied] (cleanup-outcomes stuck leased)) "the environment is removed"))))))))

(deftest ^{:stratum 2} test-a-mapped-dedicated-kernel-runs-on-its-runtime-class
  (when-let [runtime-class (get-in target-cluster [:cluster/settings :kubernetes/runtimes :isolation/dedicated-kernel :runtime/class])]
    (let [provider (kubernetes/create-provider (:cluster/settings target-cluster) pinned-kubectl)
          target (forced-target)
          provisioned (protocol/provision! provider target (dedicated-request))
          outcomes (mapv :step/outcome (:provision/steps provisioned))
          leased (assoc target :target/uid (:provision/uid provisioned))]
      (try
        (testing (str "given the dedicated kernel mapped to " runtime-class " → preflight passes and the pod is ready on it")
          (is (= [] (protocol/probe provider (dedicated-request))))
          (is (seq outcomes) "the acquire reports its steps")
          (is (every? #{:outcome/applied} outcomes)))
        (finally (is (= [:outcome/applied] (cleanup-outcomes provider leased)) "the environment is removed"))))))
