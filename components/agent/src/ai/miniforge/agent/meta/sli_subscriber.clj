;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.agent.meta.sli-subscriber
  "Apply a run's SLI entries to the meta loop's metrics store.

   `subscribe-to-run!` registers a subscriber on a run's event stream. Each
   event goes through `sli-feed/process-event`, and the entries it gives are
   appended to the store under their :entry-type. The reliability engine
   filters the store by window when it computes the SLIs, so nothing here
   prunes it, the same as the store's other writers.

   Layer 0: step-feed, append-entries
   Layer 1: apply-event!
   Layer 2: subscribe-to-run!"
  (:require
   [ai.miniforge.agent.meta.sli-feed :as sli-feed]
   [ai.miniforge.event-stream.interface.stream :as es]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} step-feed
  "The subscription's next [state entries]: STATE stepped with EVENT by
   `sli-feed/process-event`, and the entries that event gives."
  [[state _] event]
  (sli-feed/process-event state event))

(defn- ^{:stratum 0} append-entries
  "STORE with each entry's :entry appended to the vector under its
   :entry-type. ENTRIES is what `sli-feed/process-event` gives: nil or a
   vector of {:entry-type :entry}."
  [store entries]
  (reduce (fn [acc {:keys [entry-type entry]}]
            (update acc entry-type (fnil conj []) entry))
          store
          entries))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} apply-event!
  "Step FEED, an atom holding [state entries], with EVENT and append the
   entries it gives to METRICS-STORE. One `swap!` both advances the state
   and yields the event's entries, so two events delivered at once on
   different threads never step from the same state."
  [feed metrics-store event]
  (let [[_ entries] (swap! feed step-feed event)]
    (when entries
      (swap! metrics-store append-entries entries))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} subscribe-to-run!
  "Subscribe SUBSCRIBER-ID to EVENT-STREAM so each event's SLI entries are
   appended to METRICS-STORE, an atom holding a metrics-store map. Each
   subscription has its own reducer state. Returns SUBSCRIBER-ID; pass it
   to `es/unsubscribe!` to stop."
  [event-stream metrics-store subscriber-id]
  (let [feed (atom [(sli-feed/initial-state) nil])]
    (es/subscribe! event-stream subscriber-id
                   (partial apply-event! feed metrics-store))))

(comment ::sli-subscriber)
