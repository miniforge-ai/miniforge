;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.cli.main.commands.update
  "`mf update`: bring this install up to the latest release. A Homebrew or
   Scoop install runs its package manager. A direct install downloads the
   new jar, checks it against its published sha256 and keeps the old jar,
   which `mf update --rollback` puts back. A source checkout, or a jar
   built locally without a release version, is left to its builder.

   Layer 0: the install this copy runs from, failing, package managers
   Layer 1: updating and rolling back a direct install
   Layer 2: the command"
  (:require [ai.miniforge.cli.app-config :as app-config]
            [ai.miniforge.cli.main.commands.shared :as shared]
            [ai.miniforge.cli.main.display :as display]
            [ai.miniforge.cli.main.version :as version]
            [ai.miniforge.cli.messages :as messages]
            [ai.miniforge.cli.update.assets :as assets]
            [ai.miniforge.cli.update.install :as install]
            [ai.miniforge.cli.update.policy :as policy]
            [clojure.java.io :as io]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} current-install
  "This copy's :version, its :jar (nil from source), how it was installed
   (:method) and the :os it runs on."
  []
  (let [jar (policy/jar-path (io/resource version/resource-name))]
    {:version (:version (version/info))
     :jar     jar
     :method  (policy/install-method jar)
     :os      (System/getProperty "os.name")}))

(defn ^{:stratum 0} fail!
  "Print the message at `message-key` as an error and exit 1."
  [message-key params]
  (display/print-error (messages/t message-key params))
  (shared/exit! 1))

(defn ^{:stratum 0} run-package-manager!
  "Run the package manager's upgrade `command`, exiting with its code when
   it fails."
  [command]
  (println (messages/t :update/running {:command (str/join " " command)}))
  (let [exit (install/run-command! command)]
    (when-not (zero? exit)
      (shared/exit! exit))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} update-direct!
  "Replace a direct install's jar with the latest release's, when newer."
  [{:keys [version jar os]}]
  (let [release (install/fetch-latest-release)
        latest  (policy/release-version release)
        asset   (policy/asset-name os)
        plan    (when asset (assets/download-plan release asset))]
    (cond
      (nil? latest)
      (fail! :update/check-failed {})

      (not (policy/newer? version latest))
      (display/print-success (messages/t :update/up-to-date {:version version}))

      (nil? plan)
      (fail! :update/no-asset {:version latest})

      (= :updated (install/replace-jar! jar plan))
      (display/print-success (messages/t :update/updated
                                         {:from version
                                          :to latest
                                          :binary (app-config/binary-name)}))

      :else
      (fail! :update/checksum-mismatch {:version latest}))))

(defn ^{:stratum 1} rollback-direct!
  "Put back the jar the last update of a direct install replaced."
  [{:keys [jar]}]
  (if (= :rolled-back (install/rollback! jar))
    (display/print-success (messages/t :update/rolled-back {}))
    (fail! :update/no-previous {})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} update-cmd
  "Update this install to the latest release, or with :rollback put back
   the version the last update replaced."
  [{:keys [rollback]}]
  (let [{:keys [method] :as install} (current-install)
        {:keys [action command]}     (policy/upgrade-plan method)]
    (cond
      (= :none action)
      (display/print-info (messages/t :update/source-checkout {}))

      (and (= :direct method) (nil? (policy/parse-version (:version install))))
      (display/print-info (messages/t :update/local-build {:version (:version install)}))

      (and rollback (not= :direct method))
      (fail! :update/rollback-unsupported {})

      rollback
      (rollback-direct! install)

      (= :run-command action)
      (run-package-manager! command)

      :else
      (update-direct! install))))

(comment
  (current-install)
  (update-cmd {}))
