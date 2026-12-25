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
   reads the evidence and removes the sidecar, the networks and the
   program directory, each resource only when it holds that label.

   No function here prints or returns the token or the value."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.container :refer [attempt-label]]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.gateway :as gateway]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.gateway-gate :as gateway-gate]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.gateway-image :as gateway-image]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.network :as network]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.process
    :refer [default-release-timeout-ms run-runtime-process-timed run-runtime-timed]]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.session-files :as session-files]
   [ai.miniforge.dag-executor.result :as result]
   [ai.miniforge.resource-cleanup.interface :as cleanup]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [slingshot.slingshot :refer [try+]])
  (:import
   (java.io File)
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ready-timeout-ms
  "How long the gateway has to print its ready line once its secret is
   delivered."
  30000)

(def ^{:stratum 0} ready-poll-ms
  "How often the sidecar's stdout is read for the ready line."
  100)

(defn- ^{:stratum 0} failed
  [code message-key params]
  (result/err code (messages/t message-key params) params))

(defn ^{:stratum 0} sidecar-out
  "The sidecar's stdout so far, or nil when the runtime cannot read it."
  [descriptor sidecar]
  (let [r (run-runtime-timed default-release-timeout-ms descriptor "logs" sidecar)]
    (when (zero? (:exit r)) (:out r))))

(defn ^{:stratum 0} stopped?
  "True when the runtime reports the container named `sidecar` not
   running. A failed `inspect`, an interrupted one included, is not
   taken as stopped."
  [descriptor sidecar]
  (let [r (run-runtime-timed default-release-timeout-ms descriptor "inspect" "--format" "{{.State.Running}}" sidecar)]
    (and (zero? (:exit r)) (= "false" (str/trim (str (:out r)))))))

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
   it, under `:cleanup` and in its message when that release failed."
  [failure released]
  (if (result/ok? released)
    failure
    (-> failure
        (assoc-in [:error :data :cleanup] (:error released))
        (update-in [:error :message] str " " (get-in released [:error :message])))))

(defn ^{:stratum 0} remove-sidecar!
  "Removes the container named `sidecar` when it carries `attempt`'s label,
   by the id that listing gave, so one of that name from another
   acquisition stays. Ok `{:released? b}`."
  [descriptor sidecar attempt]
  (let [listed (run-runtime-timed default-release-timeout-ms descriptor "ps" "-a" "-q"
                                  "--filter" (str "label=" attempt-label "=" attempt)
                                  "--filter" (str "name=^" sidecar "$"))
        ids    (remove str/blank? (str/split-lines (str (:out listed))))]
    (result/ok {:released? (and (zero? (:exit listed))
                                (every? #(zero? (:exit (run-runtime-timed default-release-timeout-ms descriptor
                                                                          "rm" "-f" %)))
                                        ids))})))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} stage-program!
  "A new directory for the sidecar to mount read-only: each classpath file
   of `files` (`model-gateway.interface/program-files`) under `src/`, and
   `config` as `gateway/config-name`. Nothing in it is secret, and the
   sidecar's user reads it, so it is readable by all. Ok `{:dir path}`, or
   `:egress/gateway-program-missing` naming the first file not on the
   classpath, before any directory exists. A throw while the directory is
   filled removes it and propagates (`cleanup/after-failure!`)."
  [files config]
  (if-let [missing (first (remove io/resource files))]
    (failed :egress/gateway-program-missing :gateway/program-missing {:file missing})
    (let [dir (.toFile (Files/createTempDirectory "miniforge-gateway-program-" (make-array FileAttribute 0)))]
      (try+
        (doseq [f files
                :let [out (io/file dir "src" f)]]
          (io/make-parents out)
          (with-open [in (io/input-stream (io/resource f))] (io/copy in out)))
        (spit (io/file dir gateway/config-name) (pr-str config))
        (doseq [^File f (file-seq dir)]
          (session-files/set-mode! (.toPath f) (if (.isDirectory f) "rwxr-xr-x" "rw-r--r--")))
        (result/ok {:dir (str dir)})
        (catch Object _
          (cleanup/after-failure! (:throwable &throw-context) (partial session-files/delete-tree! dir)))))))

(defn ^{:stratum 1} run-step
  "Runs runtime `args` for step `message-key` of the sidecar's start: ok,
   or `:egress/gateway-start-failed` with the runtime's stderr, which names
   no secret (the argv holds none)."
  [descriptor message-key params args & {:keys [stdin-bytes]}]
  (let [r (run-runtime-process-timed default-release-timeout-ms descriptor args :stdin-bytes stdin-bytes)]
    (if (zero? (:exit r))
      (result/ok {})
      (failed :egress/gateway-start-failed message-key (assoc params :err (str/trim (str (:err r))))))))

(defn ^{:stratum 1} await-ready!
  "Ok once the sidecar's stdout holds the gateway's ready line, else
   `:egress/gateway-start-failed` at once when the sidecar has exited, or
   after `timeout-ms`."
  [descriptor sidecar timeout-ms]
  (let [deadline (+ (System/nanoTime) (* timeout-ms 1000000))]
    (loop []
      (cond
        (gateway/ready? (sidecar-out descriptor sidecar)) (result/ok {})
        (stopped? descriptor sidecar)
        (failed :egress/gateway-start-failed :gateway/exited {:sidecar sidecar})
        (< (System/nanoTime) deadline)
        (do (Thread/sleep (max 1 (min ready-poll-ms (quot (- deadline (System/nanoTime)) 1000000)))) (recur))
        :else (failed :egress/gateway-start-failed :gateway/not-ready {:sidecar sidecar :ms timeout-ms})))))

(defn ^{:stratum 1} release!
  "Releases what `record` (`start!`'s) names, in §2.3's order after the
   capsule: reads the gateway's evidence lines, removes the sidecar, then
   each network, each only when it carries the record's ownership label,
   then the program directory. Every step runs even when one before it
   fails. Ok `{:released? true :evidence/model-gateway lines}`, else the
   first failure, a network still in use (`:egress/network-in-use`)
   included."
  [descriptor {:keys [attempt sidecar networks program-dir]}]
  (let [lines   (gateway/evidence (sidecar-out descriptor sidecar))
        removed (remove-sidecar! descriptor sidecar attempt)
        nets    (mapv #(network/remove-network! descriptor % attempt) (reverse networks))]
    (when program-dir (session-files/delete-tree! program-dir))
    (cond
      (some (complement result/ok?) nets) (first (remove result/ok? nets))
      (not (get-in removed [:data :released?]))
      (failed :egress/gateway-release-failed :gateway/sidecar-remove-failed {:sidecar sidecar})
      :else (result/ok {:released? true :evidence/model-gateway lines}))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} start!
  "Starts the gateway of one acquisition (§5.8.9 steps 1 to 3). `launch`
   holds the :attempt (the ownership id), the capsule's :container-name,
   the :topology (`gateway-topology/topology`'s data), the :resolved
   gateway (`gateway/resolve-gateway`'s data), the run's :token, the
   gateway's :program-files, and :image-wait-ms, the longest the image
   build may hold the acquisition (`gateway-image/ensure-image!`). The
   image, the program directory and the gate come first, before any
   network or container exists.

   Ok: the record `release!` takes, with the :capsule-attach networks the
   capsule joins after `run`. On a failure, what this call created is
   removed and the failure returned, with a failed removal under its
   `:cleanup`. On a throw, an interrupt included, it is removed through
   `cleanup/after-failure!` and the throw propagates. Either removal runs
   with a pending interrupt cleared, then restored: a step the interrupt
   ended returns a failure and leaves the flag set, and every runtime
   command would end at once while it is set."
  [descriptor {:keys [attempt container-name topology resolved token program-files image-wait-ms] :as launch}]
  (let [sidecar (gateway/sidecar-name-for container-name)
        image   (gateway-image/ensure-image! descriptor image-wait-ms)
        id      (get-in image [:data :image])
        staged  (when id (stage-program! program-files (gateway/gateway-config resolved)))
        dir     (get-in staged [:data :dir])
        record  {:attempt     attempt
                 :sidecar     sidecar
                 :networks    (mapv :name (:networks topology))
                 :program-dir dir
                 :capsule-attach (:capsule-attach topology)}]
    (cond
      (not (result/ok? image))  image
      (not (result/ok? staged)) staged
      :else
      (let [gate (try+ (gated-argv descriptor launch sidecar id dir)
                       (catch Object _
                         (cleanup/after-failure! (:throwable &throw-context)
                                                 (partial session-files/delete-tree! dir))))
            argv (get-in gate [:data :argv])]
        (if-not (result/ok? gate)
          (do (session-files/delete-tree! dir) gate)
          (let [steps   (concat
                         (for [{:keys [name bridge create]} (:networks topology)]
                           #(network/create-network! descriptor name bridge attempt create))
                         [#(run-step descriptor :gateway/run-failed {:sidecar sidecar} argv)
                          #(run-step descriptor :gateway/delivery-failed {:sidecar sidecar}
                                     (gateway/deliver-args sidecar)
                                     :stdin-bytes (gateway/secret-bytes resolved token))
                          #(await-ready! descriptor sidecar ready-timeout-ms)])
                started (try+
                          (reduce (fn [_ step] (let [r (step)] (if (result/ok? r) r (reduced r)))) nil steps)
                          (catch Object _
                            (cleanup/after-failure! (:throwable &throw-context) (partial release! descriptor record))))]
            (if (result/ok? started)
              (result/ok record)
              (let [released (volatile! nil)]
                (cleanup/finish! (constantly nil) #(vreset! released (release! descriptor record)))
                (with-cleanup started @released)))))))))
