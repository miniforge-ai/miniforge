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
   the process."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.descriptor :as descriptor]
   [ai.miniforge.dag-executor.protocols.impl.runtime.images :as images]
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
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

(def ^{:stratum 0} build-timeout-ms
  "The longest a gateway image build may run. A first build pulls the JDK
   base image and downloads babashka."
  (* 15 60 1000))

(def ^{:stratum 0} built-ids
  "{[runtime-kind executable context-sha256] image-id} for the builds this
   process made."
  (atom {}))

(def ^{:stratum 0} builds
  "{key future} of the gateway image builds running now, one per key: an
   acquisition that finds one waits on it rather than start another."
  (atom {}))

(defn ^{:stratum 0} present?
  "True when the store the runtime reaches now holds image `id`. A kept id
   can be gone: the image removed (`rmi`, a prune), or the runtime pointed
   at another store, which the descriptor does not name."
  [descriptor id]
  (zero? (:exit (run-runtime-timed default-exec-timeout-ms descriptor "image" "inspect" id))))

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
  [wait-ms]
  (let [params {:image (images/image :gateway) :ms wait-ms}]
    (result/err :egress/gateway-image-building (messages/t :gateway/image-building params) params)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} build!
  "Builds `dockerfile` (its bytes) with `descriptor`'s runtime, from a new
   directory holding only that file as the context, and returns the id the
   runtime wrote to its `--iidfile`, or a failure."
  [descriptor dockerfile]
  (let [dir (.toFile (Files/createTempDirectory "miniforge-gateway-image-" (make-array FileAttribute 0)))
        ctx (io/file dir "context")
        iid (io/file dir "iid")]
    (try
      (.mkdir ctx)
      (io/copy dockerfile (io/file ctx "Dockerfile"))
      (let [r  (run-runtime-timed build-timeout-ms descriptor "build"
                                  "--iidfile" (str iid)
                                  "-t" (images/image :gateway)
                                  "-f" (str (io/file ctx "Dockerfile"))
                                  (str ctx))
            id (when (and (zero? (:exit r)) (.exists ^File iid)) (image-id (slurp iid)))]
        (cond
          (not (zero? (:exit r))) (failed (str/trim (str (:err r))))
          (nil? id)               (failed (messages/t :gateway/image-no-id))
          :else                   (result/ok {:image id})))
      (finally
        (session-files/delete-tree! dir)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} ensure-image!
  "Ok `{:image id :built? b}`: the id of the gateway image `descriptor`'s
   runtime built from the bundled Dockerfile. A kept id is reused once
   `present?` confirms it; otherwise the id is dropped and the image built
   again. The build runs on its own thread, one per key at a time, and an
   acquisition waits on it at most `wait-ms`: past that it fails with
   `:egress/gateway-image-building`, and the build goes on, keeping its id
   for a later acquisition. A failed build, one that throws an exception
   included, is `:egress/gateway-image-failed` and is not kept, so the next
   acquisition builds again. An Error or an interrupt in the cause chain
   (`cleanup/fatal-cause`) propagates, out of the deref that waits on it."
  [descriptor wait-ms]
  (if-let [dockerfile (resource-bytes (images/dockerfile :gateway))]
    (let [k    [(descriptor/kind descriptor) (descriptor/executable descriptor) (sha256-hex dockerfile)]
          kept (get @built-ids k)]
      (if (and kept (present? descriptor kept))
        (result/ok {:image kept :built? false})
        (let [running (locking builds
                        (swap! built-ids #(cond-> % (= kept (get % k)) (dissoc k)))
                        (or (get @builds k)
                            (let [f (future
                                      (try+
                                        (let [r (build! descriptor dockerfile)]
                                          (when (result/ok? r) (swap! built-ids assoc k (get-in r [:data :image])))
                                          r)
                                        (catch Object _
                                          (let [t (:throwable &throw-context)]
                                            (if (cleanup/fatal-cause t)
                                              (cleanup/propagate! t)
                                              (failed (or (ex-message t) (.getName (class t)))))))
                                        (finally (locking builds (swap! builds dissoc k)))))]
                              (swap! builds assoc k f)
                              f)))
              r       (deref running wait-ms ::building)]
          (cond
            (= ::building r) (still-building wait-ms)
            (result/ok? r)   (assoc-in r [:data :built?] true)
            :else            r))))
    (failed (messages/t :gateway/image-no-dockerfile {:path (images/dockerfile :gateway)}))))
