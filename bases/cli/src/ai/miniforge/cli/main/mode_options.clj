;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.cli.main.mode-options
  "Check all mode assertions before dispatching run or resume."
  (:require [ai.miniforge.cli.messages :as messages]
            [babashka.cli :as cli]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} assertions [args]
  ;; Only needed when the two parsers disagree about the positional.
  (let [spelling #"(?:--execution-mode(?:=(.*))?|:(?:execution-mode|m)|-[qi]*m=?(.*))"
        supplied (fn [[flag value]]
                   (when-let [[_ long short] (re-matches spelling flag)]
                     (or long (not-empty short) value ::missing)))]
    (keep supplied (partition-all 2 1 (take-while #(not= "--" %) args)))))

(defn- ^{:stratum 0} collect-modes [entry args]
  (let [probe (assoc-in (assoc entry :fn identity) [:spec :execution-mode :coerce] [:string])]
    (:opts (cli/dispatch [probe] args))))

(defn- ^{:stratum 0} reject! [{:keys [error-fn spec]}]
  (error-fn {:type :org.babashka/cli :cause :validate :option :execution-mode
             :msg (messages/t :main/mode-assertion) :spec spec}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} verified [args positional {:keys [opts] :as parsed} collected]
  ;; Vector coercion can absorb the positional after a mode. Conversely,
  ;; older scalar parsers can put a repeated mode in a vacant positional.
  ;; Only reconcile the slot if both parses agree on all explicit modes.
  (let [mode (:execution-mode opts)
        values (:execution-mode collected)
        moved? (and (contains? opts positional) (not (contains? collected positional)))
        flags (if moved? (assertions args) values)
        n (count flags)
        extra? (and moved? (= (inc n) (count values)))
        argument (when extra? (or (first (remove #{(first flags)} values)) (first flags)))]
    (when (and (contains? #{:local :governed} mode) (pos? n) (every? #{(name mode)} flags)
               (= (frequencies values)
                  (cond-> {(name mode) n} extra? (update argument (fnil inc 0)))))
      (cond
        extra? (when (or (= argument (get opts positional)) (= [argument] (:args parsed)))
                 (assoc parsed :opts (assoc opts positional argument) :args nil))
        moved? (assoc parsed :opts (dissoc opts positional) :args nil)
        :else parsed))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} guard [args entry]
  (let [checked (fn [{:keys [opts] :as parsed}]
                  (if (contains? opts :execution-mode)
                    (if-let [valid (verified args (first (:args->opts entry)) parsed (collect-modes entry args))]
                      ((:fn entry) valid)
                      (reject! entry))
                    ((:fn entry) parsed)))]
    (if (contains? #{["run"] ["resume"]} (:cmds entry))
      (assoc entry :fn checked)
      entry)))

(comment ::execution-mode)
