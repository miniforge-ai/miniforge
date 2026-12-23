;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.registry-gateway.image-fixture
  "Pushing and pulling an image of one layer through a gateway."
  (:require
   [ai.miniforge.registry-gateway.http-fixture :as http]
   [ai.miniforge.registry-scope.interface :as registry-scope])
  (:import
   [java.net URI]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} image
  "The one layer, the manifest and its type, of the image `push!` pushes."
  {:layer (.getBytes "layer" "UTF-8") :manifest (.getBytes "{}" "UTF-8")
   :manifest-type "application/vnd.oci.image.manifest.v1+json"})

(defn ^{:stratum 0} upload!
  "Upload `content` to `repository`. Returns the last answer, which is the
   first when that does not give a place to upload to."
  [credential repository ^bytes content]
  (let [uri (http/uri-of repository)
        begun (http/send! credential "POST" (str uri "/blobs/uploads/"))]
    (if-let [^String location (.orElse (.firstValue (.headers begun) "Location") nil)]
      (http/send! credential "PUT" (str (.resolve (URI/create uri) location) "&digest=" (http/digest-of content)) content)
      begun)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} pull
  "Pull the image `push!` pushes from `repository`: what the attempt got."
  [credential repository]
  (let [manifest (http/outcome (http/send! credential "GET" (str (http/uri-of repository) "/manifests/latest")))]
    (if (= registry-scope/access-granted manifest)
      (http/outcome (http/send! credential "GET" (str (http/uri-of repository) "/blobs/" (http/digest-of (:layer image)))))
      manifest)))

(defn ^{:stratum 1} push!
  "Push an image of one layer to `repository`: what the attempt got."
  [credential repository]
  (let [uploaded (http/outcome (upload! credential repository (:layer image)))]
    (if (= registry-scope/access-granted uploaded)
      (http/outcome (http/send! credential "PUT" (str (http/uri-of repository) "/manifests/latest") (:manifest image)
                                [["Content-Type" (:manifest-type image)]]))
      uploaded)))
