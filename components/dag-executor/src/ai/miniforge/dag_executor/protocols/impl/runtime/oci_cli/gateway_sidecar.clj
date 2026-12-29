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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.gateway-sidecar
  "Runs the model gateway sidecar of a governed acquisition (N11-delta-2
   §5.8.9 steps 1 to 3) from what `gateway` and `gateway-topology` give as
   data: the image id, the program directory, the gate on the sidecar's
   argv, then the networks and the sidecar with the acquisition's
   ownership label, the secret's delivery and the ready line. `release!`
   stops the sidecar, reads the evidence and removes the sidecar, the
   networks and the program directory, each resource only when it holds
   that label. `check-unowned` serves a release with no record: it looks
   for what has the gateway's names and removes nothing.

   No function here prints or returns the token or the value."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.acquisition
    :refer [attach-outcome! attaching-on-throw mark-cleanup-throw! without-interrupt]]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.container :refer [attempt-label]]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.dir-trust :as dir-trust]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.gateway :as gateway]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.gateway-gate :as gateway-gate]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.gateway-image :as gateway-image]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.network :as network]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.process
    :refer [default-release-timeout-ms exit-failure run-runtime-process-timed run-runtime-timed]]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.session-files :as session-files]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.throwables :refer [suppress-where-rethrown!]]
   [ai.miniforge.dag-executor.result :as result]
   [ai.miniforge.resource-cleanup.interface :as cleanup]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [slingshot.slingshot :refer [throw+ try+]])
  (:import
   (java.io File)
   (java.nio.file Files Path)
   (java.nio.file.attribute FileAttribute)
   (java.util.regex Pattern)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ready-timeout-ms
  "How long the gateway has to print its ready line once its secret is
   delivered."
  30000)

(def ^{:stratum 0} ready-poll-ms
  "How often the sidecar's stdout is read for the ready line."
  100)

(def ^{:stratum 0} container-id-pattern
  "A full container id, as `run -d` prints it."
  #"[0-9a-f]{64}")

(defn- ^{:stratum 0} failed
  [code message-key params]
  (result/err code (messages/t message-key params) params))

(defn- ^{:stratum 0} system-now-ns [] (System/nanoTime))

(defn- ^{:stratum 0} system-pause! [ms] (Thread/sleep (long ms)))

(defn ^{:stratum 0} sidecar-out
  "The stdout so far of `container` (a name or an id), read within
   `timeout-ms`, or nil when the runtime cannot read it in that time."
  [descriptor container timeout-ms]
  (let [r (run-runtime-timed timeout-ms descriptor "logs" container)]
    (when (zero? (:exit r)) (:out r))))

(defn ^{:stratum 0} sidecar-state
  "`:running` or `:stopped`, as the runtime reports `container` (a name or
   an id) within `timeout-ms`, else nil: a failed `inspect`, an
   interrupted or timed-out one included, reports neither."
  [descriptor container timeout-ms]
  (let [r (run-runtime-timed timeout-ms descriptor "inspect" "--format" "{{.State.Running}}" container)]
    (when (zero? (:exit r))
      (get {"true" :running "false" :stopped} (str/trim (str (:out r)))))))

(defn ^{:stratum 0} temp-root
  "The directory program directories are made in: java.io.tmpdir."
  []
  (System/getProperty "java.io.tmpdir"))

(defn ^{:stratum 0} program-dir-prefix
  "The name prefix of `attempt`'s program directory, which records its
   owner so that release deletes only a directory of the same attempt."
  [attempt]
  (str "miniforge-gateway-program-" attempt "-"))

(defn ^{:stratum 0} owned-dir?
  "True when `dir`'s name is `prefix` (`program-dir-prefix`'s) followed by
   the digits the JDK adds to a temporary directory's name, and nothing
   else, so an attempt whose id starts another's does not match."
  [dir prefix]
  (some? (re-matches (re-pattern (str (Pattern/quote prefix) "\\d+"))
                     (.getName (io/file dir)))))

(defn ^{:stratum 0} owned-sidecars
  "`{:ids [...]}`: the containers named `sidecar` that carry `attempt`'s
   label, by full id, or nil when the runtime cannot list them. The ids are
   not truncated, since a runtime resolves a short id that is also another
   container's name to that container."
  [descriptor sidecar attempt]
  (let [listed (run-runtime-timed default-release-timeout-ms descriptor "ps" "-a" "-q" "--no-trunc"
                                  "--filter" (str "label=" attempt-label "=" attempt)
                                  "--filter" (str "name=^" sidecar "$"))]
    (when (zero? (:exit listed))
      {:ids (vec (remove str/blank? (str/split-lines (str (:out listed)))))})))

(defn- ^{:stratum 0} names-listed
  "The names the runtime listing `args` gives, one per line or several
   on a line split at commas, that `wanted` holds; nil when the listing
   fails."
  [descriptor wanted args]
  (let [r (apply run-runtime-timed default-release-timeout-ms descriptor args)]
    (when (zero? (:exit r))
      (filterv wanted (mapcat #(str/split (str/trim %) #",") (str/split-lines (str (:out r))))))))

(defn ^{:stratum 0} read-evidence
  "Stops the owned sidecar `id` with a grace from `drain-ms`, then reads
   its stdout: `gateway/evidence`'s entry, else
   `{:evidence/model-gateway-unavailable why}` with no owned sidecar or
   when `logs` fails. The gateway drains on the stop signal. A stop that
   fails, or none, for a record without a drain time, leaves no drained
   line to read, so it gives `:not-drained`; a failed stop adds its own
   failure under `:stop`, so the log tells a stop the runtime could not
   make from a gateway that did not drain.
   The runner drops output past its capture limit and fails, so evidence
   is whole or marked missing, never cut short, and missing evidence never
   reads as a run that made no model calls. `why` holds none of the
   runtime's stderr, which can carry the sidecar's own."
  [descriptor id drain-ms]
  (if-not id
    {:evidence/model-gateway-unavailable {:reason :no-sidecar}}
    (let [grace              (some-> drain-ms gateway/stop-grace-s)
          stop-ms            (some-> grace (* 1000) (+ default-release-timeout-ms))
          stopped            (when grace (run-runtime-timed stop-ms descriptor "stop" "-t" (str grace) id))
          {:keys [exit out]} (run-runtime-timed default-release-timeout-ms descriptor "logs" id)
          entry              (if (zero? exit)
                               (gateway/evidence out)
                               {:evidence/model-gateway-unavailable (exit-failure exit default-release-timeout-ms)})]
      (if (and stopped (not (zero? (:exit stopped))) (:evidence/model-gateway-unavailable entry))
        (assoc-in entry [:evidence/model-gateway-unavailable :stop] (exit-failure (:exit stopped) stop-ms))
        entry))))

(defn ^{:stratum 0} gated-argv
  "Ok `{:argv argv}`: the sidecar's `run` argv once `gateway-gate` passes
   it, else the gate's refusal."
  [descriptor {:keys [attempt topology resolved token]} sidecar id dir]
  (let [argv (gateway/sidecar-run-args descriptor id sidecar (:sidecar-networks topology) attempt dir)
        gate (gateway-gate/check-sidecar descriptor argv
                                         {:image       id
                                          :networks    (:sidecar-networks topology)
                                          :program-dir dir
                                          :mount-path  gateway/mount-path
                                          :secret-dir  gateway/secret-dir
                                          :secrets     [token ((:value resolved))]})]
    (if (result/ok? gate) (result/ok {:argv argv}) gate)))

(defn ^{:stratum 0} with-cleanup
  "`failure` (a start step's) with `released`, the release that followed
   it, under `:cleanup` and in its message when that release failed, and
   the `record` (no secret in it) under `:release-record`, so the caller
   can release it again."
  [failure released record]
  (if (result/ok? released)
    failure
    (-> failure
        (assoc-in [:error :data :cleanup] (:error released))
        (assoc-in [:error :data :release-record] record)
        (update-in [:error :message] str " " (get-in released [:error :message])))))

(defn ^{:stratum 0} carrying-record
  "(f), a removal, whose throw is marked as a cleanup's
   (`mark-cleanup-throw!`) and rethrown carrying `record` (no secret in
   it) under `:release-record` on a suppressed ex-info
   (`suppress-where-rethrown!`), so the caller can release it again."
  [record f]
  (try+ (f)
        (catch Object _
          (mark-cleanup-throw! (:throwable &throw-context))
          (suppress-where-rethrown! (:throwable &throw-context) (ex-info "release record" {:release-record record}))
          (throw+))))

(defn ^{:stratum 0} remove-program-dir!
  "Deletes the program directory `dir`: ok, else
   `:egress/gateway-release-failed` with what failed, returned and not
   thrown, unless it is an Error or an interrupt (`cleanup/fatal-cause`)."
  [dir]
  (try+
    (session-files/delete-tree! dir)
    (result/ok {})
    (catch Object _
      (let [t (:throwable &throw-context)]
        (if (cleanup/fatal-cause t)
          (cleanup/propagate! t)
          (let [params {:dir dir :err (or (ex-message t) (.getName (class t)))}]
            (result/err :egress/gateway-release-failed
                        (messages/t :gateway/program-dir-remove-failed params) params)))))))

(defn ^{:stratum 0} fill-program!
  "Writes each classpath file of `files` under `dir`'s `src/` and `config`
   as `gateway/config-name`, printed whatever the caller's printer
   bindings are, then sets each path's mode before its directory's, so
   `dir` opens to others last, once nothing in it is writable by them.
   Ok `{:dir path}`."
  [^File dir files config]
  (doseq [f files
          :let [out (io/file dir "src" f)]]
    (io/make-parents out)
    (with-open [in (io/input-stream (io/resource f))] (io/copy in out)))
  (spit (io/file dir gateway/config-name)
        (binding [*print-length* nil *print-level* nil *print-dup* false *print-readably* true
                  *print-meta* false *print-namespace-maps* false]
          (pr-str config)))
  (doseq [^File f (reverse (file-seq dir))]
    (session-files/set-mode! (.toPath f) (if (.isDirectory f) "rwxr-xr-x" "rw-r--r--")))
  (result/ok {:dir (str dir)}))

(defn ^{:stratum 0} unsafe-program-dir
  "`:egress/gateway-program-dir-unsafe` for the `status` and `row` that
   `dir-trust/check-root` gives on the temp root `dir`, or that
   `dir-trust/check-made-dir` gives on the program directory `dir`."
  [status row dir]
  (let [row-params           (when row
                               {:path (:path row) :uid (:uid row) :mode (format "%o" (bit-and (:mode row) 07777))})
        [message-key params] (case status
                               :unchecked   [:gateway/program-dir-unchecked {:dir (str dir)}]
                               :no-uid      [:gateway/program-dir-no-uid {:program dir-trust/id-program}]
                               :not-own-dir [:gateway/program-dir-not-own row-params]
                               [:gateway/program-dir-unsafe row-params])]
    (result/err :egress/gateway-program-dir-unsafe (messages/t message-key params) params)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} stage-program!
  "A new directory for the sidecar to mount read-only, filled by
   `fill-program!` with the classpath files of `files`
   (`model-gateway.interface/program-files`) and `config`. Nothing in it
   is secret, and the sidecar's user reads it, so it is readable by all.
   Ok `{:dir path}`, the directory's real path, or
   `:egress/gateway-program-missing` naming the first file not on the
   classpath, before any directory exists. `dir-trust/check-root` first
   checks `temp-root`'s real path and each directory above it; when a user
   other than this one and root can change one of them, the file system
   gives no owner and mode to check, or this process's uid cannot be read,
   the result is `:egress/gateway-program-dir-unsafe` and no directory is
   made. Otherwise the JDK creates the directory owner-only in that real
   path, and before any file is written `dir-trust/check-made-dir` checks
   it without following a link; when it is not a directory that this
   process's user owns and alone can write, it is deleted and the result
   is the same refusal; a delete that fails (`remove-program-dir!`) is
   under its `:cleanup`, and the attempt and directory under its
   `:release-record` (`with-cleanup`); one that throws carries the refusal
   on its throw (`attaching-on-throw`). A throw while it is checked or
   filled removes it and propagates (`cleanup/after-failure!`); a delete
   that throws carries the attempt and directory under `:release-record`
   on its own throw (`carrying-record`). The
   directory's name starts with `program-dir-prefix` of `attempt`."
  [files config attempt]
  (if-let [missing (first (remove io/resource files))]
    (failed :egress/gateway-program-missing :gateway/program-missing {:file missing})
    (let [root (dir-trust/check-root (.toPath (io/file (temp-root))))]
      (if-not (= :trusted (:status root))
        (unsafe-program-dir (:status root) (:row root) (temp-root))
        (let [made    (Files/createTempDirectory ^Path (:real root) (program-dir-prefix attempt)
                                                 (make-array FileAttribute 0))
              remove! (partial session-files/delete-tree! (str made))]
          (try+
            (let [{:keys [status row]} (dir-trust/check-made-dir made (:uid root))]
              (if (= :trusted status)
                (fill-program! (.toFile made) files config)
                (let [refusal (unsafe-program-dir status row made)]
                  (with-cleanup refusal
                    (attaching-on-throw refusal #(remove-program-dir! (str made)))
                    {:attempt attempt :program-dir (str made)}))))
            (catch Object _
              (cleanup/after-failure! (:throwable &throw-context)
                                      #(carrying-record {:attempt attempt :program-dir (str made)} remove!)))))))))

(defn ^{:stratum 1} run-step
  "Runs runtime `args` for step `message-key` of the sidecar's start: ok,
   or `:egress/gateway-start-failed` with the runtime's stderr, which names
   no secret (the argv holds none)."
  [descriptor message-key params args & {:keys [stdin-bytes]}]
  (let [r (run-runtime-process-timed default-release-timeout-ms descriptor args :stdin-bytes stdin-bytes)]
    (if (zero? (:exit r))
      (result/ok {})
      (failed :egress/gateway-start-failed message-key (assoc params :err (str/trim (str (:err r))))))))

(defn ^{:stratum 1} run-sidecar!
  "Runs the sidecar's `run` argv: ok `{:sidecar/id id}`, the full container id the
   runtime printed, else `:egress/gateway-start-failed`, with the runtime's
   stderr, or saying it printed no full id. The delivery and the ready wait
   name the container by this id."
  [descriptor sidecar argv]
  (let [r  (run-runtime-process-timed default-release-timeout-ms descriptor argv)
        id (str/trim (str (:out r)))]
    (cond
      (not (zero? (:exit r)))
      (failed :egress/gateway-start-failed :gateway/run-failed {:sidecar sidecar :err (str/trim (str (:err r)))})

      (re-matches container-id-pattern id) (result/ok {:sidecar/id id})

      :else (failed :egress/gateway-start-failed :gateway/run-no-id {:sidecar sidecar}))))

(def ^{:stratum 1} system-clock
  "The JVM's nanosecond clock and a sleep, the time `await-ready!` reads."
  {:clock/now-ns system-now-ns
   :clock/pause! system-pause!})

(defn ^{:stratum 1} await-ready!
  "Ok once the stdout of the sidecar's container `id` holds the gateway's
   ready line and the runtime, asked after that read, reports that
   container running, else
   `:egress/gateway-start-failed` at once when it reports the sidecar
   stopped, ready line or not, or once `timeout-ms` has passed on `clock`
   (`system-clock`'s keys). A failed state read accepts nothing and the
   wait goes on. Each read of the logs or the state is bounded by the time
   left, so the wait ends within `timeout-ms` and counts no read that
   ended after it. A failure names the sidecar, `sidecar`."
  [descriptor sidecar id timeout-ms {:clock/keys [now-ns pause!]}]
  (let [deadline (+ (now-ns) (* timeout-ms 1000000))
        left     #(quot (- deadline (now-ns)) 1000000)
        within   (fn [read] (let [ms (left)] (when (pos? ms) (read descriptor id ms))))]
    (loop []
      (let [out   (within sidecar-out)
            state (within sidecar-state)]
        (cond
          (not (pos? (left)))
          (failed :egress/gateway-start-failed :gateway/not-ready {:sidecar sidecar :ms timeout-ms})

          (= :stopped state)
          (failed :egress/gateway-start-failed :gateway/exited {:sidecar sidecar})

          (and (= :running state) (gateway/ready? out)) (result/ok {})

          :else
          (do (pause! (max 1 (min ready-poll-ms (left)))) (recur)))))))

(defn ^{:stratum 1} check-unowned
  "For a release that has no record of the gateway beside `capsule`, and
   so removes nothing of it (§5.8.9): nil when no container and no network
   is named one of `names`, else `:egress/gateway-unowned` with those it
   found under :containers and :networks, for the operator to remove. Each
   listing is whole and each name matched exactly, since a runtime's name
   filter can match part of a name. `:egress/gateway-release-failed` when
   the runtime cannot list either."
  [descriptor capsule names]
  (let [wanted     (set names)
        containers (names-listed descriptor wanted ["ps" "-a" "--format" "{{.Names}}"])
        networks   (names-listed descriptor wanted ["network" "ls" "--format" "{{.Name}}"])
        found      (concat containers networks)]
    (cond
      (or (nil? containers) (nil? networks))
      (failed :egress/gateway-release-failed :gateway/unowned-unlisted {:capsule capsule})

      (seq found)
      (result/err :egress/gateway-unowned
                  (messages/t :gateway/unowned {:capsule capsule :resources (str/join ", " found)})
                  {:capsule capsule :containers containers :networks networks})

      :else nil)))

(defn ^{:stratum 1} release!
  "Releases what `record` (`start!`'s) names, in §2.3's order after the
   capsule: finds the sidecar by its name and the record's ownership label
   together, stops it, reads the gateway's evidence lines from it and
   removes it, by id (§5.8.9), then removes each network that carries the
   label, then the program directory when its name records the same
   attempt. A record with no sidecar, a program directory's alone, lists
   no container. Another acquisition's
   resources stay, and its evidence is not read. Every step runs even when
   one before it fails, a failed read of the evidence included. It runs
   out of reach of an interrupt (`without-interrupt`): an interrupted
   runtime command fails and leaves the flag set, and every later one
   would then fail too, leaving the sidecar that holds the credential. A
   pending interrupt, or one that arrives meanwhile, is set again after.
   Ok `{:released? true}` with `read-evidence`'s entry, else the first
   failure: a network still in use (`:egress/network-in-use`), the
   sidecar, or the program directory, whose removal failure is returned,
   not thrown, unless it is an Error or an interrupt. A failure carries
   the same entry in its data: once the sidecar is gone, a second release
   can only find `:no-sidecar`. A directory removal that throws carries
   the result the steps before it gave, that entry included
   (`attaching-on-throw`)."
  [descriptor {:keys [attempt sidecar networks program-dir drain-ms]}]
  (without-interrupt
   (fn []
     (let [owned    (if sidecar (owned-sidecars descriptor sidecar attempt) {:ids []})
           evidence (read-evidence descriptor (first (:ids owned)) drain-ms)
           removed  (and owned
                         (every? #(zero? (:exit (run-runtime-timed default-release-timeout-ms descriptor "rm" "-f" %)))
                                 (:ids owned)))
           nets     (mapv #(network/remove-network! descriptor % attempt) (reverse networks))
           outcome  (fn [dir]
                      (if-let [failure (cond
                                         (some (complement result/ok?) nets) (first (remove result/ok? nets))
                                         (not removed)
                                         (failed :egress/gateway-release-failed :gateway/sidecar-remove-failed
                                                 {:sidecar sidecar})
                                         (not (result/ok? dir)) dir)]
                        (result/map-err failure #(update % :data merge evidence))
                        (result/ok (assoc evidence :released? true))))]
       (outcome (if (and program-dir (owned-dir? program-dir (program-dir-prefix attempt)))
                  (attaching-on-throw (outcome (result/ok {})) #(remove-program-dir! program-dir))
                  (result/ok {})))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} start!
  "Starts the gateway of one acquisition (§5.8.9 steps 1 to 3). `launch`
   holds the :attempt (the ownership id), the capsule's :container-name,
   the :topology (`gateway-topology/topology`'s data), the :resolved
   gateway (`gateway/resolve-gateway`'s data), the run's :token, the
   sidecar's :lifetime-ms (`gateway/lifetime-ms`) for its config, the
   gateway's :program-files, and :image-wait-ms, the longest the image
   build may hold the acquisition (`gateway-image/ensure-image!`); a build
   it starts runs at most the resolved gateway's :build-timeout-ms. The
   image, the program directory and the gate come first, before any
   network or container exists. The secret's delivery and the ready wait
   name the sidecar by the id its `run` printed (`run-sidecar!`).

   Ok: the record `release!` takes, with the :capsule-attach networks the
   capsule joins after `run`. On a failure, what this call created is
   removed and the failure returned, with a failed removal under its
   `:cleanup` and the record under `:release-record`. On a throw, an
   interrupt included, it is removed through `cleanup/after-failure!`, and
   a removal that fails is suppressed with the same data on the throw and on
   the Error or interrupt in its cause chain (`suppress-where-rethrown!`),
   its result attached as an outcome too (`attach-outcome!`). On either
   path a removal that throws carries the record on its own
   throw, which after a throw `after-failure!` rethrows or suppresses;
   after a returned failure that throw carries the failure too
   (`attaching-on-throw`).
   `release!` runs out of reach of an interrupt, so a step the interrupt
   ended, which leaves the flag set, is still removed."
  [descriptor {:keys [attempt container-name topology resolved token lifetime-ms program-files image-wait-ms]
               :as   launch}]
  (let [sidecar (gateway/sidecar-name-for container-name)
        image   (gateway-image/ensure-image! descriptor image-wait-ms (:build-timeout-ms resolved))
        id      (get-in image [:data :image])
        staged  (when id (stage-program! program-files (gateway/gateway-config resolved lifetime-ms) attempt))
        dir     (get-in staged [:data :dir])
        record  {:attempt     attempt
                 :sidecar     sidecar
                 :drain-ms    (gateway/drain-ms resolved)
                 :networks    (mapv :name (:networks topology))
                 :program-dir dir
                 :capsule-attach (:capsule-attach topology)}
        ;; A release that throws carries the record, as a failed one does
        ;; (`with-cleanup`), so the caller can release it again.
        release-keeping-record! (fn [] (carrying-record record #(release! descriptor record)))]
    (cond
      (not (result/ok? image))  image
      (not (result/ok? staged)) staged
      :else
      (let [;; A delete after the gate that fails keeps the directory's
            ;; record, and one that throws carries it, with the gate's
            ;; refusal when it returned one: no network or sidecar exists.
            dir-record {:attempt attempt :program-dir dir}
            gate (try+ (gated-argv descriptor launch sidecar id dir)
                       (catch Object _
                         (cleanup/after-failure! (:throwable &throw-context)
                                                 #(carrying-record dir-record (partial session-files/delete-tree! dir)))))
            argv (get-in gate [:data :argv])]
        (if-not (result/ok? gate)
          (with-cleanup gate (attaching-on-throw gate #(carrying-record dir-record (partial remove-program-dir! dir)))
            dir-record)
          (let [steps   (concat
                         (for [{:keys [name bridge create]} (:networks topology)]
                           (fn [_] (network/create-network! descriptor name bridge attempt create)))
                         [(fn [_] (run-sidecar! descriptor sidecar argv))
                          (fn [container] (run-step descriptor :gateway/delivery-failed {:sidecar sidecar}
                                                    (gateway/deliver-args container)
                                                    :stdin-bytes (gateway/secret-bytes resolved token)))
                          (fn [container] (await-ready! descriptor sidecar container ready-timeout-ms system-clock))])
                ;; Each step gets the :sidecar/id the run step returned, nil before it.
                started (try+
                          (reduce (fn [done step]
                                    (let [r (step (get-in done [:data :sidecar/id]))]
                                      (if (result/ok? r) (result/ok (merge (:data r) (:data done))) (reduced r))))
                                  (result/ok {}) steps)
                          (catch Object _
                            (let [t (:throwable &throw-context)]
                              (cleanup/after-failure!
                               t #(let [released (release-keeping-record!)]
                                    (when-not (result/ok? released)
                                      (suppress-where-rethrown!
                                       t (ex-info (str (get-in released [:error :message]))
                                                  {:cleanup        (:error released)
                                                   :release-record record}))
                                      (attach-outcome! t released)))))))]
            (if (result/ok? started)
              (result/ok record)
              (with-cleanup started (attaching-on-throw started release-keeping-record!) record))))))))
