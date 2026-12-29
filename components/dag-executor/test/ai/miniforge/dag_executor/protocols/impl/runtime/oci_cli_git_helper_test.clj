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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli-git-helper-test
  "The git helper container: its settings, its `run` argv, its git floor,
   and its launch and removal against stubbed runtime calls."
  (:require
   [ai.miniforge.config.interface :as config]
   [ai.miniforge.dag-executor.protocols.impl.runtime.images :as images]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.container :as oci-ctr]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.env :as env]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.gateway-image :as gateway-image]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.gateway-topology :as gateway-topology]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.git-helper :as git-helper]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.git-helper-settings :as helper-settings]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.image :as oci-img]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.network :as network]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.process :as oci-run]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli-test-support :refer [cancel-once-started]]
   [ai.miniforge.dag-executor.protocols.impl.runtime.registry :as registry]
   [ai.miniforge.dag-executor.result :as result]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} digest
  "A pinned image digest for the stubs."
  (str "sha256:" (apply str (repeat 64 "a"))))

(def ^{:stratum 0} descriptor
  "A rootless Podman descriptor, as the gate and the network check read it."
  {:runtime/kind :podman :runtime/capabilities #{:rootless :network-modes/isolated}})

(def ^{:stratum 0} qualified-facts
  "Podman facts the registry qualifies for the helper's isolated network:
   each field's accepted value, at the least qualified version."
  (let [q (registry/flag :podman :isolated-network-qualified)]
    (assoc (update-vals (:accepted q) first) :version (:min-version q))))

(def ^{:stratum 0} helper
  "The helper of capsule c1 in attempt a1."
  (git-helper/helper-for "c1" "a1"))

(def ^{:stratum 0} container-id
  "The full container id a stubbed `run -d` prints."
  (apply str (repeat 64 "c")))

(defn- ^{:stratum 0} version-result
  "An exec result of `git --version` printing OUT with EXIT."
  [out exit]
  (result/ok {:exit-code exit :stdout out :stderr ""}))

(defn- ^{:stratum 0} flag-value
  "The argument after FLAG in ARGV."
  [argv flag]
  (second (drop-while #(not= flag %) argv)))

(defn- ^{:stratum 0} flag-values
  "Each argument after FLAG in ARGV, a vector, in order."
  [argv flag]
  (vec (keep-indexed (fn [i a] (when (= flag (get argv (dec i))) a)) argv)))

(defn- ^{:stratum 0} steps
  "The step names of CALLS."
  [calls]
  (mapv first calls))

(deftest ^{:stratum 0} test-the-packaged-settings-are-valid-and-name-a-user-of-the-helpers-own
  (testing "given git-helper.edn → valid settings whose uid is not the capsule's"
    (let [r (helper-settings/settings (config/load-config-resource helper-settings/resource-path))]
      (is (result/ok? r))
      (is (not= (registry/default :podman :uid) (get-in r [:data :uid])))
      (is (not= (registry/default :docker :uid) (get-in r [:data :uid])))))
  (testing "given no packaged settings → the named defaults"
    (is (= helper-settings/default-settings (:data (helper-settings/settings nil))))))

(deftest ^{:stratum 0} test-the-helpers-bridge-is-not-the-gateways
  (testing "given one launch attempt → the helper's network asks for another bridge than the gateway's network"
    (let [gateway (get-in (gateway-topology/topology :standard "c1" "a1" :podman) [:data :networks 0 :bridge])]
      (is (string? gateway))
      (is (not= gateway (network/bridge-name-for "a1" git-helper/network-role))))))

(deftest ^{:stratum 0} test-the-image-has-an-account-for-the-helpers-user
  (testing "given Dockerfile.git-helper → it makes the group and user git-helper.edn and the defaults run the helper as"
    (let [text     (slurp (io/resource (images/dockerfile :git-helper)))
          packaged (:data (helper-settings/settings (config/load-config-resource helper-settings/resource-path)))
          gid      (some->> text (re-find #"addgroup -S -g (\d+) git-helper") second parse-long)
          uid      (some->> text (re-find #"adduser -S -D -H -u (\d+) -G git-helper ") second parse-long)]
      (is (= [uid gid] [(:uid packaged) (:gid packaged)]))
      (is (= [uid gid] [(:uid helper-settings/default-settings) (:gid helper-settings/default-settings)])))))

(deftest ^{:stratum 0} test-a-bad-setting-is-refused-naming-its-key
  (doseq [[packaged k] [[{:uid 0} ":uid"] [{:tmpfs-size "1t"} ":tmpfs-size"]
                        [{:home "tmp"} ":home"] [{:extra 1} ":extra"] [{:image-key :minimal} ":image-key"]
                        [{:cpus "0"} ":cpus"] [{:cpus "0.0"} ":cpus"] [{:cpus "-1"} ":cpus"]]]
    (testing (str "given " (pr-str packaged) " → refused, naming " k)
      (let [r (helper-settings/settings packaged)]
        (is (= :git-helper/invalid-settings (get-in r [:error :code])))
        (is (str/includes? (get-in r [:error :message]) k)))))
  (testing "given a CPU limit above 0 → accepted"
    (doseq [cpus ["0.05" "1" "2.5" "10"]]
      (is (result/ok? (helper-settings/settings {:cpus cpus})) cpus))))

(deftest ^{:stratum 0} test-settings-that-are-not-a-map-are-refused
  (doseq [packaged [[:uid 10001] "uid" 7 '(:uid 10001)]]
    (testing (str "given " (pr-str packaged) " → refused as invalid settings, naming its type")
      (let [r (helper-settings/settings packaged)]
        (is (= :git-helper/invalid-settings (get-in r [:error :code])))
        (is (str/includes? (get-in r [:error :message]) (pr-str (type packaged))))))))

(def ^{:stratum 0} ^:private clock-ms
  "The epoch millisecond a stubbed clock reads."
  1767225600000)

(defn- ^{:stratum 0} deadline-in
  "The epoch millisecond MS from now."
  [ms]
  (+ (System/currentTimeMillis) ms))

(defn- ^{:stratum 0} stepped-clock
  "A clock that reads each of TIMES in turn, then the last one again."
  [times]
  (let [left (atom times)]
    #(let [[t & more] @left]
       (when more (reset! left more))
       t)))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} started
  "A `run -d` that started the helper's container: exit 0, its full id."
  {:exit 0 :out (str container-id "\n") :err ""})

(defn- ^{:stratum 1} start-with
  "Runs `git-helper/start!` for c1 in a1, the runtime steps stubbed:
   `run` is (RUN), `git --version` (EXEC), and the removal (REMOVE).
   Returns what it returned or threw, whether an interrupt was pending
   after it (clearing it), and how many removals ran."
  [{:keys [run exec remove]}]
  (let [removals (atom 0)]
    (with-redefs [network/create-network!   (fn [_ net & _] (result/ok {:network net}))
                  oci-run/run-runtime-timed (fn [& _] (run))
                  oci-ctr/exec-in-container (fn [& _] (exec))
                  git-helper/remove!        (fn [_ _] (swap! removals inc) (remove))]
      (let [[r thrown]   (try+ [(git-helper/start! descriptor helper-settings/default-settings helper digest (deadline-in 90000))]
                               (catch Object _ [nil (:throwable &throw-context)]))
            interrupted? (Thread/interrupted)]
        {:result r :thrown thrown :interrupted? interrupted? :removals @removals}))))

(defn- ^{:stratum 1} launch-with
  "Runs `git-helper/launch!` for c1 in a1 with PACKAGED settings, the
   runtime steps stubbed: `run` gives RUN, its whole result, or for an
   exit code that exit with `container-id` printed, and `git --version`
   prints VERSION. The clock reads CLOCK, `clock-ms` by default, and the
   capsule's deadline is DEADLINE-MS, 90 s after it by default. Returns
   [result calls], each call a [step argument] pair."
  [packaged run version & [deadline-ms clock]]
  (let [calls (atom [])
        step! (fn [step arg] (swap! calls conj [step arg]))]
    (with-redefs [gateway-image/ensure-image!    (fn [_ k & _] (step! :ensure k) (result/ok {:image digest :built? false}))
                  network/read-runtime-facts     (fn [_ _] {:facts qualified-facts})
                  oci-img/image-identity         (fn [_ image] (step! :digest image) {:digest digest :sidecar "git-helper"})
                  network/create-network!        (fn [_ net _ _ create _] (step! :network [net create]) (result/ok {:network net}))
                  oci-run/run-runtime-timed      (fn [_ _ & argv] (step! :run (vec argv))
                                                   (if (map? run) run {:exit run :out (str container-id "\n") :err "boom"}))
                  oci-ctr/exec-in-container      (fn [_ id cmd _ _] (step! :exec [id cmd]) (version-result version 0))
                  oci-ctr/remove-attempt-containers (fn [_ attempt & [label]] (step! :remove [attempt label])
                                                      (result/ok {:released? true}))
                  network/remove-network!        (fn [_ net _] (step! :remove-network net)
                                                   (result/ok {:released? true}))
                  git-helper/now-ms              (or clock (constantly clock-ms))]
      [(git-helper/launch! descriptor "c1" "a1" (or deadline-ms (+ clock-ms 90000)) packaged) @calls])))

(deftest ^{:stratum 1} test-a-runtime-not-qualified-for-the-helpers-network-is-refused-naming-the-fact
  (testing "given Podman facts with one the registry does not qualify, an older version, or none read →
            refused naming that fact, before any image, network or container"
    (doseq [[facts fact] [[(assoc qualified-facts :rootless "true") :rootless]
                          [(assoc qualified-facts :network-backend-version "netavark 1.16.0") :network-backend-version]
                          [(assoc qualified-facts :version "5.8.2") :version]
                          [nil :info]]]
      (let [calls (atom [])]
        (with-redefs [network/read-runtime-facts (fn [_ _] {:facts facts})
                      gateway-image/ensure-image! (fn [& _] (swap! calls conj :ensure) (result/ok {:image digest}))
                      network/create-network! (fn [& _] (swap! calls conj :network) (result/ok {}))]
          (let [r (git-helper/launch! descriptor "c1" "a1" (deadline-in 90000) nil)]
            (is (= :egress/runtime-unqualified (get-in r [:error :code])) (pr-str facts))
            (is (= fact (get-in r [:error :data :fact])) (pr-str facts))
            (is (= [] @calls)))))))
  (testing "given Docker, which passes no options for the network → no facts are read, and the preparation's
            failed build ends the launch"
    (let [read? (atom false)]
      (with-redefs [network/read-runtime-facts (fn [_ _] (reset! read? true) {:facts nil})
                    gateway-image/ensure-image! (fn [& _] (result/err :stop "stop"))]
        (is (= :git-helper/image-build-failed
               (get-in (git-helper/launch! {:runtime/kind :docker} "c1" "a1" (deadline-in 90000) nil) [:error :code])))
        (is (false? @read?))))))

(deftest ^{:stratum 1} test-the-helper-runs-alone-as-a-user-of-its-own
  (doseq [kind [:podman :docker]]
    (let [s    helper-settings/default-settings
          argv (vec (git-helper/run-argv kind s helper digest 90000))]
      (testing (str "given " (name kind) " → its own network, user and labels, no ipc, nothing mounted, an empty
                    /run/secrets where the runtime has the mask, and each proxy variable set empty")
        (is (every? string? argv) "each argument is one string, as the runtime CLI takes it")
        (is (= "--pull=never" (nth argv 2)))
        (is (= "c1-git-net" (flag-value argv "--network")))
        (is (= "10001:10001" (flag-value argv "--user")))
        (is (= ["ai.miniforge.launch-attempt=a1" "ai.miniforge.git-helper-attempt=a1"] (flag-values argv "--label")))
        (is (= ["--ipc=none"] (filter #(str/starts-with? % "--ipc") argv)))
        (is (every? (set argv) ["--read-only" "--cap-drop=ALL" "--security-opt=no-new-privileges"]))
        (is (= (registry/flag kind :private-pid) (seq (filter #(or (= "--pid" %) (str/starts-with? % "--pid=")) argv))))
        (is (= (registry/flag kind :no-implicit-tmpfs) (seq (filter #(str/starts-with? % "--read-only-") argv))))
        (is (not-any? #{"-v" "--volume" "--mount" "--volumes-from" "--privileged"} argv))
        (is (= (keep second [(registry/flag kind :default-mounts-mask)])
               (filter #(str/starts-with? % "/run/") (flag-values argv "--tmpfs"))))
        (is (some #(str/starts-with? % "/tmp:rw,nosuid,nodev,noexec,size=768m,") (flag-values argv "--tmpfs")))
        (is (= (into #{"HOME=/tmp"} (map #(str % "=")) env/proxy-env-names) (set (flag-values argv "-e")))))
      (testing (str "given " (name kind) " and a 90 s limit → the capsule's keep-alive from the digest")
        (is (= ["--entrypoint" "/bin/sleep" digest "90"] (take-last 4 argv))))))
  (testing "given Podman, whose config can default pid to the host's, adds tmpfs to a read-only root, and mounts
            its mounts.conf's /run/secrets → a private pid namespace, no added tmpfs, and that path covered; Docker and
            nerdctl → none of these flags, which they do not need"
    (is (= ["--pid=private"] (registry/flag :podman :private-pid)))
    (is (= ["--read-only-tmpfs=false"] (registry/flag :podman :no-implicit-tmpfs)))
    (is (= ["--tmpfs" "/run/secrets:ro,nosuid,nodev,noexec,size=1k"] (registry/flag :podman :default-mounts-mask)))
    (doseq [kind [:docker :nerdctl]
            k    [:private-pid :no-implicit-tmpfs :default-mounts-mask]]
      (is (nil? (registry/flag kind k)) (str kind " " k))))
  (testing "given Docker → tmpfs owned by the helper's uid; Podman → mode 1777"
    (is (str/ends-with? (helper-settings/tmpfs-options :docker helper-settings/default-settings)
                        ",uid=10001,gid=10001"))
    (is (str/ends-with? (helper-settings/tmpfs-options :podman helper-settings/default-settings)
                        ",mode=1777")))
  (testing "given no time limit → sleep infinity"
    (is (= ["sleep" digest "infinity"]
           (take-last 3 (git-helper/run-argv :podman helper-settings/default-settings helper digest nil))))))

(deftest ^{:stratum 1} test-the-helpers-git-must-be-one-that-checks-a-bundles-objects
  (testing "given git 2.56 or newer → no refusal"
    (doseq [out ["git version 2.56.1\n" "git version 2.57.0 (Apple Git-157)\n" "git version 3.0.1\n"]]
      (is (nil? (git-helper/version-refusal (version-result out 0))) out)))
  (testing "given an older git → :git-helper/git-too-old, naming the version and the floor"
    (let [r (git-helper/version-refusal (version-result "git version 2.55.2\n" 0))]
      (is (= :git-helper/git-too-old (get-in r [:error :code])))
      (is (every? #(str/includes? (get-in r [:error :message]) %) ["2.55.2" "2.56"]))))
  (testing "given a check stopped at its deadline, whatever it printed → :timeout, not a version"
    (doseq [out ["" "git version 2.56.1\n"]]
      (is (= :timeout (get-in (git-helper/version-refusal (assoc (version-result out 124) :timed-out? true))
                              [:error :code]))
          out)))
  (testing "given a failed exec, an exit other than 0, or output naming no version → :git-helper/version-check-failed,
            naming the exit and what the check printed or why the exec failed"
    (doseq [[r says] [[(result/err :exec-failed "no runtime") "no runtime"]
                      [(version-result "git version 2.56.1\n" 1) "exit 1"]
                      [(result/ok {:exit-code 127 :stdout "" :stderr "sh: git: not found"}) "git: not found"]
                      [(version-result "garbage\n" 0) "garbage"]]]
      (let [refusal (git-helper/version-refusal r)]
        (is (= :git-helper/version-check-failed (get-in refusal [:error :code])) (pr-str r))
        (is (str/includes? (get-in refusal [:error :message]) says) (pr-str r))))))

(deftest ^{:stratum 1} test-the-gate-refuses-a-helper-image-not-pinned-by-digest
  (testing "given a digest → passes; given a tag → refused by the security gate"
    (is (nil? (git-helper/gate-refusal descriptor digest ["sleep" "infinity"])))
    (is (= :security-policy-violation
           (get-in (git-helper/gate-refusal descriptor "git-helper:latest" ["sleep" "infinity"])
                   [:error :code])))))

(deftest ^{:stratum 1} test-a-helper-whose-container-stays-keeps-its-network
  (testing "given a container removal that fails → not released, and the network is not touched; the removal finds
            the attempt's containers by the helper's own label, which the capsule does not carry"
    (let [touched (atom false)
          label   (atom nil)]
      (with-redefs [oci-ctr/remove-attempt-containers (fn [_ _ & [l]] (reset! label l) (result/ok {:released? false}))
                    network/remove-network!           (fn [& _] (reset! touched true) (result/ok {:released? true}))]
        (is (false? (get-in (git-helper/remove! descriptor helper) [:data :released?])))
        (is (false? @touched))
        (is (= oci-ctr/helper-attempt-label @label))))))

(deftest ^{:stratum 1} test-a-start-stopped-by-a-throw-removes-what-it-made-and-rethrows
  (testing "given a run that throws, as an interrupt does → the container and network are removed, and the throw goes on
            with this thread's interrupt set"
    (let [calls (atom [])]
      (with-redefs [network/create-network!           (fn [_ net & _] (swap! calls conj :network) (result/ok {:network net}))
                    oci-run/run-runtime-timed         (fn [& _] (throw (InterruptedException. "stopped")))
                    oci-ctr/remove-attempt-containers (fn [_ attempt & _] (swap! calls conj [:remove attempt])
                                                        (result/ok {:released? true}))
                    network/remove-network!           (fn [_ net _] (swap! calls conj [:remove-network net])
                                                        (result/ok {:released? true}))]
        (try
          (let [thrown       (try+ (git-helper/start! descriptor helper-settings/default-settings helper digest (deadline-in 90000))
                                   nil
                                   (catch Object _ (:throwable &throw-context)))
                interrupted? (.isInterrupted (Thread/currentThread))]
            (is (instance? InterruptedException thrown))
            (is (true? interrupted?))
            (is (= [:network [:remove "a1"] [:remove-network "c1-git-net"]] @calls)))
          (finally (Thread/interrupted)))))))

(deftest ^{:stratum 1} test-an-interrupt-during-the-preflight-is-thrown
  (testing "given an interrupt while Podman `info` or the image's preparation runs, whose runtime command fails with
            the interrupt set → InterruptedException with the interrupt set, and no network or container is made"
    (doseq [[case facts prepare] [["info" (fn [_ _] (.interrupt (Thread/currentThread)) {:facts nil})
                                   (fn [_ _] (result/ok {:digest digest}))]
                                  ["image" (fn [_ _] {:facts qualified-facts})
                                   (fn [_ _] (.interrupt (Thread/currentThread)) (result/err :stopped "stopped"))]]]
      (let [calls (atom [])]
        (with-redefs [network/read-runtime-facts facts
                      git-helper/prepare-image! prepare
                      network/create-network!   (fn [& _] (swap! calls conj :network) (result/ok {}))]
          (let [[r thrown]   (try+ [(git-helper/launch! descriptor "c1" "a1" (deadline-in 90000) nil)]
                                   (catch Object _ [nil (:throwable &throw-context)]))
                interrupted? (Thread/interrupted)]
            (is (instance? InterruptedException thrown) case)
            (is (true? interrupted?) case)
            (is (nil? r) case)
            (is (= [] @calls) case)))))))

(deftest ^{:stratum 1} test-an-image-preparation-past-its-bound-fails-and-is-interrupted
  (testing "given an image preparation that does not finish within :prepare-timeout-ms → :timeout naming the image,
            the preparation is interrupted, and no network or container is made"
    (let [started (promise)
          stopped (promise)
          calls   (atom [])]
      (with-redefs [future-cancel                     (cancel-once-started started)
                    network/read-runtime-facts        (fn [_ _] {:facts qualified-facts})
                    gateway-image/ensure-image!       (fn [& _] (deliver started true)
                                                        (try+ (Thread/sleep 3000) (result/ok {:image digest})
                                                              (catch InterruptedException _
                                                                (deliver stopped true)
                                                                (result/err :stopped "stopped"))))
                    oci-img/image-identity            (fn [& _] {:digest digest})
                    network/create-network!           (fn [& _] (swap! calls conj :network) (result/ok {}))
                    oci-run/run-runtime-timed         (fn [& _] (swap! calls conj :run) {:exit 125 :err "no"})
                    oci-ctr/remove-attempt-containers (fn [& _] (result/ok {:released? true}))
                    network/remove-network!           (fn [& _] (result/ok {:released? true}))]
        (let [r (git-helper/launch! descriptor "c1" "a1" (deadline-in 90000) {:prepare-timeout-ms 50})]
          (is (= :timeout (get-in r [:error :code])))
          (is (str/includes? (str (get-in r [:error :message])) (images/image :git-helper)))
          (is (true? (deref stopped 5000 false)))
          (is (= [] @calls)))))))

(deftest ^{:stratum 1} test-an-interrupt-during-the-image-preparation-is-thrown
  (testing "given the launching thread interrupted while the helper's image is prepared → the preparation is interrupted,
            InterruptedException with the interrupt set, and no network or container is made"
    (let [started (promise)
          stopped (promise)
          got     (promise)
          calls   (atom [])]
      (with-redefs [network/read-runtime-facts        (fn [_ _] {:facts qualified-facts})
                    gateway-image/ensure-image!       (fn [& _] (deliver started true)
                                                        (try+ (Thread/sleep 3000) (result/err :not-stopped "not stopped")
                                                              (catch InterruptedException _
                                                                (deliver stopped true)
                                                                (result/err :stopped "stopped"))))
                    oci-img/image-identity            (fn [& _] (swap! calls conj :resolve) {:digest digest})
                    network/create-network!           (fn [& _] (swap! calls conj :network) (result/ok {}))
                    oci-run/run-runtime-timed         (fn [& _] (swap! calls conj :run) {:exit 125 :err "no"})
                    oci-ctr/remove-attempt-containers (fn [& _] (result/ok {:released? true}))
                    network/remove-network!           (fn [& _] (result/ok {:released? true}))]
        (let [caller (Thread. (fn []
                                (try+ (deliver got [:returned (git-helper/launch! descriptor "c1" "a1"
                                                                                  (deadline-in 90000) nil)])
                                      (catch InterruptedException _
                                        (deliver got [:interrupted (.isInterrupted (Thread/currentThread))])))))]
          (.start caller)
          (deref started 5000 nil)
          (.interrupt caller)
          (is (= [:interrupted true] (deref got 5000 [:no-result])))
          (is (true? (deref stopped 5000 false)))
          (is (= [] @calls)))))))

(deftest ^{:stratum 1} test-a-helper-image-without-its-dockerfiles-label-is-refused
  (testing "given the helper's built image with no ai.miniforge.sidecar label, or another value → refused as unmarked,
            naming the image, and no network or container is made"
    (doseq [label [nil "task-gateway"]]
      (let [calls (atom [])]
        (with-redefs [network/read-runtime-facts (fn [_ _] {:facts qualified-facts})
                      gateway-image/ensure-image! (fn [& _] (result/ok {:image digest}))
                      oci-img/image-identity  (fn [& _] {:digest digest :sidecar label})
                      network/create-network! (fn [& _] (swap! calls conj :network) (result/ok {}))]
          (let [r (git-helper/launch! descriptor "c1" "a1" (deadline-in 90000) nil)]
            (is (= :git-helper/image-unmarked (get-in r [:error :code])) (pr-str label))
            (is (str/includes? (get-in r [:error :message]) (images/image :git-helper)) (pr-str label))
            (is (= [] @calls) (pr-str label))))))))

(deftest ^{:stratum 1} test-the-launch-checks-the-capsules-deadline-before-its-preflight
  ;; launch! with the runtime check, the image's preparation and the start
  ;; stubbed, the clock reading CLOCK and the deadline DEADLINE-MS: [result
  ;; calls], each call a step, the preparation's [:prepare its timeout].
  (let [launched (fn [deadline-ms clock]
                   (let [calls (atom [])]
                     (with-redefs [git-helper/now-ms         clock
                                   network/read-runtime-facts (fn [_ _] (swap! calls conj :facts) {:facts qualified-facts})
                                   git-helper/prepare-image! (fn [_ s] (swap! calls conj [:prepare (:prepare-timeout-ms s)])
                                                               (result/ok {:digest digest}))
                                   git-helper/start!         (fn [& _] (swap! calls conj :start) (result/ok helper))]
                       [(git-helper/launch! descriptor "c1" "a1" deadline-ms nil) @calls])))]
    (testing "given a deadline that has passed when the launch begins → :timeout naming the helper, and no runtime
              call"
      (let [[r calls] (launched clock-ms (constantly clock-ms))]
        (is (= :timeout (get-in r [:error :code])))
        (is (str/includes? (get-in r [:error :message]) "c1-git"))
        (is (= [] calls))))
    (testing "given the deadline passing during the runtime check → :timeout, and the image is not prepared"
      (let [[r calls] (launched (+ clock-ms 5000) (stepped-clock [clock-ms (+ clock-ms 5000)]))]
        (is (= :timeout (get-in r [:error :code])))
        (is (= [:facts] calls))))
    (testing "given 5 s left before the image's preparation → its wait is 5 s, under the setting's 120 s; with no
              deadline, or more time left than the setting, the setting's"
      (is (= [:facts [:prepare 5000] :start] (second (launched (+ clock-ms 5000) (constantly clock-ms)))))
      (is (= [:facts [:prepare 120000] :start] (second (launched nil (constantly clock-ms)))))
      (is (= [:facts [:prepare 120000] :start] (second (launched (+ clock-ms 600000) (constantly clock-ms))))))))

(deftest ^{:stratum 1} test-the-helpers-network-create-is-bounded-by-the-time-left
  ;; start! with the create stubbed by CREATE, the clock at `clock-ms` and
  ;; the deadline DEADLINE-MS: {:result :thrown :calls}, each call a step
  ;; or [:network its timeout].
  (let [started! (fn [deadline-ms create]
                   (let [calls (atom [])]
                     (with-redefs [git-helper/now-ms         (constantly clock-ms)
                                   network/create-network!   (fn [_ net _ _ _ ms] (swap! calls conj [:network ms])
                                                               (create net))
                                   oci-run/run-runtime-timed (fn [& _] (swap! calls conj :run)
                                                               {:exit 0 :out (str container-id "\n") :err ""})
                                   oci-ctr/exec-in-container (fn [& _] (version-result "git version 2.56.1\n" 0))
                                   git-helper/remove!        (fn [_ _] (swap! calls conj :remove) (result/ok {:released? true}))]
                       (let [[r thrown] (try+ [(git-helper/start! descriptor helper-settings/default-settings helper
                                                                  digest deadline-ms)]
                                              (catch Object _ [nil (:throwable &throw-context)]))]
                         {:result r :thrown thrown :interrupted? (Thread/interrupted) :calls @calls}))))
        ok       (fn [net] (result/ok {:network net}))]
    (testing "given a deadline that has passed before the network is created → :timeout naming the helper, and no
              network create, run or removal, since nothing was made"
      (let [{:keys [result calls]} (started! clock-ms ok)]
        (is (= :timeout (get-in result [:error :code])))
        (is (str/includes? (get-in result [:error :message]) "c1-git"))
        (is (= [] calls) "no network create, run or removal")))
    (testing "given 20 s left before the create → the create waits 20 s, under the release default; with no deadline,
              the default"
      (is (= [:network 20000] (first (:calls (started! (+ clock-ms 20000) ok)))))
      (is (= [:network oci-run/default-release-timeout-ms] (first (:calls (started! nil ok))))))
    (testing "given a create that its bound stops → :timeout, no run, and the attempt's helper removed once"
      (let [{:keys [result calls]} (started! (+ clock-ms 20000) (fn [_] (result/err :timeout "slow" {})))]
        (is (= :timeout (get-in result [:error :code])))
        (is (= [[:network 20000] :remove] calls))))
    (testing "given an interrupt pending once the network exists → no container starts, the helper is removed once,
              and InterruptedException is thrown with the interrupt set"
      (let [{:keys [thrown interrupted? calls]}
            (started! (+ clock-ms 20000) (fn [net] (.interrupt (Thread/currentThread)) (result/ok {:network net})))]
        (is (instance? InterruptedException thrown))
        (is (true? interrupted?))
        (is (= [[:network 20000] :remove] calls))))))

(deftest ^{:stratum 1} test-the-runtime-check-is-bounded-by-the-time-left
  ;; launch! with the facts read stubbed by FACTS (given its timeout), the
  ;; preparation and start stubbed, the clock at `clock-ms`: [result calls].
  (let [launched (fn [deadline-ms facts & [clock]]
                   (let [calls (atom [])]
                     (with-redefs [git-helper/now-ms          (or clock (constantly clock-ms))
                                   network/read-runtime-facts (fn [_ ms] (swap! calls conj [:facts ms]) (facts))
                                   git-helper/prepare-image!  (fn [& _] (swap! calls conj :prepare) (result/ok {:digest digest}))
                                   git-helper/start!          (fn [& _] (swap! calls conj :start) (result/ok helper))]
                       [(git-helper/launch! descriptor "c1" "a1" deadline-ms nil) @calls])))
        read     (constantly {:facts qualified-facts})]
    (testing "given 5 s left → the runtime's info call waits 5 s; with no deadline, the release default"
      (is (= [[:facts 5000] :prepare :start] (second (launched (+ clock-ms 5000) read))))
      (is (= [[:facts oci-run/default-release-timeout-ms] :prepare :start] (second (launched nil read)))))
    (testing "given an info call that its bound stops → :timeout naming the helper, not an unqualified runtime, and
              the image is not prepared"
      (let [[r calls] (launched (+ clock-ms 5000) (constantly {:facts nil :timed-out? true}))]
        (is (= :timeout (get-in r [:error :code])))
        (is (str/includes? (get-in r [:error :message]) "c1-git"))
        (is (= [[:facts 5000]] calls))))
    (testing "given 5 s left at the deadline check and the clock at the deadline by the next read → the info call
              still waits the 5 s that check read, never a bound of zero, and the image is not prepared"
      (let [[r calls] (launched (+ clock-ms 5000) read (stepped-clock [clock-ms (+ clock-ms 5000)]))]
        (is (= :timeout (get-in r [:error :code])))
        (is (= [[:facts 5000]] calls))))))

(deftest ^{:stratum 1} test-the-helper-runs-the-id-its-own-build-wrote
  ;; prepare-image! through the real gateway-image path: each `build` writes
  ;; BUILT-ID to its --iidfile, `image inspect` finds an image while PRESENT
  ;; holds true, and the identity inspect prints INSPECTED with the label.
  (let [prepared (fn [built-id inspected present]
                   (let [calls (atom [])]
                     (with-redefs [gateway-image/built-ids (atom {})
                                   gateway-image/builds    (atom {})
                                   oci-run/run-runtime-timed
                                   (fn [ms _ & args]
                                     (swap! calls conj [(first args) ms])
                                     (if (= "build" (first args))
                                       (do (spit (flag-value (vec args) "--iidfile") built-id)
                                           (swap! calls conj [:tag (flag-value (vec args) "-t")])
                                           {:exit 0 :out "" :err ""})
                                       {:exit (if @present 0 1) :out "" :err ""}))
                                   oci-run/run-runtime
                                   (fn [_ & args] (swap! calls conj [:identity (nth args 2)])
                                     {:exit 0 :out (str (subs inspected 7) "\ngit-helper\n") :err ""})]
                       [(git-helper/prepare-image! descriptor helper-settings/default-settings)
                        (git-helper/prepare-image! descriptor helper-settings/default-settings)
                        @calls])))
        ms (:prepare-timeout-ms helper-settings/default-settings)]
    (testing "given a build that writes its id → that id, built once with the helper's tag and bound, inspected by
              id, and reused while the store holds it"
      (let [[r1 r2 calls] (prepared digest digest (atom true))]
        (is (= {:digest digest} (:data r1)))
        (is (= {:digest digest} (:data r2)))
        (is (= [["build" ms] [:tag (images/image :git-helper)] ["image" oci-run/default-exec-timeout-ms]
                [:identity digest] ["image" oci-run/default-exec-timeout-ms] [:identity digest]]
               calls))))
    (testing "given the identity inspect of the id naming another image → :git-helper/image-not-local"
      (let [[r1] (prepared digest (str "sha256:" (apply str (repeat 64 "d"))) (atom true))]
        (is (= :git-helper/image-not-local (get-in r1 [:error :code])))))
    (testing "given a store that does not hold the built id → :git-helper/image-not-in-store naming the image, and
              the next preparation builds again"
      (let [[r1 _ calls] (prepared digest digest (atom false))]
        (is (= :git-helper/image-not-in-store (get-in r1 [:error :code])))
        (is (str/includes? (get-in r1 [:error :message]) (images/image :git-helper)))
        (is (= 2 (count (filter #(= "build" (first %)) calls))))))))

(deftest ^{:stratum 1} test-a-failed-or-unfinished-helper-build-fails-the-preparation
  (testing "given a build that fails → :git-helper/image-build-failed naming the image and the reason; given one
            still running when the wait ends → :timeout naming the image"
    (doseq [[built code text] [[(result/err :egress/gateway-image-failed "x" {:reason "FAKE build error"})
                                :git-helper/image-build-failed "FAKE build error"]
                               [(result/err :egress/gateway-image-building "x" {})
                                :timeout (images/image :git-helper)]]]
      (let [asked (atom nil)]
        (with-redefs [gateway-image/ensure-image! (fn [_ k wait build] (reset! asked [k wait build]) built)]
          (let [r  (git-helper/prepare-image! descriptor helper-settings/default-settings)
                ms (:prepare-timeout-ms helper-settings/default-settings)]
            (is (= code (get-in r [:error :code])) (pr-str code))
            (is (str/includes? (get-in r [:error :message]) text) (pr-str code))
            (is (= [:git-helper ms ms] @asked) (pr-str code))))))))

(deftest ^{:stratum 1} test-the-helpers-label-is-read-whole
  (testing "given an inspect whose label value has a line break before git-helper, or text after it on another line
            → refused as unmarked; git-helper alone, as the CLI prints it → the digest"
    (doseq [[label code] [["\ngit-helper" :git-helper/image-unmarked]
                          ["git-helper\nmore" :git-helper/image-unmarked]
                          ["git-helper " :git-helper/image-unmarked]
                          ["git-helper" nil]]]
      (with-redefs [gateway-image/ensure-image! (fn [& _] (result/ok {:image digest}))
                    oci-run/run-runtime         (fn [& _] {:exit 0 :out (str (subs digest 7) "\n" label "\n") :err ""})]
        (let [r (git-helper/prepare-image! descriptor helper-settings/default-settings)]
          (is (= code (get-in r [:error :code])) (pr-str label))
          (when-not code (is (= {:digest digest} (:data r)) (pr-str label))))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-the-helpers-start-and-git-check-are-bounded-by-the-time-left
  (testing "given 20 s left once the network exists and 15 s once the container runs → the run's timeout is 20 s
            and the git check's 15 s, under their settings' 120 s and 30 s"
    (let [seen (atom {})]
      (with-redefs [network/create-network!   (fn [_ net & _] (result/ok {:network net}))
                    git-helper/now-ms         (stepped-clock [clock-ms clock-ms (+ clock-ms 5000)])
                    oci-run/run-runtime-timed (fn [timeout-ms & _] (swap! seen assoc :run timeout-ms) started)
                    oci-ctr/exec-in-container (fn [_ _ _ opts _] (swap! seen assoc :exec (:timeout-ms opts))
                                                (version-result "git version 2.56.1\n" 0))]
        (is (result/ok? (git-helper/start! descriptor helper-settings/default-settings helper digest (+ clock-ms 20000))))
        (is (= {:run 20000 :exec 15000} @seen)))))
  (testing "given the deadline passing while the container starts → :timeout naming the helper, no git check, and
            the helper removed once"
    (let [calls (atom [])]
      (with-redefs [network/create-network!   (fn [_ net & _] (result/ok {:network net}))
                    git-helper/now-ms         (stepped-clock [clock-ms clock-ms (+ clock-ms 20000)])
                    oci-run/run-runtime-timed (fn [& _] started)
                    oci-ctr/exec-in-container (fn [& _] (swap! calls conj :exec) (version-result "git version 2.56.1\n" 0))
                    git-helper/remove!        (fn [_ _] (swap! calls conj :remove) (result/ok {:released? true}))]
        (let [r (git-helper/start! descriptor helper-settings/default-settings helper digest (+ clock-ms 20000))]
          (is (= :timeout (get-in r [:error :code])))
          (is (str/includes? (get-in r [:error :message]) "c1-git"))
          (is (= [:remove] @calls))))))
  (testing "given the deadline passing while the container starts, and a removal that leaves the container → the
            message does not say the helper was removed, and :git-helper/removal names it"
    (with-redefs [network/create-network!   (fn [_ net & _] (result/ok {:network net}))
                  git-helper/now-ms         (stepped-clock [clock-ms clock-ms (+ clock-ms 20000)])
                  oci-run/run-runtime-timed (fn [& _] started)
                  git-helper/remove!        (fn [_ _] (result/ok {:released? false}))]
      (let [r (git-helper/start! descriptor helper-settings/default-settings helper digest (+ clock-ms 20000))]
        (is (= :timeout (get-in r [:error :code])))
        (is (not (str/includes? (get-in r [:error :message]) "removed")))
        (is (= "c1-git" (get-in r [:error :data :git-helper/removal :container])))))))

(deftest ^{:stratum 2} test-a-git-check-that-passes-after-the-deadline-removes-the-helper
  (testing "given a git check that passes but returns once the deadline has passed, as the exec's host grace allows
            → :timeout naming the helper, and the helper removed once"
    (let [calls (atom [])]
      (with-redefs [network/create-network!   (fn [_ net & _] (result/ok {:network net}))
                    git-helper/now-ms         (stepped-clock [clock-ms clock-ms clock-ms (+ clock-ms 20000)])
                    oci-run/run-runtime-timed (fn [& _] started)
                    oci-ctr/exec-in-container (fn [& _] (swap! calls conj :exec) (version-result "git version 2.56.1\n" 0))
                    git-helper/remove!        (fn [_ _] (swap! calls conj :remove) (result/ok {:released? true}))]
        (let [r (git-helper/start! descriptor helper-settings/default-settings helper digest (+ clock-ms 20000))]
          (is (= :timeout (get-in r [:error :code])))
          (is (str/includes? (get-in r [:error :message]) "c1-git"))
          (is (= [:exec :remove] @calls))))))
  (testing "given a git check that passes with time left → ok, and no removal"
    (let [calls (atom [])]
      (with-redefs [network/create-network!   (fn [_ net & _] (result/ok {:network net}))
                    git-helper/now-ms         (stepped-clock [clock-ms clock-ms clock-ms (+ clock-ms 19999)])
                    oci-run/run-runtime-timed (fn [& _] started)
                    oci-ctr/exec-in-container (fn [& _] (swap! calls conj :exec) (version-result "git version 2.56.1\n" 0))
                    git-helper/remove!        (fn [_ _] (swap! calls conj :remove) (result/ok {:released? true}))]
        (is (result/ok? (git-helper/start! descriptor helper-settings/default-settings helper digest (+ clock-ms 20000))))
        (is (= [:exec] @calls))))))

(deftest ^{:stratum 2} test-an-interrupt-during-the-launch-removes-the-helper-and-throws
  (testing "given an interrupt during `git --version`, which the runtime command answers with exit 130, or one
            that lands after every step passed → removed once, then InterruptedException with the interrupt set"
    (doseq [[case exec-result] [["exit 130" (version-result "" 130)]
                                ["after the steps" (version-result "git version 2.56.1\n" 0)]]]
      (let [{:keys [result thrown interrupted? removals]}
            (start-with {:run    (constantly started)
                         :exec   #(do (.interrupt (Thread/currentThread)) exec-result)
                         :remove #(result/ok {:released? true})})]
        (is (instance? InterruptedException thrown) case)
        (is (str/includes? (str (ex-message thrown)) "c1-git") case)
        (is (true? interrupted?) case)
        (is (nil? result) case)
        (is (= 1 removals) case)))))

(deftest ^{:stratum 2} test-a-removal-that-does-not-finish-is-reported-with-the-launchs-own-failure
  (testing "given a git older than the floor, and a removal that errs, leaves the container, or throws →
            the launch's failure, carrying :git-helper/removal naming the container, network and attempt; one removal"
    (doseq [[case remove k] [["errs" #(result/err :oci/remove-failed "boom") :result]
                             ["leaves the container" #(result/ok {:released? false}) :result]
                             ["throws" #(throw (ex-info "boom" {})) :thrown]]]
      (let [{:keys [result removals]}
            (start-with {:run    (constantly started)
                         :exec   (constantly (version-result "git version 2.43.7\n" 0))
                         :remove remove})
            removal (get-in result [:error :data :git-helper/removal])]
        (is (= :git-helper/git-too-old (get-in result [:error :code])) case)
        (is (= ["c1-git" "c1-git-net" "a1"] ((juxt :container :network :attempt) removal)) case)
        (is (str/includes? (str (:message removal)) "c1-git") case)
        (is (some? (get removal k)) case)
        (is (= 1 removals) case))))
  (testing "given a removal that finishes → the launch's failure alone"
    (let [{:keys [result removals]}
          (start-with {:run    (constantly started)
                       :exec   (constantly (version-result "git version 2.43.7\n" 0))
                       :remove #(result/ok {:released? true})})]
      (is (= :git-helper/git-too-old (get-in result [:error :code])))
      (is (not (contains? (get-in result [:error :data]) :git-helper/removal)))
      (is (= 1 removals)))))

(deftest ^{:stratum 2} test-a-launch-throw-is-kept-when-its-removal-fails-too
  (testing "given a run that throws, and a removal that throws or errs → the run's exception, with the removal's
            failure suppressed on it; one removal"
    (doseq [[case remove] [["throws" #(throw (ex-info "removal boom" {}))]
                           ["errs" #(result/err :oci/remove-failed "removal boom")]]]
      (let [{:keys [thrown removals]}
            (start-with {:run    #(throw (IllegalStateException. "run boom"))
                         :exec   (constantly (version-result "" 0))
                         :remove remove})]
        (is (instance? IllegalStateException thrown) case)
        (is (= "run boom" (ex-message thrown)) case)
        (is (= 1 (count (.getSuppressed ^Throwable thrown))) case)
        (is (= 1 removals) case)))))

(deftest ^{:stratum 2} test-an-interrupt-during-a-failed-launchs-removal-is-thrown
  (testing "given a git older than the floor, and an interrupt while the removal runs → InterruptedException with the
            interrupt set, and a removal that does not finish suppressed on it; one removal"
    (doseq [[case removal suppressed] [["finishes" (result/ok {:released? true}) 0]
                                       ["leaves the container" (result/ok {:released? false}) 1]]]
      (let [caller (Thread/currentThread)
            {:keys [result thrown interrupted? removals]}
            (start-with {:run    (constantly started)
                         :exec   (constantly (version-result "git version 2.43.7\n" 0))
                         :remove #(do (.interrupt caller) removal)})]
        (is (instance? InterruptedException thrown) case)
        (is (true? interrupted?) case)
        (is (nil? result) case)
        (is (= suppressed (count (some-> ^Throwable thrown .getSuppressed))) case)
        (is (= 1 removals) case)))))

(deftest ^{:stratum 2} test-a-launch-throw-with-an-interrupt-pending-after-its-removal-is-thrown-as-the-interrupt
  (testing "given a run that throws, with an interrupt landing during the removal or set before the throw → one
            removal, then InterruptedException with the interrupt set and the run's exception suppressed on it"
    (let [caller (Thread/currentThread)]
      (doseq [[case run remove] [["during the removal" #(throw (IllegalStateException. "run boom"))
                                  #(do (.interrupt caller) (result/ok {:released? true}))]
                                 ["before the throw" #(do (.interrupt caller) (throw (IllegalStateException. "run boom")))
                                  #(result/ok {:released? true})]]]
        (let [{:keys [result thrown interrupted? removals]}
              (start-with {:run run :exec (constantly (version-result "" 0)) :remove remove})]
          (is (instance? InterruptedException thrown) case)
          (is (= ["run boom"] (map ex-message (some-> ^Throwable thrown .getSuppressed))) case)
          (is (true? interrupted?) case)
          (is (nil? result) case)
          (is (= 1 removals) case))))))

(deftest ^{:stratum 2} test-a-launch-throw-carrying-data-is-rethrown-whole
  (testing "given a run that throws an ex-info, or an exception caused by one, and a removal that finishes → that
            exception, with no interrupt; with an interrupt set before the throw → InterruptedException with it
            suppressed; one removal"
    (let [caller (Thread/currentThread)]
      (doseq [[case interrupt? run-boom]
              [["ex-info" false #(ex-info "run boom" {:step :run})]
               ["caused by an ex-info" false #(IllegalStateException. "run boom" (ex-info "cause" {:step :run}))]
               ["ex-info with an interrupt" true #(ex-info "run boom" {:step :run})]]]
        (let [{:keys [result thrown interrupted? removals]}
              (start-with {:run    #(do (when interrupt? (.interrupt caller)) (throw (run-boom)))
                           :exec   (constantly (version-result "" 0))
                           :remove #(result/ok {:released? true})})
              surfaced (if interrupt? (first (.getSuppressed ^Throwable thrown)) thrown)]
          (is (= interrupt? (instance? InterruptedException thrown)) case)
          (is (= "run boom" (ex-message surfaced)) case)
          (is (= interrupt? (true? interrupted?)) case)
          (is (nil? result) case)
          (is (= 1 removals) case))))))

(deftest ^{:stratum 2} test-an-interrupt-a-failed-launchs-removal-throws-is-thrown-with-the-flag-set
  (testing "given a git older than the floor, and a removal that throws InterruptedException on the thread it runs
            on, bare or as the cause of another exception → that InterruptedException, with this thread's interrupt
            set; one removal"
    (doseq [[case throw!] [["bare" #(throw (InterruptedException. "removal stopped"))]
                           ["wrapped" #(throw (ex-info "removal wrapper" {} (InterruptedException. "removal stopped")))]]]
      (let [{:keys [result thrown interrupted? removals]}
            (start-with {:run    (constantly started)
                         :exec   (constantly (version-result "git version 2.43.7\n" 0))
                         :remove throw!})]
        (is (instance? InterruptedException thrown) case)
        (is (= "removal stopped" (ex-message thrown)) case)
        (is (true? interrupted?) case)
        (is (nil? result) case)
        (is (= 1 removals) case)))))

(deftest ^{:stratum 2} test-an-error-the-removal-throws-ends-the-launch
  (testing "given a git older than the floor, and a removal that throws an Error → that Error; one removal"
    (let [{:keys [result thrown removals]}
          (start-with {:run    (constantly started)
                       :exec   (constantly (version-result "git version 2.43.7\n" 0))
                       :remove #(throw (AssertionError. "removal error"))})]
      (is (instance? AssertionError thrown))
      (is (nil? result))
      (is (= 1 removals))))
  (testing "given a run that throws, and a removal that throws an Error → that Error, with the run's exception
            suppressed on it"
    (let [{:keys [thrown removals]}
          (start-with {:run    #(throw (IllegalStateException. "run boom"))
                       :exec   (constantly (version-result "" 0))
                       :remove #(throw (AssertionError. "removal error"))})]
      (is (instance? AssertionError thrown))
      (is (= ["run boom"] (map ex-message (some-> ^Throwable thrown .getSuppressed))))
      (is (= 1 removals)))))

(deftest ^{:stratum 2} test-a-launch-starts-the-helper-and-checks-its-git
  (testing "given a git that checks bundles → an isolated network, run, version check; ok with the helper"
    (let [[r calls] (launch-with nil 0 "git version 2.56.1\n")]
      (is (= (result/ok (assoc helper :id container-id)) r))
      (is (= [:ensure :digest :network :run :exec] (steps calls)))
      (is (= ["c1-git-net" [:isolated-network-create]] (some (fn [[step arg]] (when (= :network step) arg)) calls)))
      (is (= :git-helper (second (first calls))))
      (is (= digest (second (second calls))) "the inspect reads the id the build gave")
      (is (= [container-id ["git" "--version"]] (second (last calls))))))
  (testing "given a run that prints no full container id, or a short one → :git-helper/start-failed naming the
            container, no git check, and the helper removed by its attempt's label"
    (doseq [out ["" "\n" "cccccccccccc\n"]]
      (let [[r calls] (launch-with nil {:exit 0 :out out :err ""} "git version 2.56.1\n")]
        (is (= :git-helper/start-failed (get-in r [:error :code])) (pr-str out))
        (is (str/includes? (get-in r [:error :message]) "c1-git") (pr-str out))
        (is (= [:ensure :digest :network :run :remove :remove-network] (steps calls)) (pr-str out))
        (is (= [:remove ["a1" oci-ctr/helper-attempt-label]] (first (filter (comp #{:remove} first) calls)))
            (pr-str out)))))
  (testing "given a start that the runner's own timeout stops → :timeout naming the container and its bound; a
            runtime that exits 124 itself → :git-helper/start-failed; the helper removed either way"
    (let [[r calls] (launch-with nil {:exit 124 :out "" :err "deadline" :timed-out? true} "git version 2.56.1\n")]
      (is (= :timeout (get-in r [:error :code])))
      (is (str/includes? (get-in r [:error :message]) "c1-git"))
      (is (str/includes? (get-in r [:error :message]) "90000"))
      (is (= [:ensure :digest :network :run :remove :remove-network] (steps calls))))
    (let [[r calls] (launch-with nil {:exit 124 :out "" :err "exited 124"} "git version 2.56.1\n")]
      (is (= :git-helper/start-failed (get-in r [:error :code])))
      (is (= [:ensure :digest :network :run :remove :remove-network] (steps calls))))))

(deftest ^{:stratum 2} test-the-helper-stops-by-the-capsules-deadline-read-just-before-it-starts
  (testing "given a deadline 30 s after the clock once the network exists → the helper's keep-alive is 30 s"
    (let [[r calls] (launch-with nil 0 "git version 2.56.1\n" (+ clock-ms 30000))]
      (is (result/ok? r))
      (is (= ["--entrypoint" "/bin/sleep" digest "30"] (take-last 4 (some (fn [[step argv]] (when (= :run step) argv)) calls))))))
  (testing "given a deadline that passes once the network exists → :timeout naming the helper, no run, and the network
            removed"
    (let [[r calls] (launch-with nil 0 "git version 2.56.1\n" (+ clock-ms 30000)
                                 (stepped-clock [clock-ms clock-ms clock-ms (+ clock-ms 30000)]))]
      (is (= :timeout (get-in r [:error :code])))
      (is (str/includes? (get-in r [:error :message]) "c1-git"))
      (is (= [:ensure :digest :network :remove :remove-network] (steps calls))))))

(deftest ^{:stratum 2} test-a-failed-launch-removes-what-it-made
  (testing "given a task image's key as the helper's image → refused before any runtime call"
    (let [[r calls] (launch-with {:image-key :minimal} 0 "git version 2.56.1\n")]
      (is (= :git-helper/invalid-settings (get-in r [:error :code])))
      (is (empty? calls))))
  (testing "given the capsule's uid → refused before any runtime call"
    (let [[r calls] (launch-with {:uid (registry/default :podman :uid)} 0 "git version 2.56.1\n")]
      (is (= :git-helper/shared-uid (get-in r [:error :code])))
      (is (empty? calls))))
  (testing "given a git older than the floor → the helper and its network are removed"
    (let [[r calls] (launch-with nil 0 "git version 2.43.7\n")]
      (is (= :git-helper/git-too-old (get-in r [:error :code])))
      (is (= [:ensure :digest :network :run :exec :remove :remove-network] (steps calls)))
      (is (= [[:remove ["a1" oci-ctr/helper-attempt-label]] [:remove-network "c1-git-net"]] (take-last 2 calls)))))
  (testing "given a run that fails → removed, and its error names the container"
    (let [[r calls] (launch-with nil 125 "git version 2.56.1\n")]
      (is (= :git-helper/start-failed (get-in r [:error :code])))
      (is (str/includes? (get-in r [:error :message]) "c1-git"))
      (is (= [:ensure :digest :network :run :remove :remove-network] (steps calls))))))
