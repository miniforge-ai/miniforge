;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.record-worker-client
  "Test-only protocol driver; the production qualified-root adapter is a separate layer."
  (:require [ai.miniforge.file-durability.boundary.root-identity :as identity]
            [ai.miniforge.file-durability.record-spec :as spec]
            [ai.miniforge.file-durability.record-worker-process :as process]
            [ai.miniforge.file-durability.wire-text :as wire]
            [babashka.fs :as fs]
            [malli.core :as m])
  (:import [java.nio.charset StandardCharsets]
           [java.util.concurrent TimeUnit]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} request! [request ^Process child reader]
  (with-open [output (.getOutputStream child)]
    (.write output (.getBytes ^String (wire/encode request) StandardCharsets/UTF_8)))
  (let [reply (wire/decode (process/read-line! reader))]
    (assert (m/validate spec/Reply reply))
    (assert (.waitFor child process/timeout-ms TimeUnit/MILLISECONDS))
    (assert (nil? (process/read-line! reader)))
    reply))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} exchange! [expected request before ^Process child reader neutral]
  (process/admit! expected child reader)
  (before)
  (let [reply (request! request child reader)
        empty-neutral? (empty? (fs/list-dir neutral))]
    {:worker/reply reply
     :worker/exit (.exitValue child)
     :worker/neutral-empty? empty-neutral?}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} call!
  ([root request] (call! root request (constantly nil)))
  ([root request before]
   (let [expected (identity/read-identity root)]
     (process/call! root expected (partial exchange! expected request before)))))

(comment process/limit-bytes)
