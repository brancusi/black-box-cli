(ns black-box-cli.backfill-agent-test
  "Invented catalog answers and typed requests only. Local CLI and MCP share these handlers."
  (:require
   [black-box-cli.app :as app]
   [black-box-cli.backfill-input :as input]
   [black-box-cli.meta :as meta]
   [black-box-cli.support :as s]
   [cheshire.core :as json]
   [clojure.string :as str]
   [clojure.test :refer [deftest is]]))

(def ^:private digest (apply str (repeat 64 "b")))
(def ^:private month [{:month "2026-09"}])
(def ^:private card {:id "22222222-aaaa-aaaa-aaaa-222222222222" :selection month :kinds ["video"] :steps ["video_proxy"]})
(def ^:private pair [card (assoc card :steps ["video_proxy" "transcript"] :id (str (random-uuid)))])
(def ^:private totals {:total 4 :eligible 4 :ready 2 :missing 1 :verify 1 :matched 1 :conditional 0
                       :away 0 :excluded 0 :queued 1 :blocked 0})
(def ^:private page
  {:source "server catalog" :coverage "partial" :scans [{:month "2026-09" :scanned_at "2026-10-07T00:00:00Z"}]
   :unscanned ["2026-10"] :files 4 :matched_files 1 :summary totals :steps [(assoc totals :step "video_proxy")]
   :snapshot digest :offset 0 :total 1 :group "file" :state "missing" :kinds ["video"]
   :rows [{:id "id1" :name "One.mp4" :kind "video" :state "missing" :reason "absent" :step "video_proxy"
           :date "2026-09-14" :queued true :blocked false :hold nil :needs ["catalog"]}]})

(defn- response [{:keys [action cards offset]}]
  (let [plans (mapv (fn [c] {:card (:id c) :state "planned" :work 1 :steps [] :jobs [{:name "One.mp4"}]}) cards)]
    (case action
      "gaps" page
      "months" {:months [{:month "2026-09" :scanned true :files 4 :steps []} {:month "2026-10" :scanned false}]
                :cap_usd 8 :spent_today_usd 1.2 :queue []}
      "drafts" {:cards pair}
      "draft" (first plans)
      "edit" (if (seq cards) (first plans) {:cards [card]})
      "stage" {:state "staged" :plans plans :confirm digest}
      "submit" {:state "queued" :plans plans :wake true}
      "files" {:card (:id (last cards)) :offset offset :job_count 41 :jobs [{:name "One.mp4" :covered ["video_proxy"]}]}
      (throw (ex-info "Unexpected request" {})))))

(defn- ask [calls]
  (fn [_ args stdin]
    (is (= ["backfill" "request"] args))
    (let [body (json/parse-string stdin true)]
      (swap! calls conj body)
      [(response body) nil])))

(defn- run [stdin & args]
  (let [r (s/cli* {:stdin stdin} (concat ["--format" "json" "backfill"] args))]
    (assoc (json/parse-string (:out r) true) :exit (:exit r))))

(deftest empty-recordings-are-excluded-with-a-specific-reason
  (let [file (assoc (first (:rows page)) :step "transcript" :state "excluded" :reason "empty_audio"
                    :queued false :needs [])
        counts (assoc totals :total 1 :eligible 0 :ready 0 :missing 0 :verify 0 :queued 0 :excluded 1)]
    (with-redefs [app/ask (fn [_ _ wire]
                            (is (= {:action "gaps" :steps ["transcript"] :group "file" :state "excluded"}
                                   (json/parse-string wire true)))
                            [(assoc page :rows [file] :state "excluded" :files 1 :summary counts
                                    :steps [(assoc counts :step "transcript")]) nil])]
      (let [report (run nil "gaps" "--steps" "transcript" "--group" "file" "--state" "excluded")]
        (is (= "empty_audio" (get-in report [:rows 0 :reason])))
        (is (= [1 0] ((juxt :excluded :missing) (:summary report))))))))

(deftest interrupted-writes-suggest-checking-the-right-receipt
  (let [calls (atom [])
        problem {:code "engine_unavailable" :message "The server could not answer. Server log ref ABC123."}]
    (with-redefs [app/ask (fn [_ _ wire]
                            (swap! calls conj (:action (json/parse-string wire true)))
                            [nil problem])]
      (doseq [[args advice] [[["queue" "--month" "2026-09" "--steps" "video_proxy" "--confirm" digest] "backfill status"]
                             [["submit" "--cards" "-" "--confirm" digest] "backfill status"]
                             [["stage" "--month" "2026-09" "--steps" "video_proxy"] "backfill staged"]
                             [["edit" "--id" (:id card) "--operation" "earlier"] "backfill staged"]
                             [["status" "--view" "issues"] "backfill.request.failed"]]]
        (let [result (apply run (json/generate-string [card]) args)]
          (is (= 1 (:exit result)))
          (is (= problem (:error result)))
          (is (some #(str/includes? % advice) (:help result)))))
      (is (= ["queue" "submit" "draft" "edit" "activity"] @calls)))))

(deftest gap-report-preserves-the-difference-between-files-and-rows
  (let [calls (atom [])
        args ["gaps" "--month" "2026-09" "--month" "2026-10" "--group" "file" "--state" "missing"
              "--steps" "video_proxy" "--kinds" "video" "--limit" "1" "--snapshot" digest]]
    (with-redefs [app/ask (ask calls) meta/locate (fn [_] (throw (ex-info "no media discovery" {})))]
      (let [result (apply run nil (concat args ["--fields" "name,queued"]))]
        (is (= [0 4 1 1 1 totals] ((juxt :exit :files :matched_files :total :shown :summary) result)))
        (is (= [{:name "One.mp4" :queued true}] (:rows result)))
        (is (= ["2026-10"] (:unscanned result)))
        (is (= "2026-10-07T00:00:00Z" (:oldest_scan result)))
        (is (= {:action "gaps" :selection (conj month {:month "2026-10"}) :group "file" :state "missing"
                :steps ["video_proxy"] :kinds ["video"] :limit 1 :snapshot digest} (first @calls))))
      (is (= (:rows page) (:rows (apply run nil (conj args "--full")))))
      (let [result (run nil "months" "--month" "2026-09" "--month" "2026-11" "--full")]
        (is (= ["2026-11"] (:absent result)))
        (is (= 8 (:cap_usd result)))
        (is (= [] (get-in result [:months 0 :steps])))
        (is (= [true true] ((juxt :cached :split) (last @calls)))))
      (run nil "gaps" "--steps" "all" "--group" "file" "--state" "missing")
      (is (= input/steps (:steps (last @calls)))))))

(deftest empty-and-malformed-reports-never-imply-success
  (with-redefs [app/ask (fn [& _] [{:rows []} nil])]
    (is (= "bad-reply" (get-in (run nil "gaps") [:error :code]))))
  (with-redefs [app/ask (fn [& _] [(assoc page :coverage "unknown" :scans [] :rows [] :total 0) nil])]
    (let [r (run nil "gaps" "--group" "file" "--state" "missing")]
      (is (= [0 "unknown" 0 []] ((juxt :exit :coverage :total :rows) r)))
      (is (some #(str/includes? % "unknown") (:help r))))))

(deftest cards-keep-identities-and-order-until-a-separate-confirmation
  (let [calls (atom [])]
    (with-redefs [app/ask (ask calls)]
      (let [one (run nil "stage" "--month" "2026-09" "--kinds" "video" "--steps" "video_proxy" "--id" (:id card))]
        (is (= {:action "draft" :cards [card]} (last @calls)))
        (is (= [0 "staged" card nil] ((juxt :exit :state :card :confirm) one))))
      (is (= pair (:cards (run nil "staged"))))
      (let [preview (run nil "review" "--staged" "--full")]
        (is (= [pair digest 2] ((juxt :cards :confirm :total) preview)))
        (is (= "One.mp4" (get-in preview [:plans 1 :jobs 0 :name])))
        (is (= {:action "stage" :cards pair :cached true} (last @calls))))
      (let [file-page (run nil "files" "--staged" "--offset" "40")]
        (is (= ["video_proxy"] (get-in file-page [:jobs 0 :covered])))
        (is (= {:action "files" :cards pair :offset 40 :cached true} (last @calls))))
      (let [cards (mapv #(dissoc % :id) pair)
            batch (run (str (json/generate-string cards) "\n") "review" "--cards" "-")]
        (is (= [0 2] ((juxt :exit :total) batch)))
        (is (apply distinct? (map :id (:cards batch))))
        (is (not-any? #(contains? #{"queue" "submit" "scan"} (:action %)) @calls))
        (is (= "queued" (:state (run (json/generate-string (:cards batch)) "submit" "--cards" "-" "--confirm" digest))))
        (is (= {:action "submit" :cards (:cards batch) :confirm digest} (last @calls))))
      (is (= "queued" (:state (run nil "submit" "--staged" "--confirm" digest))))
      (is (= {:action "submit" :cards pair :confirm digest} (last @calls))))))

(deftest edits-address-exactly-one-local-draft
  (let [calls (atom [])]
    (with-redefs [app/ask (ask calls)]
      (doseq [operation ["remove" "earlier" "later"]]
        (is (= [card] (:cards (run nil "edit" "--id" (:id card) "--operation" operation))))
        (is (= {:action "edit" :target (:id card) :operation operation} (last @calls))))
      (let [updated (run nil "edit" "--id" (:id card) "--operation" "replace" "--month" "2026-09" "--steps" "voices")]
        (is (= ["voices"] (get-in updated [:card :steps])))
        (is (not= (:id card) (get-in updated [:card :id])))
        (is (= (:id card) (:target (last @calls)))))
      (is (= 2 (:exit (run nil "edit" "--id" (:id card) "--operation" "replace"))))
      (is (= 2 (:exit (run nil "edit" "--id" (:id card) "--operation" "remove" "--steps" "voices"))))
      (is (= 4 (count @calls))))))

(deftest reject-ambiguous-or-invalid-input-before-ipc
  (let [calls (atom [])]
    (with-redefs [app/ask (ask calls)]
      (doseq [args [["gaps" "--state" "unknown"] ["gaps" "--limit" "0"] ["gaps" "--offset" "-1"]
                    ["gaps" "--limit" "101"] ["gaps" "--group" "source"] ["gaps" "--snapshot" "old"]
                    ["gaps" "--steps" "all,metadata"] ["gaps" "--steps" "proxy"] ["gaps" "--month" "2026-15"]
                    ["stage" "--month" "2026-09" "--steps" "video_proxy" "--id" "bad"]
                    ["stage" "--month" "2026-09" "--steps" "proxy"] ["review"] ["review" "--cards" "/no"]
                    ["files" "--staged" "--steps" "audio_copy"] ["review" "--staged" "--cards" "-"]
                    ["submit" "--staged"] ["submit" "--staged" "--confirm" "wrong"]]]
        (is (= 2 (:exit (apply run nil args))) args))
      (doseq [cards [[] [card card] [(assoc card :path "/no")] [(assoc card :selection [{:month "2026-09" :days []}])]
                     [(assoc card :selection [{:month "2026-02" :days ["29"]}])] [(assoc card :steps ["proxy"])]
                     [(assoc card :id nil)] [(assoc card :kinds [])] [(assoc card :steps ["transcript" "transcript"])]]]
        (is (= 2 (:exit (run (json/generate-string cards) "review" "--cards" "-"))) cards))
      (doseq [stdin ["[]" "null" "][" (str (json/generate-string pair) "[]")]]
        (is (= 2 (:exit (run stdin "review" "--cards" "-")))))
      (is (= 2 (:exit (run (json/generate-string [(dissoc card :id)]) "submit" "--cards" "-" "--confirm" digest))))
      (is (= "unknown-field" (get-in (run nil "gaps" "--fields" "path") [:error :code])))
      (is (empty? @calls)))))
