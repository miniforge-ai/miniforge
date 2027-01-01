;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.cli.main.mode-options
  "Check all mode assertions before dispatching run, workflow execute or resume."
  (:require [ai.miniforge.cli.main.mode-arguments :as arguments]
            [ai.miniforge.cli.messages :as messages]
            [babashka.cli :as cli]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} reject! [{:keys [error-fn spec]}]
  (error-fn {:type :org.babashka/cli :cause :validate :option :execution-mode
             :msg (messages/t :main/mode-assertion) :spec spec}))

(defn- ^{:stratum 0} replay [entry argv mode]
  (let [parsed (cli/dispatch [(assoc entry :fn identity)] argv)]
    (when (= mode (:execution-mode (:opts parsed))) parsed)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} dispatch! [entry parsed [argv mode]]
  (cond
    (nil? argv) (reject! entry)
    (nil? mode) (if (contains? (:opts parsed) :execution-mode) (reject! entry) ((:fn entry) parsed))
    :else (if-let [verified (replay entry argv mode)] ((:fn entry) verified) (reject! entry))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} guard [args {:keys [cmds] :as entry}]
  (if (contains? #{["run"] ["resume"] ["workflow" "execute"]} cmds)
    (assoc entry :fn #(dispatch! entry % (arguments/canonical args entry)))
    entry))

(comment ::execution-mode)
