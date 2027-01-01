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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.gateway-image
  "The model gateway sidecar's image (N11-delta-2 §8.3). The executor runs
   the sidecar only from an image id its own build of the bundled
   Dockerfile wrote, never from an image found by name: a registry image,
   or one pulled, can carry the same name. The first gateway acquisition
   of the process builds the image with the runtime's `--iidfile` option
   and keeps the id, keyed by the runtime kind, its executable and the
   sha256 of the context, the Dockerfile alone. A later acquisition reuses
   it once `image inspect` finds it in the store the runtime reaches then;
   the runtime's layer cache makes a repeat build fast, and no id outlives
   the process.

   The git helper's image is built and kept the same way under its own
   image key (the image-key arities of `build!` and `ensure-image!`), so
   this namespace now covers two images; its name stays until the
   gateway's open changes land. The gateway's calls name no key and keep
   their codes and messages."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.descriptor :as descriptor]
   [ai.miniforge.dag-executor.protocols.impl.runtime.images :as images]
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.acquisition
    :refer [attach-outcome! cleaning-up-on-throw mark-cleanup-throw!]]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.process
    :refer [default-exec-timeout-ms run-runtime-timed]]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.session-files :as session-files]
   [ai.miniforge.dag-executor.result :as result]
   [ai.miniforge.resource-cleanup.interface :as cleanup]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [slingshot.slingshot :refer [try+]])
  (:import
   (java.io ByteArrayOutputStream File)
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute)
   (java.security MessageDigest)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} built-ids
  "{[image-key runtime-kind executable context-sha256] {:image id}} for the builds
   this process made. Each build stores a new map, so a caller can tell an
   entry another build stored from the one it found missing, even when the
   two ids are equal."
  (atom {}))

(def ^{:stratum 0} builds
  "{key future} of the gateway image builds running now, one per key: an
   acquisition that finds one waits on it rather than start another."
  (atom {}))

(defn- ^{:stratum 0} unless-interrupted
  "`r`, a runtime command's result, unless the thread's interrupt flag is
   set. A command an interrupt ended returns exit 130 with the flag set
   again, which must read neither as the command's own failure nor as an
   image's absence: then this throws an InterruptedException, the flag
   still set, so the interrupt propagates (`cleanup/fatal-cause`)."
  [r]
  (if (.isInterrupted (Thread/currentThread))
    (throw (InterruptedException. (messages/t :gateway/image-interrupted)))
    r))

(defn ^{:stratum 0} sha256-hex
  "The lowercase hex sha256 of `b`."
  [^bytes b]
  (apply str (map #(format "%02x" (bit-and % 0xff))
                  (.digest (MessageDigest/getInstance "SHA-256") b))))

(defn ^{:stratum 0} image-id
  "The `sha256:<64 hex>` id in iidfile text `s`, or nil. Podman 5.8.3
   writes the prefixed form; a bare id is prefixed."
  [s]
  (let [s (str/lower-case (str/trim (str s)))]
    (cond
      (re-matches #"sha256:[a-f0-9]{64}" s) s
      (re-matches #"[a-f0-9]{64}" s)        (str "sha256:" s))))

(defn- ^{:stratum 0} resource-bytes
  "The bytes of classpath resource `path`, or nil when it is missing."
  [path]
  (when-let [r (some-> path io/resource)]
    (with-open [in (io/input-stream r)]
      (let [out (ByteArrayOutputStream.)]
        (io/copy in out)
        (.toByteArray out)))))

(defn- ^{:stratum 0} failed
  [reason]
  (result/err :egress/gateway-image-failed
              (messages/t :gateway/image-failed {:reason reason})
              {:reason reason}))

(defn- ^{:stratum 0} still-building
  [image-key wait-ms]
  (let [params {:image (images/image image-key) :ms wait-ms}]
    (result/err :egress/gateway-image-building (messages/t :gateway/image-building params) params)))

(def ^{:stratum 0} not-in-store-code
  "The `:reason-code` in the data of the failure `ensure-image!` gives for a
   build whose id the store the runtime reaches now does not hold."
  ::image-not-in-store)

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} not-in-store?
  "True when `r`, an `ensure-image!` failure, is the one for a build whose
   id the store the runtime reaches now does not hold, by its
   `:reason-code`, not its message."
  [r]
  (= not-in-store-code (get-in r [:error :data :reason-code])))

(defn ^{:stratum 1} present?
  "True when the store the runtime reaches now holds image `id`. A kept id
   can be gone: the image removed (`rmi`, a prune), or the runtime pointed
   at another store, which the descriptor does not name. An interrupted
   `image inspect` throws (`unless-interrupted`)."
  [descriptor id]
  (zero? (:exit (unless-interrupted (run-runtime-timed default-exec-timeout-ms descriptor "image" "inspect" id)))))

(defn ^{:stratum 1} build!
  "Builds `dockerfile` (its bytes) with `descriptor`'s runtime, for at most
   `timeout-ms`, from a new directory holding only that file as the
   context, tagged as `image-key`'s image (the gateway's when not given),
   and returns the id the runtime wrote to its `--iidfile`, or a failure.
   Then it removes the
   directory. A build an interrupt ended throws (`unless-interrupted`) and
   is no build failure. A throw before that removes it and propagates
   (`cleaning-up-on-throw`), the removal's throw marked as a cleanup's. A
   removal that fails after the build returned keeps the build's result,
   with the removal's message under `:cleanup`; an Error or interrupt from
   it propagates, marked as a cleanup's (`mark-cleanup-throw!`), with a
   failed build's result attached (`attach-outcome!`)."
  ([descriptor dockerfile timeout-ms] (build! descriptor :gateway dockerfile timeout-ms))
  ([descriptor image-key dockerfile timeout-ms]
   (let [dir     (.toFile (Files/createTempDirectory "miniforge-gateway-image-" (make-array FileAttribute 0)))
         ctx     (io/file dir "context")
         iid     (io/file dir "iid")
         built   (cleaning-up-on-throw
                  (partial session-files/delete-tree! dir)
                  (fn []
                    (.mkdir ctx)
                    (io/copy dockerfile (io/file ctx "Dockerfile"))
                    (let [r  (unless-interrupted
                              (run-runtime-timed timeout-ms descriptor "build"
                                                 "--iidfile" (str iid)
                                                 "-t" (images/image image-key)
                                                 "-f" (str (io/file ctx "Dockerfile"))
                                                 (str ctx)))
                          id (when (and (zero? (:exit r)) (.exists ^File iid)) (image-id (slurp iid)))]
                      (cond
                        (not (zero? (:exit r))) (failed (str/trim (str (:err r))))
                        (nil? id)               (failed (messages/t :gateway/image-no-id))
                        :else                   (result/ok {:image id})))))
         removal (try+
                   (session-files/delete-tree! dir)
                   nil
                   (catch Object _
                     (let [t (:throwable &throw-context)]
                       (if (cleanup/fatal-cause t)
                         (do (mark-cleanup-throw! t)
                             (when-not (result/ok? built) (attach-outcome! t built))
                             (cleanup/propagate! t))
                         (or (ex-message t) (.getName (class t)))))))]
     (cond
       (nil? removal)       built
       (result/ok? built)   (assoc-in built [:data :cleanup] removal)
       :else                (assoc-in built [:error :data :cleanup] removal)))))

(defn ^{:stratum 1} claim!
  "The future of key `k`'s build: the one running, or a new one of `build`
   (no arguments, a build result) when none runs and `k`'s entry is still
   `kept`, the entry the caller found missing from the store, which is
   dropped. `::changed` when another build stored an entry after the
   caller's lookup, so the caller checks that one instead. All under one
   lock, so a key has one build at a time; the build stores its entry and
   leaves `builds` under that lock too, so neither can come between a
   claim's check and its start. Only a successful build is kept. A build that throws is `:egress/gateway-image-failed`; an Error or
   an interrupt in the cause chain (`cleanup/fatal-cause`) propagates, out
   of the deref that waits on it."
  [k kept build]
  (locking builds
    (cond
      (get @builds k)                            (get @builds k)
      (not (identical? kept (get @built-ids k))) ::changed
      :else
      (do
        (swap! built-ids dissoc k)
        (let [f (future
                  (let [r (volatile! nil)]
                    (try+
                      (vreset! r (build))
                      (catch Object _
                        (let [t (:throwable &throw-context)]
                          (if (cleanup/fatal-cause t)
                            (cleanup/propagate! t)
                            (vreset! r (failed (or (ex-message t) (.getName (class t))))))))
                      (finally
                        (locking builds
                          (when (result/ok? @r) (swap! built-ids assoc k {:image (get-in @r [:data :image])}))
                          (swap! builds dissoc k))))))]
          (swap! builds assoc k f)
          f)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} ensure-image!
  "Ok `{:image id :built? b}`: the id of the gateway image `descriptor`'s
   runtime built from the bundled Dockerfile. A kept id is reused once
   `present?` confirms it; otherwise it is built again through `claim!`,
   which joins a build already running. An acquisition waits on the build
   at most `wait-ms`: past that it fails with
   `:egress/gateway-image-building`, and the build goes on, keeping its id
   for a later acquisition. A build it starts runs at most `build-ms`, the
   resolved gateway's `:build-timeout-ms` (§5.8.1). One image serves every
   backend, so a build already running keeps the ceiling it started with.
   A failed build is refused and not kept, so the
   next acquisition builds again. A build's id is returned only when
   `present?` finds it in the store the runtime reaches now, since the
   runtime can reach another store than the one the build ran in, as the
   cached id is; otherwise the acquisition is refused, and the next one
   finds the kept id missing and builds again. With `image-key`, the same
   for that key's image and Dockerfile, its ids kept apart from the
   gateway's; without one, the gateway's."
  ([descriptor wait-ms build-ms] (ensure-image! descriptor :gateway wait-ms build-ms))
  ([descriptor image-key wait-ms build-ms]
   (let [dockerfile (resource-bytes (images/dockerfile image-key))
         k          [image-key (descriptor/kind descriptor) (descriptor/executable descriptor)
                     (some-> dockerfile sha256-hex)]]
     (loop []
       (let [kept    (get @built-ids k)
             hit?    (boolean (and dockerfile kept (present? descriptor (:image kept))))
             running (when (and dockerfile (not hit?)) (claim! k kept (partial build! descriptor image-key dockerfile build-ms)))
             r       (when (future? running) (deref running wait-ms ::building))]
         (cond
           (nil? dockerfile)     (failed (messages/t :gateway/image-no-dockerfile {:path (images/dockerfile image-key)}))
           hit?                  (result/ok {:image (:image kept) :built? false})
           (= ::changed running) (recur)
           (= ::building r)      (still-building image-key wait-ms)
           (not (result/ok? r))  r

           (present? descriptor (get-in r [:data :image]))
           (assoc-in r [:data :built?] true)

           :else (assoc-in (failed (messages/t :gateway/image-not-in-store))
                           [:error :data :reason-code] not-in-store-code)))))))
