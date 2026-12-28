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
(ns ai.miniforge.llm.protocols.impl.llm-client.system-prompt-overflow
  "A system prompt too long for one argv string on this host, for a backend
   that declares `:system-prompt-overflow :prompt`: it goes at the head of
   the prompt, as a system message. Linux caps one argv string at 128 KiB
   (MAX_ARG_STRLEN), and a longer one stops the CLI from starting."
  (:require
   [ai.miniforge.llm.protocols.impl.llm-client.prompts :as prompts]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} arg-cap-bytes
  "The longest argument, in UTF-8 bytes, an OS that caps one passes to a
   new program, by its `os.name`. Linux: MAX_ARG_STRLEN, 128 KiB, less the
   NUL that ends the string. macOS and Windows cap only the whole command."
  {"Linux" (dec (* 128 1024))})

(defn- ^{:stratum 0} over-cap?
  [cap arg]
  (and (string? arg)
       (> (alength (.getBytes ^String arg "UTF-8")) cap)))

(defn- ^{:stratum 0} led-by
  "`request` with `message` at the head of the prompt
   `prompts/build-request-prompt` builds for it: written out before
   `:prompt` when the request has one, else first among its `:messages`."
  [{:keys [prompt messages] :as request} message]
  (if prompt
    (assoc request :prompt (prompts/build-messages-prompt
                            [message {:role "user" :content prompt}]))
    (assoc request :messages (into [message] messages))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} host-arg-cap
  "The cap of `arg-cap-bytes` for the OS this process runs on, or nil when
   that OS caps no single argument."
  []
  (get arg-cap-bytes (System/getProperty "os.name")))

(defn ^{:stratum 1} in-prompt
  "`request` with its system prompt moved into the prompt, as a leading
   system message, and no `:system`."
  [request]
  (-> request
      (led-by {:role "system" :content (:system request)})
      (dissoc :system)))

(defn ^{:stratum 1} prompt-delivery?
  "True when `backend-config` takes an oversized system prompt in the
   prompt (`:system-prompt-overflow :prompt`), `request` has a system
   prompt, and an argument the backend's `:args-fn` builds for `request`
   is longer than `cap`, the OS's limit on one argument. False when `cap`
   is nil."
  [backend-config request cap]
  (boolean
   (and cap
        (= :prompt (:system-prompt-overflow backend-config))
        (some? (:system request))
        (some #(over-cap? cap %) ((:args-fn backend-config) request)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} within-arg-cap
  "`request` as `backend-config`'s CLI can start with it on this host:
   `in-prompt` when `prompt-delivery?` under `host-arg-cap`, else as given."
  [backend-config request]
  (if (prompt-delivery? backend-config request (host-arg-cap))
    (in-prompt request)
    request))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (in-prompt {:prompt "Summarize the diff." :system "You are terse."})
  :leave-this-here)
