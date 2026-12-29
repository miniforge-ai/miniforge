;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-management platform
;; Author: Christopher Lester
;; Line: christopher@miniforge.ai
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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.gateway-gate-test
  "The sidecar's launch gate (N11-delta-2 §5.8.4): the argv the executor
   builds passes, and each rule refuses an argv that breaks it."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.descriptor :as descriptor]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.gateway :as gateway]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.gateway-gate :as gate]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} podman (descriptor/make-descriptor {:runtime-kind :podman}))

(def ^{:stratum 0} image (str "sha256:" (apply str (repeat 64 "a"))))

(def ^{:stratum 0} token "FAKEtokenFAKEtokenFAKEtokenFAKEtokenFAKEtok")

(def ^{:stratum 0} value "sk-ant-api03-FAKE-TEST-VALUE-notarealkey0notarealkey0")

(def ^{:stratum 0} expect
  {:image      (str "sha256:" (apply str (repeat 64 "a")))
   :networks   ["c-net"] :program-dir "/h/gw" :mount-path gateway/mount-path
   :secret-dir gateway/secret-dir
   :secrets    ["FAKEtokenFAKEtokenFAKEtokenFAKEtokenFAKEtok"
                "sk-ant-api03-FAKE-TEST-VALUE-notarealkey0notarealkey0"]})

(def ^{:stratum 0} argv
  (gateway/sidecar-run-args (descriptor/make-descriptor {:runtime-kind :podman})
                            (str "sha256:" (apply str (repeat 64 "a"))) "c-gateway" ["c-net"] "attempt-1" "/h/gw"))

(deftest ^{:stratum 0} test-parse-splits-flags-image-and-command
  (is (= {:flags   [["-d" true] ["--name" "x"] ["--pull" "never"] ["--label" "a=b"]]
          :image   "img" :command ["bb" "-m" "x"] :unknown []}
         (gate/parse-run-argv ["run" "-d" "--name" "x" "--pull=never" "--label" "a=b" "img" "bb" "-m" "x"])))
  (is (= ["--weird" "--pid=host"] (:unknown (gate/parse-run-argv ["run" "--weird" "--pid=host" "img"]))))
  (is (= [["--read-only" "false"]] (:flags (gate/parse-run-argv ["run" "--read-only=false" "img"]))))
  (is (= {:flags [["--http-proxy" true]] :image "false" :command ["img"] :unknown []}
         (gate/parse-run-argv ["run" "--http-proxy" "false" "img"]))
      "a boolean flag takes no separate value, as Podman reads it"))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} rules
  "The rules the gate names for `a`, with `expect` and Podman."
  ([a] (rules podman a expect))
  ([d a e] (set (get-in (gate/check-sidecar d a e) [:error :data :security/rules]))))

(defn- ^{:stratum 1} before-image
  "`argv` with `extra` inserted before the image."
  [extra]
  (let [i (.indexOf ^java.util.List argv image)]
    (vec (concat (subvec argv 0 i) extra (subvec argv i)))))

(deftest ^{:stratum 1} test-the-executors-argv-passes
  (is (:ok? (gate/check-sidecar podman argv expect))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-each-rule-refuses-what-breaks-it
  (doseq [[rule extra] [[:gateway-gate/unknown-flag ["--weird"]]
                        [:gateway-gate/unknown-flag ["--pid=host"]]
                        [:gateway-gate/hardening ["--user" "0:0"]]
                        [:gateway-gate/hardening ["-u" "0:0"]]
                        [:gateway-gate/hardening ["--read-only=false"]]
                        [:gateway-gate/mounts ["--read-only-tmpfs=true"]]
                        [:gateway-gate/env ["--http-proxy" "true"]]
                        [:gateway-gate/hardening ["--pids-limit=-1"]]
                        [:gateway-gate/hardening ["--memory" "8g"]]
                        [:gateway-gate/hardening ["--cpus=4"]]
                        [:gateway-gate/privilege ["--privileged"]]
                        [:gateway-gate/privilege ["--cap-add=NET_ADMIN"]]
                        [:gateway-gate/privilege ["--device" "/dev/fuse"]]
                        [:gateway-gate/privilege ["--security-opt" "seccomp=unconfined"]]
                        [:gateway-gate/mounts ["-v" "/var/run/docker.sock:/s"]]
                        [:gateway-gate/mounts ["--tmpfs" "/tmp"]]
                        [:gateway-gate/networks ["--network" "podman"]]
                        [:gateway-gate/published-port ["-p" "8790:8790"]]
                        [:gateway-gate/published-port ["-P"]]
                        [:gateway-gate/env ["-e" "A=1"]]
                        [:gateway-gate/env ["--env-file" "/h/env"]]
                        [:gateway-gate/env ["--env-host"]]
                        [:gateway-gate/secret-in-argv ["--label" (str "x=" (subs value 10 18))]]
                        [:gateway-gate/secret-in-argv ["--label" (str "x=" (subs token 30 38))]]]]
    (is (contains? (rules (before-image extra)) rule) (pr-str extra)))
  (is (contains? (rules (before-image ["-v" "/var/run/docker.sock:/s"])) :std/runtime-no-host-docker-socket)))

(deftest ^{:stratum 2} test-a-missing-hardening-flag-or-pin-refuses
  (doseq [[rule drop] [[:gateway-gate/hardening "--cap-drop=ALL"]
                       [:gateway-gate/hardening "--read-only"]
                       [:gateway-gate/mounts "--read-only-tmpfs=false"]
                       [:gateway-gate/env "--http-proxy=false"]
                       [:gateway-gate/image "--pull=never"]]]
    (is (contains? (rules (vec (remove #{drop} argv))) rule) drop))
  (doseq [flag ["--memory" "--cpus" "--pids-limit"]]
    (let [i (.indexOf ^java.util.List argv flag)]
      (is (contains? (rules (vec (concat (subvec argv 0 i) (subvec argv (+ i 2))))) :gateway-gate/hardening)
          (str "no " flag))))
  (is (contains? (rules (mapv #(if (= "1000:1000" %) "0:0" %) argv)) :gateway-gate/hardening) "root")
  (testing "given the program directory as a `--mount` in place of `-v` → refused"
    (is (contains? (rules (mapv #(if (= "-v" %) "--mount" %) argv)) :gateway-gate/mounts)))
  (is (contains? (rules (mapv #(if (= "--read-only" %) "--read-only=false" %) argv)) :gateway-gate/hardening)
      "a disabled read-only root")
  (doseq [[rule flag] [[:gateway-gate/mounts "--read-only-tmpfs=false"] [:gateway-gate/env "--http-proxy=false"]]]
    (testing (str flag " displaced into a label's value or the command")
      (let [without (vec (remove #{flag} argv))
            i       (.indexOf ^java.util.List without image)]
        (is (contains? (rules (vec (concat (subvec without 0 i) ["--label" flag] (subvec without i)))) rule))
        (is (contains? (rules (conj without flag)) rule)))
      (testing "and given apart from its value"
        (let [i (.indexOf ^java.util.List argv flag)
              r (rules (vec (concat (subvec argv 0 i) (str/split flag #"=") (subvec argv (inc i)))))]
          (is (contains? r rule))
          (is (contains? r :gateway-gate/image))))))
  (is (contains? (rules (mapv #(if (= image %) "docker.io/miniforge/task-gateway:latest" %) argv))
                 :gateway-gate/image)
      "an image by name"))

(deftest ^{:stratum 2} test-the-mounts-rule-takes-the-runtimes-mask-only
  (let [mask "/run/secrets:ro,nosuid,nodev,noexec,size=1k"
        i    (.indexOf ^java.util.List argv mask)
        bare (vec (concat (subvec argv 0 (dec i)) (subvec argv (inc i))))]
    (testing "given Podman's argv without its mask → refused"
      (is (contains? (rules bare) :gateway-gate/mounts)))
    (testing "given the mask made writable → refused"
      (is (contains? (rules (assoc argv i "/run/secrets:rw,size=1k")) :gateway-gate/mounts)))
    (testing "given Docker, which declares no mask → its argv passes the mounts rule, and the mask added is refused"
      (let [docker (descriptor/make-descriptor {:runtime-kind :docker})
            dargv  (gateway/sidecar-run-args docker image "c-gateway" ["c-net"] "attempt-1" "/h/gw")
            j      (.indexOf ^java.util.List dargv image)]
        (is (not (contains? (rules docker dargv expect) :gateway-gate/mounts)))
        (is (contains? (rules docker (vec (concat (subvec dargv 0 j) ["--tmpfs" mask] (subvec dargv j))) expect)
                       :gateway-gate/mounts))))))

(deftest ^{:stratum 2} test-a-refusal-names-rules-and-no-secret
  (let [r (gate/check-sidecar podman (before-image ["--privileged" "-e" (str "K=" value)]) expect)]
    (is (= :security-policy-violation (get-in r [:error :code])))
    (is (= #{:gateway-gate/privilege :gateway-gate/env :gateway-gate/secret-in-argv}
           (set (get-in r [:error :data :security/rules]))))
    (is (str/includes? (get-in r [:error :message]) "gateway-gate/privilege"))
    (is (not (str/includes? (pr-str r) (subs value 10 18))))
    (is (not (str/includes? (pr-str r) (subs token 0 8))))))

(deftest ^{:stratum 2} test-the-capsule-gate-runs-on-the-sidecar
  (testing "a host path other than the program directory is under review, which refuses"
    (is (contains? (rules podman argv (assoc expect :program-dir "/h/other")) :std/runtime-restrict-host-mounts)))
  (testing "a runtime without :rootless gets a warning, which refuses"
    (is (contains? (rules (update podman :runtime/capabilities disj :rootless) argv expect)
                   :std/runtime-require-rootless))))
