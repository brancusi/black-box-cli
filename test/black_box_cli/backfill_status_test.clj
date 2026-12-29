(ns black-box-cli.backfill-status-test
  "Activity fixtures from different generations of the app. Never contact a real editor."
  (:require
   [black-box-cli.app :as app]
   [black-box-cli.meta :as meta]
   [black-box-cli.support :as s]
   [cheshire.core :as json]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

(def ^:private now "2026-09-18T12:00:00Z")
(def ^:private progress
  {:live true :files 12 :left 5 :checked_at now :waiting {}
   :stages [{:id "video_proxy" :total 8 :done 4 :skipped 1 :conditional 0}
            {:id "translation" :total 9 :done 2 :skipped 3 :empty_audio 2 :conditional 3 :awaiting_transcript 1}]})
(def ^:private file
  {:name "Quarry.mov" :id "clip-a" :steps ["video_proxy" "transcript"] :event "proxy.start"
   :assigned_at "2026-09-18T11:55:00Z" :ready ["catalog"]
   :detail {:phase "encode" :started_at "2026-09-18T11:56:00Z" :updated_at "2026-09-18T11:59:56Z"
            :unit "seconds" :value 90 :total 120 :speed 1.5}})
(def ^:private report
  {:checked_at now :installed true
   :worker {:running true :month "2026-09" :key "b" :unit "files" :done_now 3 :todo 6 :failures 4
            :active [file {:name "Kiln.wav" :steps ["translation"] :event "backfill.step.translation"
                           :detail {:phase "detect_speech" :updated_at "2026-09-18T11:50:00Z"}}]}
   :queue [{:month "2026-09" :key "a" :card "first" :steps ["video_proxy"]
            :progress (assoc progress :live false :left 2)}
           {:month "2026-09" :key "b" :card "second" :steps ["video_proxy" "translation"] :progress progress}
           {:month "2026-10" :key "c" :steps ["photo_proxy"]}]
   :fileflows {:state "online" :running 1 :queued 3 :failed 0 :limited true :active [{:name "Other.mov"}]}})

(defn- run [response & args]
  (let [requests (atom [])]
    (with-redefs [meta/locate (fn [_] (throw (ex-info "unexpected media discovery" {})))
                  app/ask (fn [_ cmd body]
                            (is (= ["backfill" "request"] cmd))
                            (swap! requests conj (json/parse-string body true))
                            [response nil])]
      (let [{:keys [exit out]} (s/cli* {} (into ["backfill" "status" "--format" "json"] args))
            result (json/parse-string out true)
            rejected? (#{"unknown-field" "usage"} (get-in result [:error :code]))]
        (is (= (if rejected? [] [{:action "activity"}]) @requests))
        (assoc result :exit exit)))))

(deftest live-files-use-checked-results-and-server-time
  (let [{:keys [current fileflows active total]} (run report "--view" "active")
        [video audio] active]
    (is (= 2 total))
    (is (= ["b" "second" 7 12 5 3 6] ((juxt :key :card :finished :files :left :attempted :pass_total) current)))
    (is (= [1 true] ((juxt :running :limited) fileflows)))
    (is (= ["video_proxy" "encode" 75 20 300 4 false]
           ((juxt :stage :phase :percent :eta_s :elapsed_s :update_age_s :quiet) video)))
    (is (= ["translation" "detect_speech" nil nil 600 true]
           ((juxt :stage :phase :percent :eta_s :update_age_s :quiet) audio))))
  (let [one #(-> (assoc-in report [:worker :active] [%]) (run "--view" "active" "--full") :active first)]
    (testing "no early 100%, no ETA from quiet or missing reports"
      (is (= [99 true nil] ((juxt :percent :quiet :eta_s)
                            (one (update file :detail assoc :value 119.99 :updated_at "2026-09-18T11:58:30Z")))))
      (is (= [nil nil nil] ((juxt :percent :quiet :eta_s) (one {:name "Still.mov" :steps ["transcript"]}))))
      (is (= [nil nil] ((juxt :percent :eta_s) (one (update file :detail dissoc :total)))))
      (is (= [nil nil nil] ((juxt :elapsed_s :update_age_s :eta_s)
                            (one (-> file (assoc :assigned_at "unknown") (assoc-in [:detail :updated_at] "unknown")))))))
    (is (= ["catalog"] (:ready (one file))))
    (is (= "audio_copy" (:stage (one {:event "backfill.step.proxy" :steps ["audio_copy"]}))))
    (is (nil? (:stage (one {:steps ["video_proxy" "transcript"]})))))
  (is (= [0 [] nil] ((juxt :total :active :current) (run (assoc-in report [:worker :running] false) "--view" "active"))))
  (is (nil? (get-in (run (assoc-in report [:queue 1 :progress :live] false) "--view" "active") [:current :finished])))
  (is (nil? (get-in (run (assoc-in report [:worker :key] "no-match") "--view" "active") [:current :finished]))))

(deftest stage-counts-do-not-double-count-subsets
  (let [{:keys [stages without_stages total]} (run report "--view" "stages")]
    (is (= [4 1] [total without_stages]))
    (is (= [0 0 1 1] (mapv :active stages)))
    (is (= ["b" "translation" 9 2 3 2 5 4 3 1]
           ((juxt :key :stage :total :done :skipped :empty_audio :resolved :remaining :conditional :awaiting_transcript)
            (last stages)))))
  (is (= [{:name "Quarry.mov" :percent 75} {:name "Kiln.wav" :percent nil}]
         (:active (run report "--view" "active" "--fields" "name,percent"))))
  (let [photo (assoc report :worker {:running true :unit "photo steps" :active [{:name "2026-10" :steps ["photo_proxy"]}]})]
    (is (= "photo_proxy" (get-in (run photo "--view" "active") [:active 0 :stage])))))

(deftest measured-phases-and-event-only-workers
  (let [files (fn [items] (:active (run (assoc-in report [:worker :active] items) "--view" "active" "--full")))
        detail #(assoc file :detail (merge (:detail file) %))
        rows (files [(detail {:phase "hash" :unit "bytes" :value 128 :total 256})
                     (detail {:phase "translate" :unit "lines" :value 1 :total 1})
                     (detail {:phase "detect_language" :unit "windows" :value 2 :total 3})
                     (detail {:unit "unknown"}) (detail {:value 0}) (detail {:total 0})
                     (detail {:speed 0}) (detail {:speed 0.00001})
                     {:event "hash.start" :at "2026-09-18T11:59:00.250Z"}
                     {:event "transcribe.retry" :at "2026-09-18T12:00:01Z"}])]
    (is (= ["catalog" "translation" "translation"] (mapv :stage (take 3 rows))))
    (is (= [50 100 66 nil nil nil 75 75 nil nil] (mapv :percent rows)))
    (is (every? nil? (map :eta_s rows)))
    (is (= [["catalog" 59] ["transcript" 0]] (mapv (juxt :stage :update_age_s) (take-last 2 rows))))))

(deftest full-history-keeps-receipts-separate
  (let [completed {:key "old" :month "2026-09" :finished_at now :outcome "done"
                   :stages [{:id "video_proxy" :done 2 :total 2 :skipped 0 :conditional 0}]
                   :issues {:pending 0 :recovered 1 :items [{:state "recovered" :name "B.wav"}]}}
        activity (assoc report :recent (conj (vec (repeat 5 (assoc completed :outcome "removed"))) completed))
        stages (:stages (run activity "--view" "stages" "--full"))
        issues (run activity "--view" "issues" "--full")]
    (is (= 5 (count (:recent (run activity "--view" "queue")))))
    (is (= 6 (count (:recent (run activity "--full")))))
    (is (= 4 (:total (run activity "--view" "stages"))))
    (is (= 5 (count stages)))
    (is (= ["recent" "old" 0 0 now] ((juxt :source :key :active :remaining :finished_at) (last stages))))
    (is (= [1 1] ((juxt :recovered :shown) issues)))
    (is (= ["old" 1 nil] ((juxt :key :recovered :items) (first (:summaries issues)))))))

(deftest failures-retries-and-recovery
  (let [item {:id "a1" :name "A.wav" :state "limited" :stage "transcript" :reason "Timed out."
              :retry_after "2026-09-19T11:30:00Z" :exit_code 1 :at now :left ["transcript"]}
        recovery {:stage "photo_proxy" :state "recovered" :reason "Interrupted." :at now :exit_code 1 :left []}
        completed {:key "old" :month "2026-08" :outcome "done" :finished_at now
                   :issues {:pending 0 :recovered 1 :items [recovery]}}
        activity (-> report
                     (assoc :recent [completed (assoc completed :key "removed" :outcome "removed")])
                     (assoc-in [:queue 0 :progress :issues] {:pending 6 :recovered 2 :items [item]})
                     (assoc-in [:worker :recent_attempts] [{:name "B.mov" :state "finished" :recovered true :left []}]))
        {:keys [pending recovered total shown issues failed_attempts]} (run activity "--view" "issues")]
    (is (= [6 3 9 2 4] [pending recovered total shown failed_attempts]))
    (is (= ["queue" "recent"] (mapv :source issues)))
    (is (= ["a" "limited" (:retry_after item) "Timed out."] ((juxt :key :state :retry_after :reason) (first issues))))
    (is (= [nil "photo_proxy" "recovered"] ((juxt :name :stage :state) (last issues))))
    (is (= [{:state "finished" :recovered true}] (:attempts (run activity "--view" "attempts" "--fields" "state,recovered"))))
    (is (= (:worker activity) (:worker (run activity "--full"))))
    (is (= (:queue activity) (mapv #(select-keys % [:month :key :card :steps :progress])
                                   (map #(into {} (filter (comp some? val) %)) (:queue (run activity "--full"))))))))

(deftest old-and-empty-activity-and-bad-options
  (doseq [view ["issues" "stages" "active" "attempts"]]
    (is (= [0 0 []] ((juxt :exit :total (keyword view)) (run {:queue []} "--view" view))))
    (is (= "unknown-field" (get-in (run {:queue []} "--view" view "--fields" "bogus") [:error :code]))))
  (is (= 2 (:exit (run report "--view" "retry"))))
  (is (= 2 (:exit (run report "--view" "active" "--view" "issues"))))
  (let [legacy (run {:worker {:failures 4 :failed true} :queue [{:month "2026-02"}]} "--view" "issues")]
    (is (= [4 0 []] ((juxt :failed_attempts :total :issues) legacy)))
    (is (some #(str/includes? % "attempts") (:help legacy)))))

(deftest malformed-reports-do-not-look-like-an-empty-queue
  (doseq [[view data] [["queue" {}] ["active" (assoc-in report [:worker :active] ["bad"])]
                       ["attempts" (assoc-in report [:worker :recent_attempts] {})]
                       ["stages" (assoc-in report [:queue 0 :progress :stages 0 :done] 9)]
                       ["issues" (assoc-in report [:queue 0 :progress :issues] {:pending -1})]]]
    (is (= "bad-reply" (get-in (run data "--view" view) [:error :code])))))
