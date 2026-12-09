;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.retained-peer-fixtures
  "Pause the real host handshake only after the real sibling has initialized and excluded."
  (:require [ai.miniforge.file-durability.boundary.descriptor-process :as descriptor]
            [ai.miniforge.file-durability.boundary.probe-runtime :as runtime]
            [ai.miniforge.file-durability.boundary.retained-runtime :as retained]
            [ai.miniforge.file-durability.runtime-peer-fixtures :as peer]
            [ai.miniforge.resource-cleanup.interface :as cleanup]
            [clojure.java.io :as io]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} timeout-ms
  "Cold sibling initialization and the native handshake share a finite fixture deadline."
  35000)

(def ^{:stratum 0 :private true} shutdown-ms
  "Confirm the owned test host and registered native descendants are gone."
  5000)

(def ^{:stratum 0} ready-token
  "The sibling has already canonicalized its cwd, published, and observed host exclusion."
  ":peer-excluded")

(def ^{:stratum 0} proceed-token
  "The parent controls when the hot sibling may proceed after pathname substitution."
  "continue")

(def ^{:stratum 0 :private true} launcher
  "Test-only bootstrap retains cwd before starting the installed host runtime."
  "use Fcntl qw(O_RDONLY O_NOFOLLOW); sysopen(my $root, shift @ARGV, O_RDONLY | O_NOFOLLOW) or exit 64; chdir($root) or exit 64; exec @ARGV; exit 64;")

(def ^{:stratum 0 :private true} entrypoints
  "Only the current installed runtime's supported invocation dialect is used."
  {:jvm ["clojure.main" "-m"] :babashka ["-m"]})

(def ^{:stratum 0 :private true} entry
  "This process barrier exists only on the project integration classpath."
  "ai.miniforge.file-durability.retained-peer-host")

(defn- ^{:stratum 0} read-ready [reader] (.readLine ^java.io.BufferedReader reader))

(defn- ^{:stratum 0} cancel-reader! [reader ready]
  (future-cancel ready)
  (.close ^java.io.Closeable reader))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} start! [root]
  (let [{:runtime/keys [kind executable classpath]} (runtime/configuration)
        selected (update (peer/require-peer!) :peer/executable str)
        arguments (into [descriptor/executable "-f" "-e" launcher "--" (str root)
                         executable "-Dsun.nio.fs.chdirAllowed=false" "-cp" classpath]
                        (concat (entrypoints kind) [entry (pr-str selected)]))
        builder (ProcessBuilder. ^java.util.List arguments)]
    (.clear (.environment builder))
    (.putAll (.environment builder) (retained/environment))
    (.start builder)))

(defn- ^{:stratum 1} close! [root child reader ready]
  (cleanup/finish! (partial descriptor/release! root shutdown-ms child)
                   (partial cancel-reader! reader ready)))

(defn ^{:stratum 1} resume! [^Process child]
  (with-open [writer (io/writer (.getOutputStream child))]
    (.write writer (str proceed-token "\n"))
    (.flush writer)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} call! [root operation]
  (let [child (start! root)
        reader (io/reader (.getInputStream ^Process child))
        ready (future-call (partial read-ready reader))]
    (cleanup/finish! (partial operation child ready)
                     (partial close! root child reader ready))))

(comment ready-token)
