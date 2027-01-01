;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.registry-gateway.interface
  "API surface class 1 (in-process: protocols and EDN values). A registry
   whose credentials cover one run each (hosting-target contract, need 2),
   for a machine or a local cluster with no registry service of its own.

   JVM-only: it serves HTTP with the JDK's com.sun.net.httpserver, which
   Babashka does not have."
  {:miniforge/runtime :jvm-only}
  (:require
   [ai.miniforge.registry-gateway.core :as core])
  (:import
   [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} start!
  "Serve pushes and pulls in front of the registry at `:registry/url`, the
   HTTP(S) URL of its root, and return the gateway, which implements
   `RegistryScope`, or an anomaly when the options are not valid or the
   address cannot be served. The registry must take requests from this
   gateway alone: bind it where no run reaches it, or give it a password and
   pass `:registry/authorization`, the header the gateway then sends.
   `:gateway/address` and `:gateway/port` are where it listens, the local
   machine and any free port unless given. `:gateway/host` is what clients
   call it, when that differs. `:registry/connect-timeout-ms` and
   `:registry/answer-timeout-ms` replace the waits that
   config/registry-gateway/gateway.edn gives; an answer's body must arrive
   within the answer timeout too. `:gateway/max-requests` replaces the
   number it serves at once, and `:gateway/head-timeout-ms` the wait for a
   request's head; it closes a connection past either unanswered.
   `:gateway/own-answer-timeout-ms` replaces the wait for a client to take
   an answer that is the gateway's own, such as a refusal. It speaks
   plain HTTP, so a client on another machine needs TLS in front of it.
   Unless the process sets `jdk.httpserver.maxConnections`, its first
   gateway does: each JDK server in it then holds at most 512 connections."
  [options]
  (core/start! options #(Instant/now)))

(defn ^{:stratum 0} host
  "What clients call `gateway`: its `:gateway/host`, or the address and the
   port it listens on. It asks the registry nothing, unlike `probe`."
  [gateway]
  (:host gateway))

(defn ^{:stratum 0} stop!
  "Stop serving and end every credential."
  [gateway]
  (core/stop! gateway))
