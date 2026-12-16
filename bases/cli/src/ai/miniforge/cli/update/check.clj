;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.cli.update.check
  "The once-a-day update notice. When `mf` runs in a terminal, outside CI
   and without MINIFORGE_NO_UPDATE_CHECK, it asks GitHub for the latest
   release at most once a day, remembers the answer in
   <miniforge-home>/update-check.edn, and prints one line on stderr when a
   newer release exists. Any failure is silent: the notice never gets in
   the way of the command the user ran.

   Layer 0: the cache file, the lookup's timeout, the terminal and env
   Layer 1: the latest version, from the cache or GitHub
   Layer 2: the notice"
  (:require [ai.miniforge.cli.app-config :as app-config]
            [ai.miniforge.cli.messages :as messages]
            [ai.miniforge.cli.update.install :as install]
            [ai.miniforge.cli.update.policy :as policy]
            [babashka.fs :as fs]
            [clojure.edn :as edn]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} lookup-timeout-ms
  "How long a command may wait on GitHub, once a day, before going on."
  1500)

(def ^{:stratum 0} quiet-commands
  "Commands that print no notice: `update` is already updating."
  #{"update"})

(defn ^{:stratum 0} cache-file
  "Where the last check's time and answer are kept."
  []
  (str (app-config/home-dir) "/update-check.edn"))

(defn ^{:stratum 0} read-cache
  "The map in the cache file at `path` (:checked-at, :latest), or nil when
   it is missing or unreadable."
  [path]
  (try
    (when (fs/exists? path)
      (let [cache (edn/read-string (slurp path))]
        (when (map? cache) cache)))
    (catch Exception _ nil)))

(defn ^{:stratum 0} write-cache!
  "Write `cache` to `path`, creating its directory. A failure is ignored,
   so the next run checks again."
  [path cache]
  (try
    (some-> (fs/parent path) fs/create-dirs)
    (spit path (pr-str cache))
    (catch Exception _ nil)))

(defn ^{:stratum 0} terminal?
  "True when the user is at a terminal (Babashka has a console only when
   stdin and stdout are both one)."
  []
  (some? (System/console)))

(defn ^{:stratum 0} environment
  "The process environment as a map of name to value."
  []
  (into {} (System/getenv)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} latest-version!
  "The latest release's version: the cached answer while it is under a day
   old, else GitHub's, which is cached with the time `now-ms`. When GitHub
   does not answer, the last known version is kept and the check waits a
   day."
  [path now-ms]
  (let [{:keys [checked-at latest]} (read-cache path)]
    (if (policy/check-due? checked-at now-ms)
      (let [fetched (policy/release-version (install/fetch-latest-release lookup-timeout-ms))
            known   (or fetched latest)]
        (write-cache! path {:checked-at now-ms :latest known})
        known)
      latest)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} notify!
  "Print one line on stderr when a newer release than `current` exists and
   a notice may print for `args`. Never throws."
  [current args]
  (try
    (let [ctx {:env (environment) :tty? (terminal?)}]
      (when (and (not (contains? quiet-commands (first args)))
                 (policy/notice-allowed? ctx))
        (when-let [version (policy/notice-version
                            (assoc ctx
                                   :current current
                                   :latest (latest-version! (cache-file) (System/currentTimeMillis))))]
          (binding [*out* *err*]
            (println (messages/t :update/notice {:binary  (app-config/binary-name)
                                                 :version version
                                                 :current current}))))))
    (catch Exception _ nil)))

(comment
  (latest-version! (cache-file) (System/currentTimeMillis))
  (notify! "2026.12.16.1" ["version"]))
