;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester
;; Line: Founder, Miniforge.ai (project)
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;;
;; Licensed under the Apache License, Version 2.0 (the "License");
;; you may not use this file except in compliance with the License.
;; You may obtain a copy of the License at
;;
;;     http://www.apache.org/licenses/LICENSE-2.0
;;
;; Unless required by applicable law or agreed to in writing, software
;; distributed under the License is distributed on an "AS IS" BASIS,
;; WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
;; See the License for the specific language governing permissions and
;; limitations under the License.
(ns ai.miniforge.llm.progress-monitor
  "Progress monitor for one LLM run: records streaming activity and file
   writes as statistics, and enforces a hard limit on the run's total time.")

;------------------------------------------------------------------------------ Layer 0

;; Timeout threshold and monitor state
(def ^{:stratum 0} ^:private default-max-total-ms
  "Hard ceiling on a single monitored run, whatever its activity. 10 minutes —
   a backstop for an agent that keeps emitting output but never actually
   finishes. Roles override it per turn via their prompt
   config's :prompt/progress-monitor block (the implementer runs 30 minutes);
   a run that hits it is reported with `:llm/terminated-by :max-total`."
  600000)

(def ^{:stratum 0} ^:private default-min-activity-interval-ms
  "Minimum spacing between counted progress signals; debounces a burst of
   chunks into one activity tick so rapid streaming doesn't reset the
   last-activity time on every token. 5 seconds."
  5000)

(def ^{:stratum 0} ^:private min-substantive-chunk-length
  "A streamed chunk with this length or fewer characters is treated as
   non-substantive — a spinner/keepalive blip, not real output — so it does
   not count as progress."
  10)

(def ^{:stratum 0} ^:private active-window-ms
  "Recency window for the :is-active? status flag: activity newer than this
   marks the monitor active. 30 seconds."
  30000)

(defn ^{:stratum 0} create-progress-monitor
   "Create a progress monitor for one LLM run.

   Options:
   - :max-total-ms - Hard limit regardless of progress (default: default-max-total-ms)
   - :min-activity-interval-ms - Minimum time between progress signals (default: default-min-activity-interval-ms)

   Returns monitor state atom."
   [{:keys [max-total-ms min-activity-interval-ms]
     :or {max-total-ms default-max-total-ms
          min-activity-interval-ms default-min-activity-interval-ms}}]
   (atom {:started-at (System/currentTimeMillis)
          :last-activity-at (System/currentTimeMillis)
          :last-chunk-content nil
          :chunk-count 0
          :unique-chunks #{}
          :file-writes #{}
          :max-total-ms max-total-ms
          :min-activity-interval-ms min-activity-interval-ms
          :stagnant-cycles 0}))

(defn ^{:stratum 0} record-file-write!
  "Record a file write as significant progress."
  [monitor file-path]
  (let [now (System/currentTimeMillis)]
    (swap! monitor
           (fn [state]
             (assoc state
                    :last-activity-at now
                    :stagnant-cycles 0
                    :file-writes (conj (:file-writes state) file-path))))))

(defn ^{:stratum 0} record-activity!
  "Record semantic activity (a tool call, a heartbeat) as progress even
   when repeated events do not produce new substantive text.

   Arguments:
   - monitor - Progress monitor atom
   - activity-key - Stable keyword/string describing the activity type"
  [monitor activity-key]
  (let [now (System/currentTimeMillis)]
    (swap! monitor
           (fn [state]
             (-> state
                 (assoc :last-activity-at now
                        :stagnant-cycles 0)
                 (update :chunk-count inc)
                 (update :unique-chunks conj activity-key)))))
  true)

(defn ^{:stratum 0} check-timeout
  "Check whether the monitor's run has exceeded its hard limit.

   Returns:
   - nil while the run is within :max-total-ms
   - {:type :hard-limit :elapsed-ms ...} once it has exceeded it"
  [monitor]
  (let [now (System/currentTimeMillis)
        state @monitor
        {:keys [started-at max-total-ms]} state
        total-elapsed (- now started-at)]
    (when (> total-elapsed max-total-ms)
      (let [message (format "Hard timeout: exceeded %dms limit" max-total-ms)]
        {:type :hard-limit
         :elapsed-ms total-elapsed
         :max-ms max-total-ms
         :message message
         :stats {:chunks (:chunk-count state)
                 :unique-chunks (count (:unique-chunks state))
                 :files-written (count (:file-writes state))
                 :stagnant-cycles (:stagnant-cycles state)}}))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} record-chunk!
   "Record a streaming chunk as activity.

   Returns true if this represents meaningful progress, false if stagnant."
   [monitor chunk-content]
   (let [now (System/currentTimeMillis)
         state @monitor
         last-content (:last-chunk-content state)
         last-activity (:last-activity-at state)
         min-interval (:min-activity-interval-ms state)
         is-different? (not= chunk-content last-content)
         is-not-just-thinking? (and chunk-content
                                    (not (re-find #"(?i)^(thinking|analyzing|considering)" chunk-content)))
         is-substantive? (and chunk-content (> (count chunk-content) min-substantive-chunk-length))
         time-since-activity (- now last-activity)
         ;; First chunk always counts as progress (last-content will be nil)
         is-first-chunk? (nil? last-content)
         sufficient-interval? (or is-first-chunk?
                                  (> time-since-activity min-interval))

         meaningful-progress? (and is-different?
                                   is-not-just-thinking?
                                   is-substantive?
                                   sufficient-interval?)]

     (swap! monitor
            (fn [state]
              (cond-> (assoc state
                             :last-chunk-content chunk-content
                             :chunk-count (inc (:chunk-count state)))
                meaningful-progress?
                (assoc :last-activity-at now
                       :stagnant-cycles 0
                       :unique-chunks (conj (:unique-chunks state) chunk-content))

                (not meaningful-progress?)
                (update :stagnant-cycles inc))))

     meaningful-progress?))

(defn ^{:stratum 1} get-stats
  "Get current statistics from the monitor."
  [monitor]
  (let [now (System/currentTimeMillis)
        state @monitor
        {:keys [started-at last-activity-at chunk-count unique-chunks file-writes stagnant-cycles]} state]
    {:total-elapsed-ms (- now started-at)
     :time-since-activity-ms (- now last-activity-at)
     :chunks chunk-count
     :unique-chunks (count unique-chunks)
     :files-written (count file-writes)
     :stagnant-cycles stagnant-cycles
     :is-active? (< (- now last-activity-at) active-window-ms)}))

(comment
  ;; Usage example
  (def monitor (create-progress-monitor
                {:max-total-ms default-max-total-ms}))

  ;; Record streaming chunks
  (record-chunk! monitor "Analyzing the requirements...")
  (record-chunk! monitor "Creating plan...")
  (record-chunk! monitor "thinking")  ; Won't count as progress

  ;; Record file writes
  (record-file-write! monitor "src/foo.clj")

  ;; Check for timeout
  (check-timeout monitor)
  ;; => nil (within the hard limit)
  ;; or => {:type :hard-limit :elapsed-ms 600125 ...}

  ;; Get stats
  (get-stats monitor))
