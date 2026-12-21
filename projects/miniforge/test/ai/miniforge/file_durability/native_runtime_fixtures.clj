;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.native-runtime-fixtures
  "One test-only cwd bootstrap for installed runtime barriers, never production entrypoints."
  (:require [ai.miniforge.file-durability.boundary.descriptor-process :as descriptor]
            [ai.miniforge.file-durability.boundary.probe-runtime :as runtime]
            [ai.miniforge.file-durability.boundary.retained-runtime :as retained])
  (:import [java.lang ProcessBuilder$Redirect]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} cwd-launcher
  "Retain cwd before test runtime initialization without adding test entries to the production allowlist."
  "use Fcntl qw(O_RDONLY O_NOFOLLOW); sysopen(my $root, shift @ARGV, O_RDONLY | O_NOFOLLOW) or exit 64; chdir($root) or exit 64; exec @ARGV; exit 64;")

(def ^{:stratum 0 :private true} entrypoints
  "Only the current installed runtime's supported invocation dialect is used."
  {:jvm ["clojure.main" "-m"] :babashka ["-m"]})

(defn ^{:stratum 0} start! [arguments]
  (let [builder (ProcessBuilder. ^java.util.List arguments)]
    (.clear (.environment builder))
    (.putAll (.environment builder) (retained/environment))
    (.redirectError builder ProcessBuilder$Redirect/INHERIT)
    (.start builder)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} arguments [root entry payload]
  (let [{:runtime/keys [kind executable classpath]} (runtime/configuration)
        prefix (get entrypoints kind)]
    (when-not prefix (throw (AssertionError.)))
    (into [descriptor/executable "-f" "-e" cwd-launcher "--" (str root)
           executable "-Dsun.nio.fs.chdirAllowed=false" "-cp" classpath]
          (concat prefix [entry] payload))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} launch! [root entry payload] (start! (arguments root entry payload)))

(comment (get entrypoints :jvm))
