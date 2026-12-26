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
(ns ai.miniforge.model-gateway.sse
  "Server-sent event framing for the relay (N11-delta-2 §5.8.7 item 4):
   where an event ends, how big it is, and where the unsent text of a
   stream splits after a read. The functions are pure, and the text they
   read holds one byte per character.")

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} event-ends
  "The index just past each blank line in `s` that starts at index `from`
   or later, in order. A blank line, which ends a server-sent event, is
   two line ends, each CRLF, LF or a CR not followed by LF (WHATWG HTML
   §9.2.5). A CR at the end of `s` ends its line at once, as an SSE parser
   reads it: an LF that arrives next completes that CRLF, and as the first
   byte of the next text it starts no blank line that a parser would not
   also see."
  [^CharSequence s from]
  (let [m (re-matcher #"(?:\r\n|\r(?!\n)|\n)(?:\r\n|\r(?!\n)|\n)" s)]
    (loop [ends [] found? (.find m (int from))]
      (if found? (recur (conj ends (.end m)) (.find m)) ends))))

(defn ^{:stratum 0} event-size
  "The characters of `s` from `from` to `to` that are not CR or LF: the
   size of the event they hold, which `max-event` bounds (N11-delta-2
   §5.8.7 item 4). `s` holds one byte per character, so this counts bytes.
   Without its line ends, an event's size does not depend on the line
   terminator the upstream uses or on where it split its reads."
  [^CharSequence s from to]
  (loop [i from n 0]
    (if (< i to)
      (let [c (.charAt s i)]
        (recur (inc i) (if (or (= c \return) (= c \newline)) n (inc n))))
      n)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} split-events
  "Where the unsent text `s` of an event stream splits after a read that
   appended its text from index `from`. `size` is the `event-size` of `s`
   before `from`, which holds no blank line. A blank line is at most 4
   bytes, so one that ends in the appended text starts at most 3 bytes
   before it: only those bytes and the appended text are scanned, and
   only the appended text is measured, so each read costs its own
   length. Returns `:end`, the index just past the last whole event within
   `max-event`, or 0; `:size`, the size of the text after `:end`; and
   `:over?`, true when that text outgrows `max-event`, as it does when it
   holds an event that does."
  [s from size max-event]
  (let [ends    (event-ends s (max 0 (- from 3)))
        size-of (fn [start end]
                  (if (< start from) (+ size (event-size s from end)) (event-size s start end)))
        whole   (take-while (fn [[start end]] (<= (size-of start end) max-event))
                            (map vector (cons 0 ends) ends))
        end     (if (seq whole) (second (last whole)) 0)
        left    (size-of end (count s))]
    {:end end :size left :over? (> left max-event)}))
