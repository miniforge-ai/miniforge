;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.registry-image
  "Pushing and pulling the smallest image a registry takes: a manifest
   whose config and one layer are the same blob, an empty JSON object."
  (:require
   [ai.miniforge.hosting-target.registry-http :as http]
   [ai.miniforge.registry-scope.interface :as registry-scope]
   [clojure.java.io :as io]
   [clojure.string :as str])
  (:import
   [java.net.http HttpResponse]
   [java.util Arrays]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} image
  "The blob, the manifest that names it by digest, and the manifest's type."
  (delay {:blob (.getBytes "{}" "UTF-8")
          :manifest (.getBytes ^String (slurp (io/resource "config/hosting-target/image/manifest.json")) "UTF-8")
          :manifest-type "application/vnd.oci.image.manifest.v1+json"}))

(defn- ^{:stratum 0} both
  "What an attempt of two requests got: what each did, when they agree. An
   attempt that got only one of them is neither allowed nor refused."
  [one other]
  (if (= one other) one [one other]))

(defn ^{:stratum 0} upload!
  "Upload `content` to the repository at `uri`. Returns the answer to the
   request for a place to upload to, and the answer from that place, nil
   when the registry gave none. A place at another origin does not get the
   credential."
  [credential uri ^bytes content]
  (let [begin (str uri "/blobs/uploads/")
        begun (http/send! credential "POST" begin)
        location (.orElse (.firstValue (.headers begun) "Location") "")]
    [begun (when (and (= registry-scope/access-granted (http/outcome :upload-begun begun)) (not (str/blank? location)))
             (let [finish (http/upload-uri begin location (http/digest-of content))]
               (http/send! (http/credential-at credential begin finish) "PUT" finish content
                           [["Content-Type" "application/octet-stream"]])))]))

(defn- ^{:stratum 0} uploaded
  "What an upload got, from the answers `upload!` returns. One that began
   and did not end is neither allowed nor refused."
  [[begun finished]]
  (let [started (http/outcome :upload-begun begun)
        ended (some->> finished (http/outcome :created))]
    (if (and (= registry-scope/access-granted started) (not= started ended))
      [started ended]
      started)))

(defn- ^{:stratum 0} pulled
  "What a client that asked for `content` got: `:other-content` when the
   registry allowed it and sent something else."
  [^HttpResponse answer ^bytes content]
  (let [outcome (http/outcome :read answer)]
    (if (and (= registry-scope/access-granted outcome) (not (Arrays/equals content ^bytes (.body answer))))
      :other-content
      outcome)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} pull
  "Pull the image `push!` pushes from `repository`: what the attempt got.
   It asks for the manifest and for the blob, whatever the first gives. The
   request names the manifest's type. A registry may answer one that does
   not as if it had no such manifest."
  [credential repository]
  (let [{:keys [blob manifest manifest-type]} @image
        uri (http/uri-of repository)]
    (both (pulled (http/send! credential "GET" (str uri "/manifests/latest") nil [["Accept" manifest-type]]) manifest)
          (pulled (http/send! credential "GET" (str uri "/blobs/" (http/digest-of blob))) blob))))

(defn ^{:stratum 1} push-at!
  "Push the image to the repository at `uri`: what the attempt got. It
   sends the manifest whatever the blob's upload gives."
  [credential uri]
  (let [{:keys [blob manifest manifest-type]} @image]
    (both (uploaded (upload! credential uri blob))
          (http/outcome :created (http/send! credential "PUT" (str uri "/manifests/latest") manifest
                                             [["Content-Type" manifest-type]])))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} push!
  "Push the image to `repository`, which names its host: what the attempt
   got."
  [credential repository]
  (push-at! credential (http/uri-of repository)))

;------------------------------------------------------------------------------ Rich Comment
(comment (push! nil "127.0.0.1:5000/team/app"))
