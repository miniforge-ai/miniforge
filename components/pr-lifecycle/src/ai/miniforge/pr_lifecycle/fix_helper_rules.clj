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
(ns ai.miniforge.pr-lifecycle.fix-helper-rules
  "The fix loop's helper allowlist, read from
   config/pr-lifecycle/fix-helpers.edn and checked against `HelperRules`
   when this namespace loads: the link limit, the credential helper key,
   the entries that allow a value, and the exempt keys."
  (:require
   [ai.miniforge.config.interface :as config]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} config-path
  "Classpath resource holding the helper allowlist."
  "config/pr-lifecycle/fix-helpers.edn")

(def ^{:stratum 0} default-max-links
  "Link limit used when fix-helpers.edn leaves :fix-helpers/max-links out:
   40, the value that file ships with."
  40)

(def ^{:stratum 0} HelperRules
  "The shape of fix-helpers.edn, and no other key. Words, key regexes
   included, are non-empty and hold no whitespace. An entry names the keys
   it applies to, a bare program name, the prefix \"\" or \"!\", its args
   and optional absolute :paths. An exempt key gives its reason, and a
   :pinned one, under :by, what pins it on every guarded git command: a
   -c key (:config), a variable (:env) or a global option (:arg). A
   :never-read one may name the :directions (:fetch, :push, :local) of
   the commands that never read it; with none, no command reads it."
  (let [word [:re #"\A\S+\z"]]
    [:map {:closed true}
     [:fix-helpers/max-links [:int {:min 1}]]
     [:fix-helpers/credential-helper-key word]
     [:fix-helpers/entries
      [:vector {:min 1}
       [:map {:closed true}
        [:keys [:vector {:min 1} word]]
        [:program [:re #"\A[^/\s]+\z"]]
        [:prefix [:enum "" "!"]]
        [:args [:vector word]]
        [:paths {:optional true} [:vector {:min 1} [:re #"\A/\S+\z"]]]]]]
     [:fix-helpers/exempt
      [:vector
       [:multi {:dispatch :reason}
        [:pinned [:map {:closed true} [:key word] [:reason [:= :pinned]]
                  [:by [:or [:map {:closed true} [:config word]] [:map {:closed true} [:env word]]
                        [:map {:closed true} [:arg word]]]]]]
        [:expanded [:map {:closed true} [:key word] [:reason [:= :expanded]]]]
        [:never-read [:map {:closed true} [:key word] [:reason [:= :never-read]]
                      [:directions {:optional true} [:vector {:min 1} [:enum :fetch :push :local]]]]]]]]]))

(defn ^{:stratum 0} for-direction
  "`rules` with only the exempt keys that hold for a git command of
   `direction` (:fetch, :push or :local): each with no :directions, and
   each whose :directions names it."
  [rules direction]
  (update rules :fix-helpers/exempt
          (partial filterv #(or (nil? (:directions %)) (some #{direction} (:directions %))))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} checked-rules
  "`config`, a parsed fix-helpers.edn, with `default-max-links` when it
   leaves the link limit out. Throws when it fails `HelperRules` or a key
   regex does not compile, so a bad allowlist stops startup instead of
   reaching a check."
  [config]
  (let [checked (m/coerce HelperRules (merge {:fix-helpers/max-links default-max-links} config))]
    (run! re-pattern (concat [(:fix-helpers/credential-helper-key checked)]
                             (mapcat :keys (:fix-helpers/entries checked))
                             (map :key (:fix-helpers/exempt checked))))
    checked))

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} rules
  "The helper allowlist from `config-path` (`checked-rules`). A missing or
   malformed file throws, as `config/load-config-resource` does."
  (checked-rules (config/load-config-resource config-path)))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (count (:fix-helpers/entries rules))
  :leave-this-here)
