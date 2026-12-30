(ns black-box-cli.mcp-test
  "An isolated stdio client. Every app call is intercepted, including disabled operations."
  (:require
   [black-box-cli.app :as app]
   [black-box-cli.meta :as meta]
   [black-box-cli.support :as s]
   [cheshire.core :as json]
   [clojure.string :as str]
   [clojure.test :refer [deftest is]]))

(defn- request [id method params]
  {:jsonrpc "2.0" :id id :method method :params params})

(def ^:private metadata {:io.modelcontextprotocol/protocolVersion "2026-07-28"
                         :io.modelcontextprotocol/clientCapabilities {}})
(def ^:private hello (request 1 "initialize" {:protocolVersion "2025-11-25" :capabilities {}
                                              :clientInfo {:name "fixture" :version "1"}}))
(def ^:private initialized {:jsonrpc "2.0" :method "notifications/initialized"})
(def ^:private listing (request 2 "tools/list" {}))
(def ^:private digest (apply str (repeat 64 "a")))
(def ^:private choices {:month ["2026-09"] :kinds ["audio"] :steps ["audio_copy"]})
(def ^:private card {:id "33445566-aaaa-bbbb-cccc-112233445566" :selection [{:month "2026-09"}]
                     :kinds ["audio"] :steps ["audio_copy"]})

(defn- call [id op args]
  (request id "tools/call" {:name (str "blackbox_backfill_" op) :arguments args}))

(defn- session [permissions messages]
  (let [input (apply str (map #(str (if (string? %) % (json/generate-string %)) "\n") messages))
        {:keys [exit out]} (s/cli* {:stdin input :env {"BLACKBOX_APP_VERSION" "0.54.0"}}
                                   (into ["mcp"] permissions))]
    (is (= 0 exit))
    (mapv #(json/parse-string % true) (remove str/blank? (str/split-lines out)))))

(defn- enabled [reply]
  (set (map :name (get-in reply [:result :tools]))))

(deftest stdio-and-per-request-versioning
  (with-redefs [meta/locate (fn [_] (throw (ex-info "unexpected media discovery" {})))
                app/ask (fn [& _] (throw (ex-info "unexpected app request" {})))]
    (let [[init tools ping] (session [] [hello initialized listing (request "id" "ping" {})])]
      (is (= "2025-11-25" (get-in init [:result :protocolVersion])))
      (is (= "blackbox" (get-in init [:result :serverInfo :name])))
      (is (= 10 (count (enabled tools))))
      (is (contains? (enabled tools) "blackbox_backfill_retries"))
      (is (contains? (enabled tools) "blackbox_backfill_gaps"))
      (is (every? #(and (true? (get-in % [:annotations :readOnlyHint]))
                        (false? (get-in % [:inputSchema :additionalProperties])))
                  (get-in tools [:result :tools])))
      (is (= {:id "id" :jsonrpc "2.0" :result {}} ping)))
    (let [modern #(assoc-in % [:params :_meta] metadata)
          discover (modern (request 1 "server/discover" {}))
          [found tools missing unknown] (session [] [discover (modern listing) listing
                                                     (assoc-in discover [:params :_meta :io.modelcontextprotocol/protocolVersion] "2099")])]
      (is (= "complete" (get-in found [:result :resultType])))
      (is (= ["2026-07-28"] (get-in found [:result :supportedVersions])))
      (is (= "blackbox" (get-in tools [:result :_meta :io.modelcontextprotocol/serverInfo :name])))
      (is (= -32602 (get-in missing [:error :code])))
      (is (= [-32022 "2099"] [(get-in unknown [:error :code]) (get-in unknown [:error :data :requested])])))))

(deftest permissions-gate-both-discovery-and-execution
  (let [calls (atom [])]
    (with-redefs [app/ask (fn [_ _ body]
                            (swap! calls conj (json/parse-string body true))
                            [nil {:code "no_server" :message "Test server offline."}])]
      (let [write [(call 3 "stage" choices) (call 4 "queue" (assoc choices :confirm digest))
                   (call 5 "submit" {:cards [card] :confirm digest}) (call 6 "scan" {:month "2026-09"})
                   (call 7 "edit" {:id (:id card) :operation "earlier"})
                   (call 8 "reset_retries" {:month "2024-06" :reason "deepgram-payment" :confirm digest})]]
        (doseq [[flags allowed] [[[] []] [["--allow-stage"] ["stage"]] [["--allow-edit"] ["edit"]]
                                 [["--allow-queue"] ["queue" "submit"]] [["--allow-scan"] ["scan"]]
                                 [["--allow-retry-reset"] ["reset_retries"]]]]
          (reset! calls [])
          (let [[_ tools & answers] (session flags (concat [hello listing] write))]
            (is (= (+ 10 (count allowed)) (count (enabled tools))))
            (is (= (mapv #(if (= % "stage") "draft" %) allowed) (mapv :action @calls)))
            (doseq [[name reply] (map vector ["stage" "queue" "submit" "scan" "edit" "reset_retries"] answers)]
              (if (some #{name} allowed)
                (is (= "no_server" (get-in reply [:result :structuredContent :error :code])))
                (is (= -32602 (get-in reply [:error :code]))))))))
      (reset! calls [])
      (let [hidden (dissoc (call 8 "queue" (assoc choices :confirm digest)) :id)
            [_ denied invalid ping] (session ["--allow-queue"] [hello hidden (call 3 "queue" choices)
                                                                (call 4 "submit" {:cards [(dissoc card :id)] :confirm digest})
                                                                (request 5 "ping" {})])]
        (is (= -32602 (get-in denied [:error :code]) (get-in invalid [:error :code])))
        (is (= 5 (:id ping)))
        (is (empty? @calls))))))

(deftest retry-tools-have-closed-scopes-and-use-the-reviewed-body
  (let [calls (atom [])
        scope {:month "2024-06" :reason "deepgram-payment"}
        reset (assoc scope :confirm digest)
        data (assoc scope :files 1 :attempts 2 :steps {:transcript 1} :sample ["0123456789abcdef"]
                    :speech {:provider "deepgram" :recordings 1 :known_seconds 0 :unknown_length 1 :estimated_usd nil}
                    :notice "Existing work may resume.")]
    (with-redefs [app/ask (fn [_ _ body]
                            (let [query (json/parse-string body true)]
                              (swap! calls conj query)
                              [(if (= "retries" (:action query))
                                 (assoc data :state "review" :confirm digest)
                                 (assoc data :state "reset" :receipt digest :wake false)) nil]))]
      (let [bad [scope (assoc reset :reason "all") (assoc reset :month ["2024-06"])
                 (assoc reset :by "editor") (assoc reset :steps ["transcript"]) (assoc reset :confirm "short")]
            [_ tools preview receipt & invalid]
            (session ["--allow-retry-reset"]
                     (concat [hello listing (call 3 "retries" scope) (call 4 "reset_retries" reset)
                              (call 5 "retries" reset) (dissoc (call 6 "reset_retries" reset) :id)]
                             (map-indexed #(call (+ 7 %1) "reset_retries" %2) bad)))
            tool (first (filter #(= "blackbox_backfill_reset_retries" (:name %)) (get-in tools [:result :tools])))]
        (is (false? (get-in tool [:annotations :readOnlyHint])))
        (is (true? (get-in tool [:annotations :destructiveHint])))
        (is (= ["month" "reason" "confirm"] (get-in tool [:inputSchema :required])))
        (is (= digest (get-in preview [:result :structuredContent :confirm])
               (get-in receipt [:result :structuredContent :receipt])))
        (is (false? (get-in receipt [:result :structuredContent :wake])))
        (is (= (:speech data) (get-in preview [:result :structuredContent :speech])))
        (is (every? #(= -32602 (get-in % [:error :code])) invalid))
        (is (= [{:action "retries" :selection [{:month "2024-06"}] :reason "deepgram-payment"}
                {:action "reset_retries" :selection [{:month "2024-06"}] :reason "deepgram-payment" :confirm digest}]
               @calls))))))

(deftest tool-calls-are-typed-and-stay-on-the-same-connection
  (let [calls (atom [])]
    (with-redefs [app/ask (fn [_ _ body]
                            (swap! calls conj (json/parse-string body true))
                            [{:state "planned" :steps [] :confirm digest :work 1 :usd 0 :files 2} nil])]
      (let [bad [{:month "2026-09"} {:day []} {:month []} {:steps "proxy"} {:kinds ["video,audio"]}
                 {:limit 1.25} {:group "path"} {:path "no"} {:meta "no"} {:allow-queue true}
                 {:args ["--allow-scan"]} {:full "yes"} {:snapshot "old"} {:month ["--version"]}
                 {:fields "name"} {:fields ["name,path"]} {:fields ["name" "name"]}]
            replies (session [] (concat [hello] (map-indexed #(call (+ 2 %1) "gaps" %2) bad)
                                        [(call 19 "review" {:cards "-"})
                                         (call 20 "review" {:cards [(assoc card :path "no")]})
                                         (call 21 "gaps" {:from "2026-09-01"})
                                         (call 22 "plan" choices)]))
            good (:result (last replies))]
        (is (every? #(= -32602 (get-in % [:error :code])) (drop-last 2 (rest replies))))
        (is (true? (get-in replies [(- (count replies) 2) :result :isError])))
        (is (= [{:action "plan" :cached true :selection (:selection card) :kinds ["audio"] :steps ["audio_copy"] :split true}]
               @calls))
        (is (false? (:isError good)))
        (is (= digest (get-in good [:structuredContent :confirm])))
        (is (= (:structuredContent good) (json/parse-string (get-in good [:content 0 :text]) true)))))))

(deftest pick-only-the-requested-fields-without-changing-the-server-query
  (let [calls (atom [])]
    (with-redefs [app/ask (fn [_ _ body]
                            (swap! calls conj (json/parse-string body true))
                            [{:queue [{:month "2026-09" :steps ["transcript"] :files 9}]} nil])]
      (let [[_ picked rejected] (session [] [hello (call 2 "status" {:fields ["month" "files"]})
                                             (call 3 "review" {:fields ["id"] :staged true})])]
        (is (= [{:month "2026-09" :files 9}] (get-in picked [:result :structuredContent :queue])))
        (is (= -32602 (get-in rejected [:error :code])))
        (is (= [{:action "activity"}] @calls))))))

(deftest activity-views-over-both-mcp-protocols
  (let [calls (atom [])
        views ["queue" "active" "stages" "attempts" "issues"]
        activity {:worker {:key "a" :running true :active [{:name "A.mov" :event "proxy.start"}]
                           :failures 3 :recent_attempts [{:name "B.wav" :state "finished" :recovered true}]}
                  :queue [{:key "a" :month "2026-09" :steps ["video_proxy"]
                           :progress {:stages [{:id "video_proxy" :done 1 :skipped 0 :total 2}]
                                      :issues {:pending 0 :recovered 1 :items [{:state "recovered" :name "B.wav"}]}}}]}]
    (with-redefs [app/ask (fn [_ _ body]
                            (swap! calls conj (json/parse-string body true))
                            [activity nil])]
      (doseq [modern? [true false]]
        (reset! calls [])
        (let [requests (concat [listing] (map-indexed #(call (+ 3 %1) "status" {:view %2}) views)
                               [(call 8 "status" {:view "active" :fields ["name" "stage"]})
                                (call 9 "status" {:view "retry"})
                                (call 10 "status" {:view "issues" :queue true})])
              [tools & replies] (if modern?
                                  (session [] (map #(assoc-in % [:params :_meta] metadata) requests))
                                  (rest (session [] (cons hello requests))))
              schema (first (filter #(= "blackbox_backfill_status" (:name %)) (get-in tools [:result :tools])))
              [queue active stages attempts issues picked] (map #(get-in % [:result :structuredContent]) replies)]
          (is (= views (get-in schema [:inputSchema :properties :view :enum])))
          (is (true? (get-in schema [:annotations :readOnlyHint])))
          (is (= "2026-09" (get-in queue [:queue 0 :month])))
          (is (= "video_proxy" (get-in active [:active 0 :stage])))
          (is (= 1 (get-in stages [:stages 0 :active])))
          (is (true? (get-in attempts [:attempts 0 :recovered])))
          (is (= [3 0 1] ((juxt :failed_attempts :pending :recovered) issues)))
          (is (= [{:name "A.mov" :stage "video_proxy"}] (:active picked)))
          (doseq [{:keys [result]} (take 6 replies)]
            (is (false? (:isError result)))
            (is (= (:structuredContent result) (json/parse-string (get-in result [:content 0 :text]) true))))
          (is (= [-32602 -32602] (mapv #(get-in % [:error :code]) (drop 6 replies))))
          (is (= (repeat 6 {:action "activity"}) @calls)))))))

(deftest invalid-requests-and-malformed-input-do-not-stop-stdio
  (let [[_ parse invalid unknown trailing ping]
        (session [] [hello "{" (request nil "tools/list" {}) (request 3 "shell" {}) "{}{}" (request 4 "ping" {})])]
    (is (= [-32700 -32600 -32601 -32700] (mapv #(get-in % [:error :code]) [parse invalid unknown trailing])))
    (is (= {} (:result ping)))))
