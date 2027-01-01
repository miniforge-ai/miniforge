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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.gateway-gate
  "The gate a model gateway sidecar's `run` argv passes before the executor
   creates any network or container (N11-delta-2 §5.8.4). It reads the argv
   the executor will execute, not a description of it, applies the
   capsule's security gate with the program directory as the only
   allowlisted host path, and checks §5.8.4's eight rules. A flag the gate
   does not know is a finding, so a new flag is refused until the gate
   reads it."
  (:require
   [ai.miniforge.dag-executor.plan-security :as plan-security]
   [ai.miniforge.dag-executor.protocols.impl.runtime.descriptor :as descriptor]
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
   [ai.miniforge.dag-executor.protocols.impl.runtime.registry :as registry]
   [ai.miniforge.dag-executor.result :as result]
   [ai.miniforge.response.interface :as response]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} value-flags
  "`run` flags whose value is the next token when no `=` joins it."
  #{"--name" "--label" "--network" "--tmpfs" "-v" "--volume" "--mount" "--user" "-u"
    "--memory" "--cpus" "--pids-limit" "-e" "--env" "--env-file" "-p" "--publish"
    "--security-opt" "--cap-add" "--cap-drop" "--device" "--pull"})

(def ^{:stratum 0} switch-flags
  "`run` flags that take no separate value: Podman's boolean flags. Given
   alone a switch is on; `--flag=false` turns it off. In `--flag false`
   the runtime reads `false` as the image, and so does the gate."
  #{"-d" "--detach" "--read-only" "--privileged" "-P" "--publish-all" "--env-host"
    "--read-only-tmpfs" "--http-proxy"})

(def ^{:stratum 0} limit-flags
  "Each resource-limit flag and its registry default, which §5.8.4 item 6
   requires once in the sidecar's argv."
  [["--memory" :memory] ["--cpus" :cpu] ["--pids-limit" :pids-limit]])

(def ^{:stratum 0} window
  "The length of the secret substrings no argv element may hold, as Test
   Obligation 32 checks."
  8)

(defn- ^{:stratum 0} values
  "The values `parsed` gives any of `names`."
  [parsed names]
  (keep (fn [[f v]] (when (contains? names f) v)) (:flags parsed)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} parse-run-argv
  "`argv` (\"run\" first) as {:flags [[flag value]...] :image :command
   :unknown}. A `--flag=value` token is one pair, its value the text after
   `=`; a value flag takes the next token; a switch has the value true. A
   flag the gate does not read, in either form, goes to :unknown. The
   first token that is not a flag is the image, and the rest is its
   command."
  [argv]
  (loop [[t & more :as ts] (rest argv) flags [] unknown []]
    (let [[f v] (str/split (str t) #"=" 2)]
      (cond
        (empty? ts)                    {:flags flags :image nil :command [] :unknown unknown}
        (not (str/starts-with? t "-")) {:flags flags :image t :command (vec more) :unknown unknown}
        (not (or (value-flags f)
                 (switch-flags f)))    (recur more flags (conj unknown t))
        (some? v)                      (recur more (conj flags [f v]) unknown)
        (value-flags t)                (recur (rest more) (conj flags [t (first more)]) unknown)
        :else                          (recur more (conj flags [t true]) unknown)))))

(defn- ^{:stratum 1} sets-exactly?
  "True when `parsed` gives each flag of `pairs`, a registry vector parsed
   to [[flag value]...], exactly once and with that value, so a token
   displaced into another flag's value or a later override fails."
  [parsed pairs]
  (every? (fn [[f v]] (= [v] (values parsed #{f}))) pairs))

(defn- ^{:stratum 1} holds-part?
  "True when an element of `argv` holds a `window`-length substring of one
   of `secrets`."
  [argv secrets]
  (boolean (some (fn [^String s]
                   (some (fn [i] (let [part (subs s i (+ i window))] (some #(str/includes? % part) argv)))
                         (range (inc (- (count s) window)))))
                 (filter #(>= (count %) window) (map str secrets)))))

(defn- ^{:stratum 1} capsule-rules
  "The rules the capsule's security gate finds in `parsed`'s image and host
   mounts, with `program-dir` the only allowlisted host path. Every
   finding counts, a review or a warning included."
  [descriptor parsed program-dir]
  (let [plan    {:image-digest (:image parsed)
                 :mounts       (mapv (fn [v] {:host-path (first (str/split (str v) #":" 2))})
                                     (values parsed #{"-v" "--volume"}))}
        checked (plan-security/check-plan-security plan descriptor {:host-path-allowlist [program-dir]})]
    (map :security/rule (if (response/anomaly-map? checked)
                          (:security/findings checked)
                          (concat (get-in checked [:output :security/review])
                                  (get-in checked [:output :security/warnings]))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} check-sidecar
  "Ok when the sidecar's `run` `argv` passes §5.8.4's gate: its eight rules
   and the capsule's security gate (`capsule-rules`). `expect` holds the
   sidecar's :image id, its :networks, the :program-dir and its
   :mount-path, the :secret-dir, and the :secrets (token and value). Else
   :security-policy-violation naming each rule that failed, never a value
   or token."
  [descriptor argv {:keys [image networks program-dir mount-path secret-dir secrets]}]
  (let [kind   (descriptor/kind descriptor)
        parsed (parse-run-argv argv)
        exact? (fn [flag-key]
                 (sets-exactly? parsed (:flags (parse-run-argv (cons "run" (registry/flag kind flag-key))))))
        users  (values parsed #{"--user" "-u"})
        uid    (when (= 1 (count users))
                 (some->> (first users) (re-matches #"(\d+)(?::\d+)?") second parse-long))
        limit? (fn [[flag k]]
                 (when-some [d (registry/default kind k)] (= [(str d)] (values parsed #{flag}))))
        rules  (cond-> []
                 (seq (:unknown parsed)) (conj :gateway-gate/unknown-flag)

                 (or (seq (values parsed #{"--privileged" "--cap-add" "--device"}))
                     (seq (remove #{"no-new-privileges"} (values parsed #{"--security-opt"}))))
                 (conj :gateway-gate/privilege)

                 (not (and (= ["ALL"] (values parsed #{"--cap-drop"}))
                           (contains? #{[true] ["true"]} (vec (values parsed #{"--read-only"})))
                           (seq (values parsed #{"--security-opt"}))
                           uid (pos? uid)
                           (every? limit? limit-flags)))
                 (conj :gateway-gate/hardening)

                 ;; `--mount` takes comma-separated fields the gate does not read, so any `--mount` refuses.
                 (not (and (= [(str program-dir ":" mount-path ":ro")] (values parsed #{"-v" "--volume" "--mount"}))
                           (empty? (values parsed #{"--mount"}))
                           (= (into [(str secret-dir ":" (registry/flag kind :private-tmpfs-options))]
                                    (values (parse-run-argv (cons "run" (registry/flag kind :default-mounts-mask)))
                                            #{"--tmpfs"}))
                              (values parsed #{"--tmpfs"}))
                           (exact? :no-runtime-tmpfs)))
                 (conj :gateway-gate/mounts)

                 (not= networks (vec (values parsed #{"--network"})))
                 (conj :gateway-gate/networks)

                 (seq (values parsed #{"-p" "--publish" "-P" "--publish-all"}))
                 (conj :gateway-gate/published-port)

                 (not (and (= image (:image parsed))
                           (re-matches #"sha256:[a-f0-9]{64}" (str image))
                           (= ["never"] (values parsed #{"--pull"}))))
                 (conj :gateway-gate/image)

                 (or (seq (values parsed #{"-e" "--env" "--env-file" "--env-host"}))
                     (not (exact? :no-host-proxy-env)))
                 (conj :gateway-gate/env)

                 (holds-part? argv secrets)
                 (conj :gateway-gate/secret-in-argv)

                 :always (into (capsule-rules descriptor parsed program-dir)))]
    (if (seq rules)
      (result/err :security-policy-violation
                  (messages/t :gateway/gate-refused {:rules (str/join ", " (map #(subs (str %) 1) rules))})
                  {:security/rules rules})
      (result/ok {}))))
