;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.agent.meta.sli-subscriber
  "Apply a run's SLI entries to the meta loop's metrics store.

   `subscribe-to-run!` registers a subscriber on a run's event stream. Each
   event goes through `sli-feed/process-event`, and the entries it gives are
   appended to the store under their :entry-type. The same update drops,
   from each vector it appended to, the entries older than the longest SLI
   window the reliability engine computes, so a long-lived process's store
   stays bounded. The engine counts only entries inside a window, so no SLI
   reads the entries dropped.

   Layer 0: window-ms, step-feed, append-entries, drop-expired
   Layer 1: apply-event!
   Layer 2: subscribe-to-run!"
  (:require
   [ai.miniforge.agent.meta.sli-feed :as sli-feed]
   [ai.miniforge.event-stream.interface.stream :as es]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} window-ms
  "Length in milliseconds of WINDOW, one of the reliability component's SLI
   windows, as its SLI computation measures it."
  [window]
  (case window
    :1h  (* 60 60 1000)
    :7d  (* 7 24 60 60 1000)
    :30d (* 30 24 60 60 1000)))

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

(defn- ^{:stratum 0} drop-expired
  "STORE with each vector under ENTRY-TYPES cut to its entries whose
   :timestamp is after CUTOFF, a java.util.Date: the entries the
   reliability engine's window filter keeps for a window that starts at
   CUTOFF."
  [store entry-types ^java.util.Date cutoff]
  (reduce (fn [acc entry-type]
            (update acc entry-type
                    (partial filterv (fn [{:keys [^java.util.Date timestamp]}]
                                       (and timestamp (.after timestamp cutoff))))))
          store
          entry-types))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} apply-event!
  "Step FEED, an atom holding [state entries], with EVENT and append the
   entries it gives to METRICS-STORE. The same `swap!` of the store drops,
   from each vector an entry went to, the entries more than RETENTION-MS
   old. One `swap!` of FEED both advances the state and yields the event's
   entries, so two events delivered at once on different threads never
   step from the same state."
  [feed metrics-store retention-ms event]
  (let [[_ entries] (swap! feed step-feed event)]
    (when entries
      (let [cutoff      (java.util.Date. (- (System/currentTimeMillis) retention-ms))
            entry-types (into #{} (map :entry-type) entries)]
        (swap! metrics-store
               #(-> % (append-entries entries) (drop-expired entry-types cutoff)))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} subscribe-to-run!
  "Subscribe SUBSCRIBER-ID to EVENT-STREAM so each event's SLI entries are
   appended to METRICS-STORE, an atom holding a metrics-store map. WINDOWS
   are the SLI windows the reliability engine computes, one or more of its
   :1h, :7d and :30d, as its config's :windows holds them; the store keeps
   entries for the longest. Each subscription has its own reducer state.
   Returns SUBSCRIBER-ID; pass it to `es/unsubscribe!` to stop."
  [event-stream metrics-store subscriber-id windows]
  (let [retention-ms (apply max (map window-ms windows))
        feed         (atom [(sli-feed/initial-state) nil])]
    (es/subscribe! event-stream subscriber-id
                   (partial apply-event! feed metrics-store retention-ms))))

(comment ::sli-subscriber)
