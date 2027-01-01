;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.cli.main.mode-arguments
  "Resolve command boundaries and canonicalize every execution mode assertion."
  (:require [babashka.cli :as cli]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} assertion [arg keyword-opts?]
  (if keyword-opts?
    (when (#{":m" ":execution-mode"} arg) [arg])
    (when-let [[_ long cluster short] (re-matches #"(?:--?execution-mode(?:=(.*))?|-([qi]*)m=?(.*))" arg)]
      [(when (seq cluster) (str "-" cluster)) (or long (not-empty short))])))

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

(defn- ^{:stratum 0} option-style [arg]
  ;; A leading hyphen followed by a digit starts a value in babashka.cli.
  (second (re-find #"^(:|-(?![0-9]))" (or arg ""))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} long-option? [spec arg value]
  ;; 0.8.60 accepts -resume and -from-phase as long options. A parser
  ;; that reads a cluster here must still check the embedded mode.
  (when-let [[_ option] (and arg (re-matches #"-([a-z][a-z-]+)" arg))]
    (let [k (keyword option)]
      ;; The execute alias forwards resume and from-phase to run.
      ;; A missing value or a following option makes the pinned parser split
      ;; a single-hyphen name into short flags instead.
      (and (not= k :execution-mode) (or (#{:resume :from-phase} k) (contains? spec k))
           value (not= "-" (option-style value))
           (not (contains? (:opts (cli/parse-args [arg value] {:spec spec})) :execution-mode))))))

(defn- ^{:stratum 1} keyword-value? [entry tail pending]
  ;; In keyword mode, :m and :execution-mode produce identical options
  ;; as flags. Only a value consumed by another option preserves the spelling.
  (let [before (vec (take (- (count tail) (count pending)) tail))
        opts (select-keys entry [:spec :args->opts])
        read-prefix (fn [token]
                      (:opts (cli/parse-args (conj before token ":local") opts)))]
    (and (seq before) (= ":" (option-style (peek before)))
         (not= (read-prefix ":m") (read-prefix ":execution-mode")))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} canonical
  "Return the replay arguments and agreed mode, or nil for a conflicting or invalid assertion."
  [args {:keys [cmds spec] :as entry}]
  ;; Scalar parsing on the JVM can put a repeated value into the positional
  ;; slot. Give each option an attached value and leave every other token alone.
  (when-let [[prefix tail] (leaf-args args cmds)]
    (loop [[arg value & more :as pending] tail out prefix mode nil style nil]
      (let [style (or style (option-style arg))
            keyword-opts? (= ":" style)
            long? (and (not keyword-opts?) (long-option? spec arg value))
            flag (when (and arg (not long?)) (assertion arg keyword-opts?))]
        (cond
          (nil? arg) [out mode]
          (and (not keyword-opts?) (= "--" arg)) [(into out pending) mode]
          (if keyword-opts?
            (and (= ":no-execution-mode" arg) (not (keyword-value? entry tail pending)))
            (re-matches #"--?no-execution-mode(?:=.*)?" arg)) nil
          ;; A loose short-option cluster can hide -m behind an untyped flag.
          ;; Only replay known boolean prefixes. The typed -b consumes its suffix.
          (and (nil? flag) (not long?) (not keyword-opts?) (re-matches #"-(?![-0-9])[^=bm]*m.*" arg)) nil
          (or (nil? flag) (and keyword-opts? (keyword-value? entry tail pending)))
          (recur (next pending) (conj out arg) mode style)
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

(comment ::mode-arguments)
