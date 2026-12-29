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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.git-helper-settings
  "The git helper's settings (`oci-cli.git-helper`):
   config/dag-executor/runtime/git-helper.edn over `default-settings`,
   checked against `Settings`, and the options of its /tmp."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.images :as images]
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
   [ai.miniforge.dag-executor.protocols.impl.runtime.registry :as registry]
   [ai.miniforge.dag-executor.result :as result]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} resource-path
  "Classpath path of the helper's packaged settings."
  "config/dag-executor/runtime/git-helper.edn")

(def ^{:stratum 0} default-settings
  "The helper's settings where git-helper.edn gives none. The uid and gid
   are not the capsule's (1000, registry :defaults). /tmp holds the
   helper's repository and the bundles it receives, and its pages count
   toward :memory, so :memory stays above :tmpfs-size."
  {:image-key          :git-helper
   :uid                10001
   :gid                10001
   :home               "/tmp"
   :tmpfs-size         "768m"
   :memory             "1024m"
   :cpus               "0.5"
   :pids-limit         256
   :start-timeout-ms   120000
   :version-timeout-ms 30000
   :prepare-timeout-ms 120000})

(def ^{:stratum 0} Settings
  "The helper's settings. :image-key must name an images.edn entry marked
   :sidecar?, so a task image is refused before any runtime call. :cpus
   must be above 0: Docker reads 0 as no CPU limit."
  [:map {:closed true}
   [:image-key (into [:enum] (sort (keep (fn [[k e]] (when (:sidecar? e) k)) (images/buildable-images))))]
   [:uid pos-int?]
   [:gid pos-int?]
   [:home [:re #"^/[A-Za-z0-9._/-]*$"]]
   [:tmpfs-size [:re #"^[1-9][0-9]*[kmg]$"]]
   [:memory [:re #"^[1-9][0-9]*[kmg]$"]]
   [:cpus [:re #"^(?:[1-9][0-9]*(?:\.[0-9]+)?|0\.[0-9]*[1-9][0-9]*)$"]]
   [:pids-limit pos-int?]
   [:start-timeout-ms pos-int?]
   [:version-timeout-ms pos-int?]
   [:prepare-timeout-ms pos-int?]])

(def ^{:stratum 0} Packaged
  "What git-helper.edn may hold: nothing, which gives `default-settings`,
   or a map, which `Settings` checks over them. A two-element vector
   would merge as one key and value, so it is refused here."
  [:maybe map?])

(defn ^{:stratum 0} tmpfs-options
  "The options of the helper's /tmp tmpfs for runtime KIND. noexec:
   nothing in the helper runs from /tmp. As for the capsule's mounts
   (`registry/tmpfs-mount-options`), uid=/gid= where the runtime takes them,
   else mode 1777."
  [kind {:keys [tmpfs-size uid gid]}]
  (str "rw,nosuid,nodev,noexec,size=" tmpfs-size
       (if (contains? (registry/capabilities kind) :tmpfs-uid-gid-options)
         (str ",uid=" uid ",gid=" gid)
         ",mode=1777")))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} settings
  "PACKAGED, the settings git-helper.edn gives, over `default-settings`:
   ok when they match `Settings`, else an error naming the first key that
   does not. A PACKAGED that is not `Packaged` is refused before the
   merge."
  [packaged]
  (if-not (m/validate Packaged packaged)
    (result/err :git-helper/invalid-settings
                (messages/t :oci/git-helper-settings-not-map {:type (pr-str (type packaged))}))
    (let [merged (merge default-settings packaged)]
      (if-let [explained (m/explain Settings merged)]
        (result/err :git-helper/invalid-settings
                    (messages/t :oci/git-helper-settings-invalid
                                {:key (-> explained :errors first :in first)}))
        (result/ok merged)))))
