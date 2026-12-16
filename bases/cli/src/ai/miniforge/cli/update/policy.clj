;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.cli.update.policy
  "Pure rules for `mf`'s update check and `mf update`: comparing DateVer
   versions, telling how this copy was installed, which release asset it
   runs, when a check is due and when a notice may print. No I/O here; the
   caller passes in the environment, the clock and the jar's location.

   Layer 0: the check interval, env names, version parsing, jar location,
            install method, asset name, package-manager commands
   Layer 1: release version, version order, check due, notice gate,
            upgrade plan
   Layer 2: the version a notice names"
  (:require [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} check-interval-ms
  "How long a check result stays fresh: one check a day at most."
  (* 24 60 60 1000))

(def ^{:stratum 0} opt-out-env
  "Set to any non-blank value to turn the update check off."
  "MINIFORGE_NO_UPDATE_CHECK")

(def ^{:stratum 0} ci-env
  "Set by CI systems; the check stays quiet there."
  "CI")

(defn ^{:stratum 0} parse-version
  "A DateVer string (`2026.12.16.1`, with or without a leading `v`) as a
   vector of four longs, or nil for anything else (`dev`, nil, junk, or a
   part too large for a long)."
  [s]
  (when (string? s)
    (when-let [[_ & parts] (re-matches #"^v?(\d{4})\.(\d{2})\.(\d{2})\.(\d+)$" (str/trim s))]
      (let [version (mapv parse-long parts)]
        (when (every? some? version) version)))))

(defn ^{:stratum 0} jar-path
  "The decoded path of the jar file a `jar:file:` resource URL points
   into, or nil when the resource is not inside a jar (a source checkout).
   Babashka leaves spaces, `?` and `#` in these URLs unescaped, so they
   are escaped before decoding; existing `%` escapes are kept."
  [resource-url]
  (when-let [[_ file-uri] (some->> resource-url str
                                   (re-matches #"^jar:(file:.+?)!/.*$"))]
    (.getPath (java.net.URI. (str/escape file-uri {\space "%20" \? "%3F" \# "%23"})))))

(defn ^{:stratum 0} env-set?
  "True when `env` (a map of name to value) has a non-blank value for `k`."
  [env k]
  (not (str/blank? (get env k))))

(defn ^{:stratum 0} install-method
  "How the copy at `jar` was installed: :homebrew, :scoop, :direct (a jar
   placed by hand), or :source when it runs from no jar."
  [jar]
  (let [path (some-> jar (str/replace "\\" "/") str/lower-case)]
    (cond
      (nil? path)                                   :source
      (str/includes? path "/cellar/miniforge/")     :homebrew
      (str/includes? path "/scoop/apps/miniforge/") :scoop
      :else                                         :direct)))

(defn ^{:stratum 0} asset-name
  "The release asset a direct install on `os-name` runs, or nil where no
   direct-install asset is built (Windows installs through Scoop)."
  [os-name]
  (let [os (str/lower-case (str os-name))]
    (cond
      (str/starts-with? os "mac")   "miniforge-macos-arm64"
      (str/starts-with? os "linux") "miniforge-linux-x86_64")))

(def ^{:stratum 0} package-commands
  "The package-manager command that upgrades each managed install."
  {:homebrew ["brew" "upgrade" "miniforge"]
   :scoop    ["scoop" "update" "miniforge"]})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} release-version
  "The version a GitHub release map names, without its leading `v`, or nil
   for a draft, a prerelease or a tag that is not DateVer."
  [{:keys [tag_name draft prerelease]}]
  (when (and (not draft) (not prerelease) (parse-version tag_name))
    (str/replace-first (str/trim tag_name) #"^v" "")))

(defn ^{:stratum 1} newer?
  "True when `latest` is a later DateVer than `current`. A copy whose own
   version is not DateVer (`dev`) never counts as behind."
  [current latest]
  (let [c (parse-version current)
        l (parse-version latest)]
    (boolean (and c l (pos? (compare l c))))))

(defn ^{:stratum 1} check-due?
  "True when no check has run yet or the last one is a day old."
  [last-checked-ms now-ms]
  (or (nil? last-checked-ms)
      (>= (- now-ms last-checked-ms) check-interval-ms)))

(defn ^{:stratum 1} notice-allowed?
  "True when a notice may print: output goes to a terminal, the check is
   not turned off, and this is not a CI run."
  [{:keys [env tty?]}]
  (and (boolean tty?)
       (not (env-set? env opt-out-env))
       (not (env-set? env ci-env))))

(defn ^{:stratum 1} upgrade-plan
  "What `mf update` does for an install `method`: run a package manager's
   command, replace the jar itself, or nothing for a source checkout."
  [method]
  (cond
    (contains? package-commands method) {:action :run-command
                                         :command (package-commands method)}
    (= :direct method)                  {:action :replace-jar}
    :else                               {:action :none}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} notice-version
  "The version to name in a notice, or nil when none should print."
  [{:keys [current latest] :as ctx}]
  (when (and (notice-allowed? ctx) (newer? current latest))
    latest))

(comment
  (newer? "2026.12.16.1" "2026.12.16.2")
  (install-method "/opt/homebrew/Cellar/miniforge/2026.12.16.1/libexec/miniforge.jar")
  (notice-version {:current "2026.12.16.1" :latest "2026.12.17.1"
                   :env {} :tty? true}))
