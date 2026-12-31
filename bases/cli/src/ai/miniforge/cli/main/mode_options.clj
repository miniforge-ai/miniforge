;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.cli.main.mode-options
  "Check all mode assertions before dispatching run, workflow execute or resume."
  (:require [ai.miniforge.cli.messages :as messages]
            [babashka.cli :as cli]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} assertion [arg keyword-opts?]
  (if keyword-opts?
    (when (#{":m" ":execution-mode"} arg) [arg])
    (when-let [[_ long cluster short] (re-matches #"(?:--?execution-mode(?:=(.*))?|-([qi]*)m=?(.*))" arg)]
      [(when (seq cluster) (str "-" cluster)) (or long (not-empty short))])))

(defn- ^{:stratum 0} reject! [{:keys [error-fn spec]}]
  (error-fn {:type :org.babashka/cli :cause :validate :option :execution-mode
             :msg (messages/t :main/mode-assertion) :spec spec}))

(defn- ^{:stratum 0} replay [entry argv mode]
  (let [parsed (cli/dispatch [(assoc entry :fn identity)] argv)]
    (when (= mode (:execution-mode (:opts parsed))) parsed)))

(defn- ^{:stratum 0} leaf-args [args cmds]
  ;; Root and workflow have no option spec. Let the same parser consume
  ;; their options so a value named "workflow" or "execute" remains a value.
  (loop [pending args [cmd & more] cmds]
    (if cmd
      (let [{:keys [args opts]} (if (= cmd (first pending))
                                  {:args pending}
                                  (cli/parse-args pending))]
        (when (and (= cmd (first args)) (not-any? #(contains? opts %) [:execution-mode :m :no-execution-mode]))
          (recur (next args) more)))
      [(vec (take (- (count args) (count pending)) args)) pending])))

(defn- ^{:stratum 0} long-option? [spec arg]
  ;; 0.8.60 accepts -resume and -from-phase as long options. A parser
  ;; that reads a cluster here must still check the embedded mode.
  (when-let [[_ option] (and arg (re-matches #"-([a-z][a-z-]+)" arg))]
    (let [k (keyword option)]
      (and (not= k :execution-mode) (contains? spec k)
           (not (contains? (:opts (cli/parse-args [arg "value"] {:spec spec})) :execution-mode))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} canonical [args {:keys [cmds spec]}]
  ;; Scalar parsing on the JVM can put a repeated value into the positional
  ;; slot. Give each option an attached value and leave every other token alone.
  (when-let [[prefix tail] (leaf-args args cmds)]
    (loop [[arg value & more :as pending] tail out prefix mode nil style nil]
      (let [style (or style (second (re-find #"^([-:])" (or arg ""))))
            keyword-opts? (= ":" style)
            long? (and (not keyword-opts?) (long-option? spec arg))
            flag (when (and arg (not long?)) (assertion arg keyword-opts?))]
        (cond
          (nil? arg) [out mode]
          (and (not keyword-opts?) (= "--" arg)) [(into out pending) mode]
          (contains? #{"--no-execution-mode" "-no-execution-mode" ":no-execution-mode"} arg) nil
          ;; A loose short-option cluster can hide -m behind an untyped flag.
          ;; Only replay known boolean prefixes. The typed -b consumes its suffix.
          (and (nil? flag) (not long?) (not keyword-opts?) (re-matches #"-(?!-)[^=bm]*m.*" arg)) nil
          (nil? flag) (recur (next pending) (conj out arg) mode style)
          :else
          (let [[prefix attached] flag
                raw (or attached value)
                claim (some-> raw cli/parse-keyword)
                next-args (if attached (next pending) more)
                result (cond-> out prefix (conj prefix))]
            (when (and (#{:local :governed} claim) (or (nil? mode) (= mode claim)))
              (recur next-args
                     (conj result (if keyword-opts? (str claim) (str "--execution-mode=" (name claim))))
                     claim style))))))))

(defn- ^{:stratum 1} dispatch! [entry parsed [argv mode]]
  (cond
    (nil? argv) (reject! entry)
    (nil? mode) (if (contains? (:opts parsed) :execution-mode) (reject! entry) ((:fn entry) parsed))
    :else (if-let [verified (replay entry argv mode)] ((:fn entry) verified) (reject! entry))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} guard [args {:keys [cmds] :as entry}]
  (if (contains? #{["run"] ["resume"] ["workflow" "execute"]} cmds)
    (assoc entry :fn #(dispatch! entry % (canonical args entry)))
    entry))

(comment ::execution-mode)
