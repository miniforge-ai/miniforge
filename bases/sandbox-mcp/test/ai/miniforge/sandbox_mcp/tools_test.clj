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
(ns ai.miniforge.sandbox-mcp.tools-test
  (:require
   [ai.miniforge.sandbox-mcp.result :as result]
   [ai.miniforge.sandbox-mcp.tools :as tools]
   [cheshire.core :as json]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} plan
  {"idempotencyKey" "review" "project" "local" "definition" "example/orders" "definitionVersion" "1.0"})

(defn- ^{:stratum 0} call [tool args]
  {"name" (str "sandbox_" tool) "arguments" args})

(deftest ^{:stratum 0} closed-discovery
  (let [items (tools/definitions)]
    (is (= ["sandbox_list_definitions" "sandbox_inspect" "sandbox_status" "sandbox_plan"] (mapv :name items)))
    (doseq [{:keys [inputSchema]} items]
      (is (false? (:additionalProperties inputSchema)))
      (is (= (set (keys (:properties inputSchema))) (set (:required inputSchema)))))))

(deftest ^{:stratum 0} hide-private-failures
  (let [command [:catalog]
        error (result/render command {:outcome :refused :value {"secret" "private"}})
        body {"definitions" []}
        page (result/render command {:outcome :read :value body})]
    (is (true? (:isError error)))
    (is (= {"outcome" "refused"} (:structuredContent error)))
    (is (not (.contains (str error) "private")))
    (is (false? (:isError page)))
    (is (= {"outcome" "read" "result" body} (:structuredContent page)))
    (is (= (:structuredContent page) (some-> page :content first :text json/parse-string)))
    (doseq [invalid [nil {:outcome :accepted} {:outcome :read :value (assoc body "token" "private")}
                     {:outcome :read :value {"definitions" (vec (repeat 33 {}))}}
                     {:outcome :read :value {"definitions" [(apply str (repeat 80000 "a"))]}}]]
      (is (true? (:isError (result/render command invalid)))))))

(deftest ^{:stratum 0} exact-operation
  (let [id (random-uuid)
        body {"operationId" (str id) "eventsUrl" (str "/v1/operations/" id "/events")
              "operationRevision" 3 "position" 2 "cursor" "next" "cancellable" false
              "action" "create" "state" "admitted"
              "requestedAt" "2026-01-01T00:00:00Z" "changedAt" "2026-01-01T00:00:00Z"}
        pending {:outcome :pending :value body}
        ready (assoc-in pending [:value "state"] "ready")
        render #(result/render [:status id] %)]
    (is (= body (get-in (render pending) [:structuredContent "result"])))
    (is (true? (:isError (result/render [:status (random-uuid)] pending))))
    (is (true? (:isError (render ready))))
    (is (true? (:isError (render (assoc pending :outcome :verified)))))
    (is (= "verified" (get-in (render (assoc ready :outcome :verified)) [:structuredContent "outcome"])))
    (is (= "uncertain" (get-in (render {:outcome :uncertain :operation-id id}) [:structuredContent "outcome"])))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} never-forward-authority
  (let [request (call "plan" plan)]
    (doseq [k ["caller" "operator" "agent" "session" "tenant" "proof" "approval" "path" "command" "leaseId" "target"]]
      (is (nil? (tools/command (assoc-in request ["arguments" k] "extra"))))
      (is (nil? (tools/command (assoc request k "extra")))))
    (doseq [args [nil [] (sorted-map) (dissoc plan "definition") (assoc plan "project" true)
                  (assoc plan "definitionVersion" "\n") (assoc plan "definition" "orders")
                  (assoc plan "idempotencyKey" (apply str (repeat 129 "a")))]]
      (is (nil? (tools/command (call "plan" args)))))))

(deftest ^{:stratum 1} typed-commands
  (let [id (random-uuid)
        [verb key body] (tools/command (call "plan" plan))]
    (is (= :plan verb))
    (is (= "review" key))
    (is (and (bytes? body)
             (= {"version" "1.0" "arguments" (dissoc plan "idempotencyKey")}
                (json/parse-string (String. ^bytes body "UTF-8")))))
    (is (= [:catalog] (tools/command (call "list_definitions" {}))))
    (is (= [:inspect "env"] (tools/command (call "inspect" {"environmentId" "env"}))))
    (is (= [:status id] (tools/command (call "status" {"operationId" (str id)}))))
    (doseq [bad [(call "inspect" {"environmentId" "../env"}) (call "status" {"operationId" "0-0-0-0-0"})
                 (call "exec" {}) (call "create" plan) (call "list_definitions" {"project" "local"})]]
      (is (nil? (tools/command bad))))))

(deftest ^{:stratum 1} inspection-needs-the-right-environment
  (let [id (str (random-uuid))
        command (tools/command (call "inspect" {"environmentId" id}))
        value {"environmentId" id "name" "Orders" "definition" "example/orders"
               "project" {"id" (str (random-uuid)) "name" "Local"} "owner" {"name" "Operator"}
               "state" "ready" "access" "active" "cleanup" "pending" "expiresAt" "2026-12-31T00:00:00Z"
               "revision" 12 "isolation" {"requested" "shared-kernel" "observed" "shared-kernel"}
               "services" [{"name" "api" "status" "ready"}] "verification" "verified"
               "data" {"kind" "empty"} "cost" {"status" "unknown"}
               "operations" [] "previews" [] "actions" []}
        render #(result/render command {:outcome :read :value %})]
    (is (= value (get-in (render value) [:structuredContent "result"])))
    (doseq [bad [{"environmentId" (str (random-uuid))} {"leaseId" "partial"} {"credential" "private"}]]
      (is (true? (:isError (render (merge value bad))))))))

(deftest ^{:stratum 1} dry-run-checks-original-selection
  (let [command (tools/command (call "plan" plan))
        value {"planRef" "orders" "planDigest" (apply str (repeat 64 "a")) "sourceRevision" "v1" "access" "private"
               "project" {"id" "local" "name" "Examples"} "definition" "example/orders" "definitionVersion" "1.0"
               "services" [{"name" "db" "artifact" "example/db"}]
               "limits" {"cpuMillicores" 1000 "memoryMib" 2048 "storageMib" 4096}
               "lifetimeSeconds" 1800 "preview" false "egress" "none" "cost" {"status" "unknown"}
               "isolation" {"requested" "shared-kernel" "available" true} "data" {"kind" "empty"}}
        render #(result/render command {:outcome :read :value %})]
    (is (= value (get-in (render value) [:structuredContent "result"])))
    (doseq [bad [(assoc value "definitionVersion" "2.0") (assoc-in value ["project" "id"] "elsewhere")
                 (assoc value "definition" "example/other") (assoc value "approval" true)]]
      (is (true? (:isError (render bad)))))))

(comment (typed-commands))
