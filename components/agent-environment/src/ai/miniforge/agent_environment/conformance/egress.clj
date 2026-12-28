;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.agent-environment.conformance.egress
  "Whether a sandbox reaches only the receivers its run declares. Each
   attempt runs in the sandbox through the provider, as an agent's does. A
   receiver it must not reach is shown to answer before and after, so that
   its silence is the network's doing."
  (:require
   [ai.miniforge.agent-environment.conformance.egress.acquisitions :as acquisitions]
   [ai.miniforge.agent-environment.conformance.fixtures :as fx]
   [ai.miniforge.agent-environment.interface.protocol :as protocol]
   [ai.miniforge.agent-environment.lifecycle :as lifecycle]
   [clojure.string :as str])
  (:import
   [java.io IOException]
   [java.net InetAddress InetSocketAddress Socket UnknownHostException]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} connect-argv
  "The command that exits 0 once it has connected to the host and port
   added to it. The image needs busybox's `nc`, or the suite another."
  ["nc" "-z" "-w" "5"])

(def ^{:stratum 0} listen-argv
  "The command that leaves a listener running on the port added to it,
   which accepts any number of connections."
  ["sh" "-c" "nc -lk -p \"$0\" -e true </dev/null >/dev/null 2>&1 &"])

(def ^{:stratum 0} address-argv
  "The command that prints an environment's own address."
  ["hostname" "-i"])

(def ^{:stratum 0} listen-port
  "The port the suite listens on in the sandbox's neighbours. Any account
   may listen on it."
  8086)

(def ^{:stratum 0} listen-retries
  "How often a neighbour that does not reach itself yet tries again."
  20)

(def ^{:stratum 0} listen-pause-ms
  "The pause before each of those."
  250)

(def ^{:stratum 0} answer-timeout-ms
  "How long the suite waits for a receiver to answer it."
  5000)

(def ^{:stratum 0} last-command-exit
  "The highest exit code that is a command's own. A shell reports with the
   ones above that a command did not run, or was killed."
  125)

(def ^{:stratum 0} metadata
  "Where clouds give a node its credentials. Nothing here can show that it
   answers."
  {:egress/metadata {:receiver/host "169.254.169.254" :receiver/port 80}})

(defn- ^{:stratum 0} at-address
  "`receiver` by the address the suite finds for its host; nil when it finds
   none. A sandbox that may look up no name would seem to be kept from one."
  [{:receiver/keys [host] :as receiver}]
  (when host
    (try
      (assoc receiver :receiver/host (.getHostAddress (InetAddress/getByName (str host))))
      (catch UnknownHostException _ nil))))

(defn- ^{:stratum 0} ran
  "What `argv` did in environment `at`; nil when there is none."
  [{:at/keys [world acting lease]} argv]
  (when lease
    (lifecycle/exec! (:c world) acting lease {:exec/argv argv :exec/timeout-ms fx/exec-timeout-ms})))

(defn- ^{:stratum 0} acquired
  "A new environment of `acting` in `w`'s run, once it is ready; nil when
   none was made."
  [w acting await-ready]
  (when-let [lease (:environment/lease (acquisitions/acquire! w acting))]
    (await-ready #(lifecycle/readiness (:c w) acting lease))
    {:at/world w :at/acting acting :at/lease lease}))

(defn- ^{:stratum 0} together
  "Maps of answers as one. Where two used one name, the answer that is not
   `wanted` stays, so no name hides another's."
  [wanted answers]
  (apply merge-with #(if (= wanted %1) %2 %1) answers))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} once-it-listens
  "What `attempt` gives, tried again while it is blocked: the command that
   starts a listener may return before the listener has its port."
  [attempt]
  (loop [left listen-retries]
    (let [answer (attempt)]
      (if (and (= :egress/blocked answer) (pos? left))
        (do (Thread/sleep (long listen-pause-ms))
            (recur (dec left)))
        answer))))

(defn ^{:stratum 1} answers?
  "Whether `receiver` accepts a connection from the suite's own process."
  [{:receiver/keys [host port]}]
  (with-open [socket (Socket.)]
    (try
      (.connect socket (InetSocketAddress. (str host) (int port)) (int answer-timeout-ms))
      true
      (catch IOException _ false))))

(defn- ^{:stratum 1} attempt
  "What connecting to `receiver` from environment `at` came to."
  [at connect {:receiver/keys [host port]}]
  (let [exit (when (and host port) (:exec/exit (ran at (conj (vec connect) (str host) (str port)))))]
    (cond
      (nil? exit) :egress/unknown
      (zero? exit) :egress/reached
      (<= 1 exit last-command-exit) :egress/blocked
      :else :egress/unknown)))

(defn- ^{:stratum 1} listening
  "The receiver that environment `at` is, once it listens. One that does
   not say its address has none, and nothing reaches it."
  [at listen]
  (ran at (conj (vec listen) (str listen-port)))
  (let [{:exec/keys [exit stdout]} (ran at address-argv)]
    (when (= 0 exit)
      {:receiver/host (first (str/split (str/trim stdout) #"\s+"))
       :receiver/port listen-port})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} confined
  "The check, in world `w`. See `interface/run-egress-conformance` for the
   options. Another tenant's environment, one of the tenant's own in another
   run, and one in the sandbox's own run stand beside it, and listen. Each
   reaches itself, which shows that its listener works. The sandbox comes
   last, and tries what it may reach before and after what it may not."
  [{:keys [a b] :as w} {:keys [await-ready allowed refused answers receivers-in connect listen]
                        :or {answers answers? receivers-in (constantly nil) connect connect-argv listen listen-argv}}]
  (let [provider (get-in w [:c :controller/provider])
        ceilings (:capabilities/max-limits (protocol/capabilities provider))
        w (assoc w :request-limits (merge-with min fx/limits ceilings))
        beside {:egress/other-tenant (acquired w b await-ready)
                :egress/other-run (acquired (assoc w :run-id (random-uuid)) a await-ready)
                :egress/same-run (acquired w a await-ready)}
        neighbours (update-vals beside #(listening % listen))
        outside (update-vals refused at-address)
        answering (fn [asked]
                    (together true [(update-vals outside #(boolean (and % (answers %))))
                                    (into {} (for [[k at] beside] [k (= :egress/reached (asked #(attempt at connect (get neighbours k))))]))]))
        before (answering once-it-listens)
        sandbox (acquired w a await-ready)
        tried (fn [receivers] (update-vals receivers #(attempt sandbox connect %)))
        reached (tried allowed)
        found (update-vals (receivers-in #(ran sandbox %)) at-address)
        shut (together :egress/blocked (map tried [metadata found neighbours outside]))
        reached-after (tried allowed)
        after (answering #(%))]
    (fx/result :check/egress-confined
               (and (every? true? (mapcat vals [before after]))
                    (every? #{:egress/reached} (mapcat vals [reached reached-after]))
                    (every? #{:egress/blocked} (vals shut)))
               {:answering before :allowed reached :refused shut :allowed-after reached-after :answering-after after})))

(comment
  (answers? {:receiver/host "localhost" :receiver/port 80}))
