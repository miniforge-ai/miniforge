;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.registry-image
  "Pushing and pulling the smallest image a registry takes: a manifest
   whose config and one layer are the same blob, an empty JSON object."
  (:require
   [ai.miniforge.hosting-target.registry-http :as http]
   [ai.miniforge.registry-scope.interface :as registry-scope]
   [clojure.java.io :as io]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} image
  "The blob, the manifest that names it by digest, and the manifest's type."
  (delay {:blob (.getBytes "{}" "UTF-8")
          :manifest (.getBytes ^String (slurp (io/resource "config/hosting-target/image/manifest.json")) "UTF-8")
          :manifest-type "application/vnd.oci.image.manifest.v1+json"}))

(defn ^{:stratum 0} upload!
  "Upload `content` to the repository at `uri`. Returns the last answer,
   which is the first when that does not give a place to upload to."
  [credential uri ^bytes content]
  (let [begun (http/send! credential "POST" (str uri "/blobs/uploads/"))]
    (if-let [location (.orElse (.firstValue (.headers begun) "Location") nil)]
      (http/send! credential "PUT" (http/upload-uri uri location (http/digest-of content)) content)
      begun)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} pull
  "Pull the image `push!` pushes from `repository`: what the attempt got.
   The request names the manifest's type. A registry may answer one that
   does not as if it had no such manifest."
  [credential repository]
  (let [{:keys [blob manifest-type]} @image
        uri (http/uri-of repository)
        manifest (http/outcome (http/send! credential "GET" (str uri "/manifests/latest") nil [["Accept" manifest-type]]))]
    (if (= registry-scope/access-granted manifest)
      (http/outcome (http/send! credential "GET" (str uri "/blobs/" (http/digest-of blob))))
      manifest)))

(defn ^{:stratum 1} push-at!
  "Push the image to the repository at `uri`: what the attempt got."
  [credential uri]
  (let [{:keys [blob manifest manifest-type]} @image
        uploaded (http/outcome (upload! credential uri blob))]
    (if (= registry-scope/access-granted uploaded)
      (http/outcome (http/send! credential "PUT" (str uri "/manifests/latest") manifest [["Content-Type" manifest-type]]))
      uploaded)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} push!
  "Push the image to `repository`, which names its host: what the attempt
   got."
  [credential repository]
  (push-at! credential (http/uri-of repository)))

;------------------------------------------------------------------------------ Rich Comment
(comment (push! nil "127.0.0.1:5000/team/app"))
