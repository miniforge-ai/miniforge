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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.git-helper
  "The git helper: a container launched next to each capsule that has a
   repository, from its own image (the :git-helper entry of images.edn),
   run by the id this process's build of it wrote (`prepare-image!`).
   It runs as a user other than the capsule's, on a network of its own
   (`network/create-network!`), with no mount, a pid namespace of its own,
   no ipc (no /dev/shm), and a read-only root with no implicit tmpfs, so
   only /tmp is writable, Podman's default /run/secrets mount covered,
   and every proxy variable set empty. It carries the capsule's
   launch-attempt label, as each container of that attempt does, and
   `container/helper-attempt-label`, by which `remove!` removes it and
   any helper container a failed `run` left, but not the capsule.
   Nothing launches it yet: the first change that runs a command in it
   wires it into acquire and release.

   Its settings are `oci-cli.git-helper-settings`. At launch the helper's
   git must be at least `git-version/floors` :bundle-fsck, or the helper
   is removed and `launch!` fails."
  (:require
   [ai.miniforge.dag-executor.plan-security :as plan-security]
   [ai.miniforge.dag-executor.protocols.impl.runtime.descriptor :as descriptor]
   [ai.miniforge.dag-executor.protocols.impl.runtime.images :as images]
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.acquisition :as acquisition]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.container :as container]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.env :as env]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.gateway-image :as gateway-image]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.gateway-sidecar :as gateway-sidecar]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.git-helper-settings :as helper-settings]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.git-version :as git-version]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.image :as image]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.launch :as launch]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.network :as network]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.process :as process]
   [ai.miniforge.dag-executor.protocols.impl.runtime.registry :as registry]
   [ai.miniforge.dag-executor.result :as result]
   [ai.miniforge.resource-cleanup.interface :as cleanup]
   [ai.miniforge.response.interface :as response]
   [clojure.string :as str]
   [slingshot.slingshot :refer [throw+ try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} network-role
  "The role letter in the helper network's bridge name
   (`network/bridge-name-for`). The gateway's network uses another
   (`gateway-topology/topology`), so the two sidecars of one launch
   attempt ask the runtime for different bridges."
  "h")

(def ^{:stratum 0} network-create
  "The registry flag keys of the helper network's options
   (`network/create-network!`): an isolated network."
  [:isolated-network-create])

(defn ^{:stratum 0} helper-for
  "The helper of capsule CAPSULE-NAME in launch attempt ATTEMPT: its
   container's name and its network's (`network/network-name-for`)."
  [capsule-name attempt]
  (let [container-name (str capsule-name "-git")]
    {:container container-name
     :network   (network/network-name-for container-name)
     :attempt   attempt}))

(defn ^{:stratum 0} interrupted
  "An InterruptedException naming HELPER when this thread has an interrupt
   pending, else nil. The flag stays set."
  [helper]
  (when (.isInterrupted (Thread/currentThread))
    (InterruptedException. (messages/t :oci/git-helper-interrupted {:name (:container helper)}))))

(defn ^{:stratum 0} version-refusal
  "nil when VERSION-RESULT, the exec result of the helper's
   `git --version`, exited 0 and names a git at or above the :bundle-fsck
   floor (`git-version/floors`); else an error: :timeout for a check
   stopped at its deadline (:timed-out?), :git-helper/version-check-failed
   for an exec that failed, exited other than 0 or printed no version,
   and :git-helper/git-too-old only for a version read below the floor."
  [version-result]
  (let [floor (:bundle-fsck git-version/floors)
        ;; An exec that failed has no exit code.
        exit  (get-in version-result [:data :exit-code] "none")]
    (cond
      (:timed-out? version-result)
      (result/err :timeout (messages/t :oci/git-helper-version-timeout))

      (or (not= 0 exit) (nil? (git-version/version version-result)))
      (result/err :git-helper/version-check-failed
                  (messages/t :oci/git-helper-version-check-failed
                              {:exit   exit
                               :detail (str/trim (str/join " " [(git-version/version-text version-result)
                                                                (get-in version-result [:data :stderr])
                                                                (get-in version-result [:error :message])]))}))

      (not (git-version/at-least? version-result floor))
      (result/err :git-helper/git-too-old
                  (messages/t :oci/git-helper-git-too-old
                              {:version (git-version/version-text version-result)
                               :floor   (str/join "." floor)})))))

(defn ^{:stratum 0} gate-refusal
  "nil when the capsule security gate (`plan-security/check-plan-security`)
   passes the helper's plan: image DIGEST and COMMAND, with no mount and
   no env. Else the gate's error."
  [descriptor digest command]
  (let [decision (plan-security/check-plan-security
                  {:image-digest digest :command command :mounts [] :env {}}
                  descriptor
                  {:host-path-allowlist #{}
                   :rootless-action     plan-security/default-rootless-action})]
    (when (response/anomaly-map? decision)
      (result/err :security-policy-violation
                  (:anomaly/message decision)
                  {:security/findings (:security/findings decision)}))))

(defn ^{:stratum 0} capped
  "TIMEOUT-MS, or LEFT, the time left before the capsule's deadline, when
   that is less. LEFT nil (no deadline) leaves TIMEOUT-MS."
  [timeout-ms left]
  (cond-> timeout-ms left (min left)))

(defn- ^{:stratum 0} now-ms
  "The epoch millisecond now. A function so a test can stand one in."
  []
  (System/currentTimeMillis))

(defn ^{:stratum 0} removal-problem
  "nil when REMOVAL, the outcome of removing HELPER ({:value result} or
   {:thrown throwable}), is a result with :released? true. Else what did
   not finish: HELPER's container, network and attempt, a message, and
   the removal's result or what it threw."
  [helper {:keys [value thrown]}]
  (when-not (get-in value [:data :released?])
    (cond-> {:container (:container helper)
             :network   (:network helper)
             :attempt   (:attempt helper)
             :message   (messages/t :oci/git-helper-removal-incomplete
                                    {:name (:container helper) :network (:network helper)})}
      thrown       (assoc :thrown (str thrown))
      (nil? thrown) (assoc :result value))))

(defn- ^{:stratum 0} built-image-refusal
  "The helper's failure for `built`, a failed `gateway-image/ensure-image!`
   of the helper's image IMAGE-REF: :timeout when the build was still
   running, which `prepare-image!` names; a build whose id the runtime's
   store does not hold now; else a failed build, with its reason."
  [image-ref built]
  (cond
    (= :egress/gateway-image-building (get-in built [:error :code])) (result/err :timeout (get-in built [:error :message]))

    (gateway-image/not-in-store? built)
    (result/err :git-helper/image-not-in-store (messages/t :oci/git-helper-image-not-in-store {:image image-ref}))

    :else
    (let [reason (get-in built [:error :data :reason] (get-in built [:error :message]))]
      (result/err :git-helper/image-build-failed
                  (messages/t :oci/git-helper-image-build-failed {:image image-ref :reason reason})
                  {:image image-ref :reason reason}))))

(defn ^{:stratum 0} remove!
  "Removes HELPER's container, and any other helper container left of its
   launch attempt, by `container/helper-attempt-label`
   (`container/remove-attempt-containers`), then its network
   (`network/remove-network!`). The capsule of that attempt does not
   carry the label and stays. A container or network that is already
   gone counts as removed. Ok data :released? true only when both are
   gone; a container that is not removed keeps its network."
  [descriptor {:keys [network attempt]}]
  (let [removed (container/remove-attempt-containers descriptor attempt container/helper-attempt-label)]
    (if (get-in removed [:data :released?])
      (network/remove-network! descriptor network attempt)
      removed)))

(defn ^{:stratum 0} run-argv
  "The `run` argv that starts HELPER for runtime KIND from image DIGEST,
   with the capsule's keep-alive for TIME-LIMIT-MS, the time `start!` read
   as left (`launch/keep-alive-command`). It mounts nothing, joins only the
   helper's network, and names no other container's namespace. It asks
   for a pid namespace of its own where the runtime's config could give
   the host's (registry :private-pid), no ipc namespace or /dev/shm
   (`--ipc=none`), and a read-only root with no tmpfs the runtime adds
   (registry :no-implicit-tmpfs), so /tmp is its only writable path, and
   an empty read-only /run/secrets where the runtime would mount one
   there from its mounts.conf (registry :default-mounts-mask). Each
   proxy variable (`env/proxy-env-names`) is set empty, so the runtime
   adds none from its client's config or its own environment."
  [kind settings helper digest time-limit-ms]
  (let [{:keys [uid gid home memory cpus pids-limit]} settings
        [entrypoint & args] (launch/keep-alive-command time-limit-ms)]
    (concat ["run" "-d"
             (registry/flag kind :no-pull)
             "--name" (:container helper)
             "--label" (str container/attempt-label "=" (:attempt helper))
             "--label" (str container/helper-attempt-label "=" (:attempt helper))
             "--network" (:network helper)
             "--ipc=none"
             "--security-opt=no-new-privileges"
             "--cap-drop=ALL"
             "--read-only"]
            (registry/flag kind :private-pid)
            (registry/flag kind :no-implicit-tmpfs)
            (registry/flag kind :default-mounts-mask)
            ["--user" (str uid ":" gid)
             "--tmpfs" (str "/tmp:" (helper-settings/tmpfs-options kind settings))
             "-e" (str "HOME=" home)]
            (mapcat #(vector "-e" (str % "=")) (sort env/proxy-env-names))
            ["--memory" memory
             "--cpus" cpus
             "--pids-limit" (str pids-limit)
             "--entrypoint" entrypoint
             digest]
            args)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} prepare-image!
  "The id of the helper's image, SETTINGS' :image-key, from this
   process's own build of its bundled Dockerfile, never pulled and never
   found by name (`gateway-image/ensure-image!` with the key, the id its
   `--iidfile` wrote, kept while the runtime's store holds it). An inspect
   of that id must find the label the Dockerfile sets,
   `ai.miniforge.sidecar` naming the image key, or the image is refused
   (:git-helper/image-unmarked). A failed build is
   :git-helper/image-build-failed, and an id the store does not hold now
   :git-helper/image-not-in-store. All of this runs within
   :prepare-timeout-ms (`acquisition/with-acquisition-timeout`), which is
   also the build's own bound: past it the step running is interrupted
   and the result is a :timeout failure naming the image. A build still
   running goes on and keeps its id for a later launch. An interrupt of
   this thread while it waits interrupts the step then running in the
   same way and is thrown as InterruptedException with the flag set. Ok
   data: {:digest id}."
  [descriptor {:keys [image-key prepare-timeout-ms]}]
  (let [image-ref (images/image image-key)
        r         (acquisition/with-acquisition-timeout
                    prepare-timeout-ms
                    #(let [built (gateway-image/ensure-image! descriptor image-key prepare-timeout-ms
                                                              prepare-timeout-ms)
                           id    (get-in built [:data :image])
                           {:keys [digest sidecar]} (when id (image/image-identity descriptor id))]
                       (cond
                         (not (result/ok? built))
                         (built-image-refusal image-ref built)

                         (not= id digest)
                         (result/err :git-helper/image-not-local
                                     (messages/t :oci/git-helper-image-not-local {:image image-ref}))

                         (not= (name image-key) sidecar)
                         (result/err :git-helper/image-unmarked
                                     (messages/t :oci/git-helper-image-unmarked
                                                 {:image image-ref :label (name image-key)}))

                         :else (result/ok {:digest id})))
                    (constantly nil))]
    (if (= :timeout (get-in r [:error :code]))
      (result/err :timeout
                  (messages/t :oci/git-helper-prepare-timeout {:image image-ref :ms prepare-timeout-ms})
                  {:timeout-ms prepare-timeout-ms :image image-ref})
      r)))

(defn ^{:stratum 1} start!
  "Reads the time left before DEADLINE-MS, the epoch millisecond the
   capsule must end by (nil for none): with none left the start is a
   :timeout failure, nothing is created and nothing is removed. Else it
   creates HELPER's
   network within `process/default-release-timeout-ms` or that time left,
   whichever is less (a create that bound stops is a :timeout failure),
   then reads the time left again: with none left, a :timeout failure.
   Else it gates the plan whose
   keep-alive stops the helper by then (`gate-refusal`), starts the
   container from that plan (`run-argv`) within :start-timeout-ms or the
   time left, whichever is less (`capped`), a start that bound stops
   being a :timeout failure, and no container starts while an interrupt
   is pending; it reads the time left again, and checks its
   git (`version-refusal`) within :version-timeout-ms or that time left;
   with none left then, a :timeout failure, and the same when a check
   that passed returned after the deadline, as the exec's host grace
   allows (`env-deadline/host-grace-ms`). The git check names the
   container by the full id `run -d` printed, and a run that printed
   none fails as :git-helper/start-failed. The keep-alive is relative,
   as the capsule's is, so the helper can outlive the deadline by the
   time its start took. Ok data: HELPER with :id, that full id. Unless all of these pass
   with no interrupt pending, what was made is removed (`remove!`), once
   and out of reach of an interrupt, and then a failure is returned, a
   throw rethrown, and a pending interrupt (a runtime command answers one
   with exit 130 and sets it again), one that came during the removal
   included, thrown as InterruptedException. A removal that does not
   finish (`removal-problem`) goes in the failure's data as
   :git-helper/removal, or on the throw as a suppressed exception, as a
   removal that throws does (`cleanup/after-failure!`). An Error or
   interrupt is thrown first: an Error the removal throws after a failure
   or a throw that is neither is thrown, with that one suppressed on it,
   and an interrupt the removal throws or wraps after a failure, from the
   thread it ran on, is thrown with this thread's flag set
   (`cleanup/propagate!` of the cause `cleanup/fatal-cause` finds)."
  [descriptor settings helper digest deadline-ms]
  (let [kind    (descriptor/kind descriptor)
        outcome (try+
                  (let [;; The time left before the network is created, which bounds its create.
                        before  (some-> deadline-ms (- (now-ms)))
                        created (if (and before (not (pos? before)))
                                  (result/err :timeout (messages/t :oci/git-helper-deadline-passed
                                                                   {:name (:container helper)})
                                              {:deadline-ms deadline-ms})
                                  (network/create-network! descriptor (:network helper)
                                                           (network/bridge-name-for (:attempt helper) network-role)
                                                           (:attempt helper) network-create
                                                           (capped process/default-release-timeout-ms before)))
                        left    (when (result/ok? created) (some-> deadline-ms (- (now-ms))))
                        passed? (and left (not (pos? left)))
                        refusal (when (and (result/ok? created) (not passed?))
                                  (gate-refusal descriptor digest (launch/keep-alive-command left)))
                        start-ms (capped (:start-timeout-ms settings) left)
                        run     (when (and (result/ok? created) (not passed?) (nil? refusal))
                                  ;; An interrupt already pending starts no container.
                                  (when-let [pending (interrupted helper)] (throw pending))
                                  (apply process/run-runtime-timed start-ms descriptor
                                         (run-argv kind settings helper digest left)))
                        ;; The full container id `run -d` printed.
                        id      (str/trim (str (:out run)))
                        ;; The time left once the container runs, which bounds its git check.
                        after   (when (some-> run :exit zero?) (some-> deadline-ms (- (now-ms))))]
                    {:value (cond
                              (result/err? created) created
                              passed?
                              (result/err :timeout (messages/t :oci/git-helper-deadline-passed {:name (:container helper)})
                                          {:deadline-ms deadline-ms})
                              refusal refusal
                              (:timed-out? run)
                              (result/err :timeout (messages/t :oci/git-helper-start-timeout
                                                               {:name (:container helper) :ms start-ms})
                                          {:timeout-ms start-ms})
                              (not (zero? (:exit run)))
                              (result/err :git-helper/start-failed
                                          (messages/t :oci/git-helper-start-failed
                                                      {:name (:container helper) :err (str/trim (str (:err run)))}))
                              (not (re-matches gateway-sidecar/container-id-pattern id))
                              (result/err :git-helper/start-failed
                                          (messages/t :oci/git-helper-run-no-id {:name (:container helper)}))
                              (and after (not (pos? after)))
                              (result/err :timeout (messages/t :oci/git-helper-deadline-passed-at-check
                                                               {:name (:container helper)})
                                          {:deadline-ms deadline-ms})
                              :else
                              (or (version-refusal
                                   (container/exec-in-container descriptor id ["git" "--version"]
                                                                {:timeout-ms (capped (:version-timeout-ms settings) after)}
                                                                (System/nanoTime)))
                                  ;; The exec's host grace can return a passing check
                                  ;; after the deadline: then the helper is removed.
                                  (when (some-> deadline-ms (- (now-ms)) pos? not)
                                    (result/err :timeout (messages/t :oci/git-helper-deadline-passed-after-check
                                                                     {:name (:container helper)})
                                                {:deadline-ms deadline-ms}))
                                  (result/ok (assoc helper :id id))))
                   ;; No create was attempted, so there is nothing to remove.
                     :unattempted? (and before (not (pos? before)))})
                  (catch Object _ {:thrown (:throwable &throw-context)}))
        thrown  (or (:thrown outcome) (interrupted helper))
        undo!   #(acquisition/without-interrupt (fn [] (remove! descriptor helper)))
        ;; What a removal outcome did not finish, as a throwable to suppress.
        failure (fn [removal problem] (or (:thrown removal) (ex-info (:message problem) problem)))
        ;; A throw that is neither an Error nor an interrupt, with an
        ;; interrupt pending after the removal: thrown as that interrupt.
        masked? (fn [t] (and (nil? (cleanup/fatal-cause t)) (some? (interrupted helper))))]
    (cond
      (and (nil? thrown) (or (result/ok? (:value outcome)) (:unattempted? outcome)))
      (:value outcome)

      thrown
      (try+
        (cleanup/after-failure! thrown #(let [removal {:value (undo!)}]
                                          (when-let [problem (removal-problem helper removal)]
                                            (throw (failure removal problem)))))
        ;; The throwable, not slingshot's object: an ex-info anywhere in the
        ;; chain makes the object its data map.
        (catch Object _
          (let [t (:throwable &throw-context)]
            (if (masked? t)
              (cleanup/propagate! (doto ^Throwable (interrupted helper) (.addSuppressed t)))
              (throw+)))))

      :else
      ;; An Error or interrupt the removal throws ends the launch.
      (let [removal (try+ {:value (undo!)}
                          (catch Object _
                            (let [t (:throwable &throw-context)]
                              (if-let [fatal (cleanup/fatal-cause t)] (cleanup/propagate! fatal) {:thrown t}))))
            problem (removal-problem helper removal)]
        (if-let [late (interrupted helper)]
          (cleanup/after-failure! late #(when problem (throw (failure removal problem))))
          (cond-> (:value outcome)
            problem (assoc-in [:error :data :git-helper/removal] problem)))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} launch!
  "Launches the git helper of capsule CAPSULE-NAME in launch attempt
   ATTEMPT, stopping by DEADLINE-MS, the epoch millisecond the capsule
   must end by (nil for none), with PACKAGED settings
   (`helper-settings/settings`). Before anything is created: the
   settings' uid must not be the capsule's, a runtime that passes options
   to make the helper's network isolated must be qualified for them on
   every fact the registry names (`network/check-isolated` on its
   `network/read-runtime-facts`, within `process/default-release-timeout-ms`
   or the time left, whichever is less, a read that bound stops being a
   :timeout failure), the image's id comes from this process's own build,
   never a pull or a name, within :prepare-timeout-ms or the
   time left before DEADLINE-MS, whichever is less (`prepare-image!`).
   A deadline that has passed before the runtime check, or before the
   image's preparation, is a :timeout failure, with nothing more run.
   `start!` then gates the plan with the time left. An interrupt pending after the
   runtime check or the image's preparation, whose runtime commands fail
   when one stops them, is thrown as InterruptedException instead of
   their failure. Ok data: the helper (`helper-for`), with its container's
   full :id."
  [descriptor capsule-name attempt deadline-ms packaged]
  (result/and-then
   (helper-settings/settings packaged)
   (fn [s]
     (let [kind     (descriptor/kind descriptor)
           helper   (helper-for capsule-name attempt)
           settled  (fn [r] (if-let [late (interrupted helper)] (throw late) r))
           ;; :timeout when no time is LEFT before the capsule's deadline.
           passed   (fn [left]
                      (when (and left (not (pos? left)))
                        (result/err :timeout (messages/t :oci/git-helper-deadline-passed {:name (:container helper)})
                                    {:deadline-ms deadline-ms})))]
       (or (when (= (registry/default kind :uid) (:uid s))
             (result/err :git-helper/shared-uid (messages/t :oci/git-helper-shared-uid {:uid (:uid s)})))
           ;; One read of the time left serves both the check and the cap,
           ;; so the runtime check never gets a bound of zero or less, which
           ;; `process/run-runtime-timed` would run unbounded.
           (let [left (some-> deadline-ms (- (now-ms)))]
             (or (passed left)
                 (when (registry/flag kind :isolated-network-create)
                   (let [ms        (capped process/default-release-timeout-ms left)
                         read      (network/read-runtime-facts descriptor ms)
                         qualified (settled (if (:timed-out? read)
                                              (result/err :timeout (messages/t :oci/git-helper-facts-timeout
                                                                               {:name (:container helper) :ms ms})
                                                          {:timeout-ms ms})
                                              (network/check-isolated descriptor (:facts read))))]
                     (when (result/err? qualified) qualified)))))
           (let [left (some-> deadline-ms (- (now-ms)))]
             (or (passed left)
                 (result/and-then
                  (settled (prepare-image! descriptor (update s :prepare-timeout-ms capped left)))
                  (fn [{:keys [digest]}]
                    (start! descriptor s helper digest deadline-ms))))))))))
