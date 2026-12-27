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
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.git-helper :as git-helper]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.git-helper-settings :as helper-settings]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.image :as oci-img]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.network :as network]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.process :as oci-run]
   [ai.miniforge.dag-executor.protocols.impl.runtime.registry :as registry]
   [ai.miniforge.dag-executor.result :as result]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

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

(defn- ^{:stratum 0} version-result
  "An exec result of `git --version` printing OUT with EXIT."
  [out exit]
  (result/ok {:exit-code exit :stdout out :stderr ""}))

(defn- ^{:stratum 0} flag-value
  "The argument after FLAG in ARGV."
  [argv flag]
  (second (drop-while #(not= flag %) argv)))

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
                        [{:home "tmp"} ":home"] [{:extra 1} ":extra"]]]
    (testing (str "given " (pr-str packaged) " → refused, naming " k)
      (let [r (helper-settings/settings packaged)]
        (is (= :git-helper/invalid-settings (get-in r [:error :code])))
        (is (str/includes? (get-in r [:error :message]) k))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} launch-with
  "Runs `git-helper/launch!` for c1 in a1 with PACKAGED settings, the
   runtime steps stubbed: `run` exits RUN-EXIT, `git --version` prints
   VERSION. Returns [result calls], each call a [step argument] pair."
  [packaged run-exit version]
  (let [calls (atom [])
        step! (fn [step arg] (swap! calls conj [step arg]))]
    (with-redefs [oci-img/ensure-image!          (fn [_ k & _] (step! :ensure k) (result/ok {}))
                  network/runtime-facts          (fn [_] qualified-facts)
                  oci-img/resolve-image-digest!  (fn [_ image] (step! :digest image) digest)
                  network/create-network!        (fn [_ net _ _] (step! :network net) (result/ok {:network net}))
                  oci-run/run-runtime-timed      (fn [_ _ & argv] (step! :run (vec argv)) {:exit run-exit :err "boom"})
                  oci-ctr/exec-in-container      (fn [_ id cmd _ _] (step! :exec [id cmd]) (version-result version 0))
                  oci-ctr/remove-attempt-containers (fn [_ attempt] (step! :remove attempt)
                                                      (result/ok {:released? true}))
                  network/remove-network!        (fn [_ net _] (step! :remove-network net)
                                                   (result/ok {:released? true}))]
      [(git-helper/launch! descriptor "c1" "a1" 90000 packaged) @calls])))

(deftest ^{:stratum 1} test-a-runtime-not-qualified-for-the-helpers-network-is-refused-naming-the-fact
  (testing "given Podman facts with one the registry does not qualify, an older version, or none read →
            refused naming that fact, before any image, network or container"
    (doseq [[facts fact] [[(assoc qualified-facts :rootless "true") :rootless]
                          [(assoc qualified-facts :network-backend-version "netavark 1.16.0") :network-backend-version]
                          [(assoc qualified-facts :version "5.8.2") :version]
                          [nil :info]]]
      (let [calls (atom [])]
        (with-redefs [network/runtime-facts   (fn [_] facts)
                      oci-img/ensure-image!   (fn [& _] (swap! calls conj :ensure) (result/ok {}))
                      network/create-network! (fn [& _] (swap! calls conj :network) (result/ok {}))]
          (let [r (git-helper/launch! descriptor "c1" "a1" 90000 nil)]
            (is (= :egress/runtime-unqualified (get-in r [:error :code])) (pr-str facts))
            (is (= fact (get-in r [:error :data :fact])) (pr-str facts))
            (is (= [] @calls)))))))
  (testing "given Docker, which passes no options for the network → no facts are read"
    (let [read? (atom false)]
      (with-redefs [network/runtime-facts (fn [_] (reset! read? true) nil)
                    oci-img/ensure-image! (fn [& _] (result/err :stop "stop"))]
        (is (= :stop (get-in (git-helper/launch! {:runtime/kind :docker} "c1" "a1" 90000 nil) [:error :code])))
        (is (false? @read?))))))

(deftest ^{:stratum 1} test-the-helper-runs-alone-as-a-user-of-its-own
  (doseq [kind [:podman :docker]]
    (let [s    helper-settings/default-settings
          argv (vec (git-helper/run-argv kind s helper digest 90000))]
      (testing (str "given " (name kind) " → its own network and user, no ipc, nothing mounted")
        (is (every? string? argv) "each argument is one string, as the runtime CLI takes it")
        (is (= "--pull=never" (nth argv 2)))
        (is (= "c1-git-net" (flag-value argv "--network")))
        (is (= "10001:10001" (flag-value argv "--user")))
        (is (= "ai.miniforge.launch-attempt=a1" (flag-value argv "--label")))
        (is (= ["--ipc=none"] (filter #(str/starts-with? % "--ipc") argv)))
        (is (every? (set argv) ["--read-only" "--cap-drop=ALL" "--security-opt=no-new-privileges"]))
        (is (= (registry/flag kind :private-pid) (seq (filter #(str/starts-with? % "--pid") argv))))
        (is (= (registry/flag kind :no-implicit-tmpfs) (seq (filter #(str/starts-with? % "--read-only-") argv))))
        (is (not-any? #{"-v" "--volume" "--mount" "--volumes-from" "--privileged"} argv))
        (is (str/starts-with? (flag-value argv "--tmpfs") "/tmp:rw,nosuid,nodev,noexec,size=768m,")))
      (testing (str "given " (name kind) " and a 90 s limit → the capsule's keep-alive from the digest")
        (is (= ["--entrypoint" "/bin/sleep" digest "90"] (take-last 4 argv))))))
  (testing "given Podman, whose config can default pid to the host's and adds tmpfs to a read-only root →
            a private pid namespace and no added tmpfs; Docker → neither flag, which it does not need"
    (is (= ["--pid=private"] (registry/flag :podman :private-pid)))
    (is (= ["--read-only-tmpfs=false"] (registry/flag :podman :no-implicit-tmpfs)))
    (is (nil? (registry/flag :docker :private-pid)))
    (is (nil? (registry/flag :docker :no-implicit-tmpfs))))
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
  (testing "given an older git, a failed exec, or output naming no version → refused, naming the floor"
    (doseq [r [(version-result "git version 2.55.2\n" 0) (version-result "git version 2.56.1\n" 1)
               (version-result "sh: git: not found\n" 0) (result/err :exec-failed "no")]]
      (is (= :git-helper/git-too-old (get-in (git-helper/version-refusal r) [:error :code])) (pr-str r))
      (is (str/includes? (get-in (git-helper/version-refusal r) [:error :message]) "2.56")))))

(deftest ^{:stratum 1} test-the-gate-refuses-a-helper-image-not-pinned-by-digest
  (testing "given a digest → passes; given a tag → refused by the security gate"
    (is (nil? (git-helper/gate-refusal descriptor digest ["sleep" "infinity"])))
    (is (= :security-policy-violation
           (get-in (git-helper/gate-refusal descriptor "git-helper:latest" ["sleep" "infinity"])
                   [:error :code])))))

(deftest ^{:stratum 1} test-a-helper-whose-container-stays-keeps-its-network
  (testing "given a container removal that fails → not released, and the network is not touched"
    (let [touched (atom false)]
      (with-redefs [oci-ctr/remove-attempt-containers (fn [_ _] (result/ok {:released? false}))
                    network/remove-network!           (fn [& _] (reset! touched true) (result/ok {:released? true}))]
        (is (false? (get-in (git-helper/remove! descriptor helper) [:data :released?])))
        (is (false? @touched))))))

(deftest ^{:stratum 1} test-a-start-stopped-by-a-throw-removes-what-it-made-and-rethrows
  (testing "given a run that throws, as an interrupt does → the container and network are removed, and the throw goes on"
    (let [calls (atom [])]
      (with-redefs [network/create-network!           (fn [_ net _ _] (swap! calls conj :network) (result/ok {:network net}))
                    oci-run/run-runtime-timed         (fn [& _] (throw (InterruptedException. "stopped")))
                    oci-ctr/remove-attempt-containers (fn [_ attempt] (swap! calls conj [:remove attempt])
                                                        (result/ok {:released? true}))
                    network/remove-network!           (fn [_ net _] (swap! calls conj [:remove-network net])
                                                        (result/ok {:released? true}))]
        (is (thrown? InterruptedException
                     (git-helper/start! descriptor helper-settings/default-settings helper digest 90000)))
        (is (= [:network [:remove "a1"] [:remove-network "c1-git-net"]] @calls))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-launch-starts-the-helper-and-checks-its-git
  (testing "given a git that checks bundles → network, run, version check; ok with the helper"
    (let [[r calls] (launch-with nil 0 "git version 2.56.1\n")]
      (is (= (result/ok helper) r))
      (is (= [:ensure :digest :network :run :exec] (steps calls)))
      (is (= :git-helper (second (first calls))))
      (is (= ["c1-git" ["git" "--version"]] (second (last calls)))))))

(deftest ^{:stratum 2} test-a-failed-launch-removes-what-it-made
  (testing "given the capsule's uid → refused before any runtime call"
    (let [[r calls] (launch-with {:uid (registry/default :podman :uid)} 0 "git version 2.56.1\n")]
      (is (= :git-helper/shared-uid (get-in r [:error :code])))
      (is (empty? calls))))
  (testing "given a git older than the floor → the helper and its network are removed"
    (let [[r calls] (launch-with nil 0 "git version 2.43.7\n")]
      (is (= :git-helper/git-too-old (get-in r [:error :code])))
      (is (= [:ensure :digest :network :run :exec :remove :remove-network] (steps calls)))
      (is (= [[:remove "a1"] [:remove-network "c1-git-net"]] (take-last 2 calls)))))
  (testing "given a run that fails → removed, and its error names the container"
    (let [[r calls] (launch-with nil 125 "git version 2.56.1\n")]
      (is (= :git-helper/start-failed (get-in r [:error :code])))
      (is (str/includes? (get-in r [:error :message]) "c1-git"))
      (is (= [:ensure :digest :network :run :remove :remove-network] (steps calls))))))
