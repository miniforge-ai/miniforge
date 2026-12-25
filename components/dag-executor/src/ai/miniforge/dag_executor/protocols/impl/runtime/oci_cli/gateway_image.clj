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
   and keeps the id, keyed by the runtime kind and the sha256 of the
   context, the Dockerfile alone. Later acquisitions reuse it; the
   runtime's layer cache makes a repeat build fast, and no id outlives the
   process."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.descriptor :as descriptor]
   [ai.miniforge.dag-executor.protocols.impl.runtime.images :as images]
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.acquisition :refer [without-interrupt]]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.process :refer [run-runtime-timed]]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.session-files :as session-files]
   [ai.miniforge.dag-executor.result :as result]
   [clojure.java.io :as io]
   [clojure.string :as str])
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
  "{[runtime-kind context-sha256] image-id} for the builds this process
   made."
  (atom {}))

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

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} build!
  "Builds `dockerfile` (its bytes) with `descriptor`'s runtime, from a new
   directory holding only that file as the context, and returns the id the
   runtime wrote to its `--iidfile`, or a failure. The build runs out of
   reach of an interrupt (`without-interrupt`): an acquisition that times
   out leaves it running to its end, so a later acquisition finds its id
   and its layers."
  [descriptor dockerfile]
  (let [dir (.toFile (Files/createTempDirectory "miniforge-gateway-image-" (make-array FileAttribute 0)))
        ctx (io/file dir "context")
        iid (io/file dir "iid")]
    (try
      (.mkdir ctx)
      (io/copy dockerfile (io/file ctx "Dockerfile"))
      (let [r  (without-interrupt
                #(run-runtime-timed build-timeout-ms descriptor "build"
                                    "--iidfile" (str iid)
                                    "-t" (images/image :gateway)
                                    "-f" (str (io/file ctx "Dockerfile"))
                                    (str ctx)))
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
   runtime built from the bundled Dockerfile, building it at the first
   call for this runtime kind and Dockerfile. A failed build is not kept,
   so the next acquisition builds again."
  [descriptor]
  (if-let [dockerfile (resource-bytes (images/dockerfile :gateway))]
    (let [k [(descriptor/kind descriptor) (sha256-hex dockerfile)]]
      (if-let [id (get @built-ids k)]
        (result/ok {:image id :built? false})
        (let [r (build! descriptor dockerfile)]
          (when (result/ok? r) (swap! built-ids assoc k (get-in r [:data :image])))
          (cond-> r (result/ok? r) (assoc-in [:data :built?] true)))))
    (failed (messages/t :gateway/image-no-dockerfile {:path (images/dockerfile :gateway)}))))
