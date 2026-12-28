(ns black-box-cli.timeline
  "`blackbox online --timeline`: the timeline open in Resolve, built from proxies (`online --proxies`, or the review
  page's Import away from the NAS), onlined in place. Resolve says which of its clips are proxies from media_meta and
  which frames of them every timeline in the project uses; away from the NAS, Black Box Source sends those parts of
  the originals (through Black Box, as `online` asks for an edit's); then each proxy clip is linked to its original
  at /VideoSource/<path> (Resolve's LinkFullResolutionMedia): in every timeline it's used in, the clip becomes the
  original, its proxy kept as its proxy. At the office /VideoSource is the NAS: only the link. A clip that's
  already an original is left as it is; one from elsewhere (the editor's own media) too. A recorder is never fetched:
  it's linked to /AssetSource/<path> (media_meta's exact copy of the whole WAV away from the NAS, the NAS at the
  office), one left at a partial /VideoSource by an older online too.

  Run again after the editor adds clips from proxies: only those are fetched (Black Box keeps what each partial
  original already holds) and linked."
  (:require
   [babashka.fs :as fs]
   [black-box-cli.cutlist :as cutlist]
   [black-box-cli.cuts :as cuts]
   [black-box-cli.index :as index]
   [black-box-cli.out :as out]
   [black-box-cli.remote :as remote]
   [black-box-cli.resolve :as resolve]
   [black-box-cli.tc :as tc]
   [cheshire.core :as json]
   [clojure.string :as str]))

(def ^:private video-source "/VideoSource/")
(def ^:private asset-source "/AssetSource/")

(defn- try-resolve
  "resolve_timeline.py on `plan`: [answer error]."
  [env plan]
  (let [f (fs/create-temp-file {:prefix "blackbox-timeline-" :suffix ".json"})]
    (try
      (spit (str f) (json/generate-string plan))
      (resolve/run-script! env "resolve_timeline.py" (str f))
      (finally (fs/delete-if-exists f)))))

(defn- ask-resolve!
  "resolve_timeline.py on `plan`: its answer, or the command stops with Resolve's error."
  [env plan]
  (let [[res err] (try-resolve env plan)]
    (when err
      (out/fail! (:code err) (str "Resolve: " (:message err))
                 {:help (case (:code err)
                          "resolve-not-running" ["Open the project and the timeline in DaVinci Resolve, then run this again"]
                          "no-timeline" ["Open the timeline to online in Resolve, then run this again"]
                          "other-project" ["Open that project in Resolve again, then run this again: what came is kept"]
                          ["Run it again; if it keeps failing, tell the owner what it says"])}))
    res))

(defn ready-rels
  "The files whose every part of a request's `pieces` is on this Mac."
  [pieces]
  (into #{} (keep (fn [[rel ps]] (when (every? #(= "done" (:state %)) ps) rel))) (group-by :rel pieces)))

(defn parts-note
  "Why a request has the parts it has: this timeline's clips, and what other timelines use of the same files."
  [parts files elsewhere]
  (str parts " part" (when (not= 1 parts) "s") " of " files " file" (when (not= 1 files) "s") ": this timeline's clips"
       (when (seq elsewhere)
         (str ", and what " (count elsewhere) " other timeline" (when (next elsewhere) "s")
              " use" (when-not (next elsewhere) "s") " of the same files (a clip linked to its original is the original in every timeline)"))))

(defn source-of
  "What a clip's file is to the archive: {:as :proxy :rel} for a proxy in media_meta (<rel>.proxy.mp4, or a
  recorder's whole WAV at <rel>), {:as :original :rel} for an original at /VideoSource/<rel>, or nil (the editor's
  own media, or an original at another path). /AssetSource/<rel> is an original too (a recorder's, linked there)."
  [proxy-roots path]
  (let [path (str path)]
    (or (some (fn [root]
                (when (str/starts-with? path root)
                  {:as :proxy :rel (str/replace (subs path (count root)) #"\.proxy\.(?:mp4|mov)$" "")}))
              proxy-roots)
        (when (str/starts-with? path video-source)
          {:as :original :rel (subs path (count video-source))})
        (when (str/starts-with? path asset-source)
          {:as :original :rel (subs path (count asset-source))}))))

(defn- fps-of [s] (some-> (re-find #"[0-9]+(?:\.[0-9]+)?" (str s)) parse-double))

(defn wanted
  "The parts of the originals the `uses` of proxy `clips` need ({clip-id {:rel :fps}}), with `pre` and `post` seconds
  around each, merged per file where they meet: [{:rel :in :out}], by file, then in."
  [clips uses pre post]
  (->> uses
       (keep (fn [{:keys [clip from to]}]
               (when-let [{:keys [rel fps]} (clips clip)]
                 (when (and fps (pos? fps) from to)
                   {:rel rel
                    :in (tc/round-to (max 0.0 (- (/ (double from) fps) pre)) 3)
                    :out (tc/round-to (+ (/ (double to) fps) post) 3)}))))
       (group-by :rel)
       (sort-by key)
       (mapcat (fn [[rel parts]]
                 (reduce (fn [acc {:keys [in out]}]
                           (let [prev (peek acc)]
                             (if (and prev (<= in (:out prev)))
                               (conj (pop acc) (assoc prev :out (max out (:out prev))))
                               (conj acc (array-map :rel rel :in in :out out)))))
                         [] (sort-by :in parts))))
       vec))

(defn- fetch!
  "Away from the NAS: the parts `want`ed, from Black Box Source, waited for (`on-status` hears each status, `note`
  goes to Black Box's panel). The request's result, or the command stops with what to do."
  [{:keys [env opts] :as ctx} here folder title want note on-status]
  (when-not (:connected here)
    (out/fail! "not_connected" (str "this Mac is away from the NAS (/VideoSource is " (:folder here)
                                    ") and isn't connected to Black Box Source, which sends the originals")
               {:help (remote/help-for "not_connected")}))
  (let [minutes (or (:timeout opts) 60)
        poll-ms (long (* 1000 (or (some-> (get env "BLACKBOX_REMOTE_POLL_S") parse-double) 10.0)))
        n (some-> (:notice ctx) (reset! {:id (str "online-" (cuts/stamp)) :title title :last "Link" :note note}))
        r (remote/fetch! env folder title want {:poll-ms poll-ms :deadline (+ (System/currentTimeMillis) (* 60000 minutes))
                                                :say out/note! :notice n :on-status on-status})]
    (when-let [e (:error r)]
      (out/fail! (:code e) (str "Black Box Source: " (:message e) "; nothing was linked") {:help (remote/help-for (:code e))}))
    (when-not (:over r)
      (out/fail! "still-fetching" (str "the originals are still coming from Black Box Source (" (remote/progress (:pieces r))
                                       " after " minutes "m); nothing was linked yet")
                 {:help ["Run `blackbox online --timeline` again (in the background) with the timeline open: it waits for the same request"
                         (str "Run `BlackBox --cli remote status " (:request r) "` to see how it's going")]}))
    r))

(defn online-cmd
  "`blackbox online --timeline`."
  [{:keys [env opts] :as ctx}]
  (let [meta (str (:meta ctx))
        proxy-roots (distinct (for [m [meta (str (fs/canonicalize meta))]] (str (fs/path m "proxies") "/")))
        here (remote/checked-where env)
        {:keys [project project_id timeline timeline_id clips uses]} (ask-resolve! env {:mode "read"})
        sources (into {} (keep (fn [c] (when-let [s (source-of proxy-roots (:path c))]
                                         [(:clip c) (assoc s :name (:name c) :fps (fps-of (:fps c)) :path (:path c))]))
                               clips))
        ;; Recorders (sound only) are linked to /AssetSource/<rel>, never fetched: their copy in media_meta is the
        ;; original's every byte, and /AssetSource plays it whole on any Mac (the NAS at the office). A recorder left
        ;; at /VideoSource by an older online (a partial original: silent where nothing was fetched) moves there too.
        recorders (if (:asset-source here)
                    (into {} (filter (fn [[_ s]] (and (not (resolve/video? s))
                                                      (not= (:path s) (remote/asset-path here (:rel s))))))
                          sources)
                    {})
        proxies (into {} (filter #(and (= :proxy (:as (val %))) (not (recorders (key %))))) sources)
        here-uses (filter :here uses)
        elsewhere (distinct (keep #(when (and (not (:here %)) (or (proxies (:clip %)) (recorders (:clip %)))) (:timeline %)) uses))
        want (wanted proxies uses (cutlist/parse-time (:pre opts)) (cutlist/parse-time (:post opts)))
        files (count (distinct (map :rel want)))
        head [:project project
              :timeline timeline
              :clips (str (+ (count proxies) (count recorders)) " proxies to online, "
                          (count (filter #(and (= :original (:as (val %))) (not (recorders (key %)))) sources)) " already originals, "
                          (- (count (distinct (map :clip here-uses))) (count sources)) " not from the archive")
              :also_in (if (seq elsewhere) (vec elsewhere) "no other timeline")]]
    (when (and (empty? proxies) (empty? recorders))
      (out/fail! "nothing-to-online" (str "the timeline \"" timeline "\" has no clips from proxies in media_meta")
                 {:help ["Import clips as proxies first: the review page's Import away from the NAS, or `blackbox online <edit> --proxies`"]}))
    (if (:dry-run opts)
      [(apply array-map (concat head [:remote (if (:remote? here)
                                                (str "away from the NAS: " files " file" (when (not= 1 files) "s") " (" (count want)
                                                     " parts) would come from Black Box Source"
                                                     (when-not (:connected here) " (but this Mac isn't connected to it)"))
                                                "at the office: the originals are on the NAS, nothing to fetch")
                                      :linked "nothing (--dry-run)"]))
       ["Run the same without --dry-run (in the background: away from the NAS it waits for the originals)"]]
      (let [folder (fs/create-dirs (fs/path (:timelines (index/paths ctx))
                                            (str (cuts/slug timeline) "-" (cuts/slug (subs (str timeline_id) 0 (min 8 (count (str timeline_id))))))))
            started (System/currentTimeMillis)
            fetching? (and (:remote? here) (seq want))
            where-plan {:project project_id :project_name project :timeline timeline_id :timeline_name timeline}
            ;; still proxies: Yellow (where the editor gave no colour); each turns Green when it's linked
            _ (when fetching?
                (try-resolve env (assoc where-plan :mode "mark" :clips (vec (concat (keys proxies) (keys recorders))))))
            note (parts-note (count want) files elsewhere)
            ;; each file's clips are linked as soon as all its parts are here (while /VideoSource points here)
            early (atom {:linked [] :already [] :done #{}})
            on-status (fn [id st]
                        (let [ready (ready-rels (:pieces st))
                              now (for [[cid {:keys [rel]}] proxies :when (and (ready rel) (not ((:done @early) cid)))]
                                    (array-map :clip cid :path (str video-source rel)))]
                          (when (and (seq now) (:switched? (remote/where env)))
                            (let [[res err] (try-resolve env (assoc where-plan :mode "link" :links (vec now)))]
                              (when-not err
                                (swap! early #(-> %
                                                  (update :linked into (:linked res))
                                                  (update :already into (:already res))
                                                  (update :done into (concat (:linked res) (:already res)))))
                                (let [k (count (:done @early))]
                                  (remote/notice! env (some-> (:notice ctx) deref
                                                              (assoc :step "waiting" :request id
                                                                     :note (str note " · " k " of " (count proxies) " clip"
                                                                                (when (not= 1 (count proxies)) "s")
                                                                                (if (= 1 k) " plays" " play")
                                                                                " the originals already (green in Resolve)"))))))))))
            got (when fetching? (fetch! ctx here folder timeline want note on-status))
            n (some-> (:notice ctx) deref)
            failed (set (keep #(when (#{"failed" "cancelled"} (:state %)) (:rel %)) (:pieces got)))
            _ (when (and got (not (:switched? (remote/where env)))) ; the clips are here, not yet where /VideoSource points
                (out/fail! "video-source-not-switched"
                           "the originals are on this Mac, but /VideoSource doesn't point at them yet (Black Box switches it only while Resolve is closed); nothing was linked"
                           {:help ["Quit Resolve, wait a moment, open the project and the timeline again, then run this again: nothing is fetched twice"]}))
            links (vec (concat (for [[id {:keys [rel]}] proxies :when (not (or (failed rel) ((:done @early) id)))]
                                 (array-map :clip id :path (str video-source rel)))
                               (for [[id {:keys [rel]}] recorders]
                                 (array-map :clip id :path (remote/asset-path here rel)))))
            _ (remote/notice! env (when n (assoc n :step "linking" :request (:request got)
                                                 :detail (str "Linking " (count links) " clip" (when (not= 1 (count links)) "s") " in Resolve"))))
            res (-> (ask-resolve! env (assoc where-plan :mode "link" :links links))
                    (update :linked #(vec (concat (:linked @early) %)))
                    (update :already #(vec (concat (:already @early) %))))
            names (fn [ids] (mapv #(:name (or (proxies %) (recorders %))) ids))
            not-linked (concat (:failed res) (:not_found res))
            linked (+ (count (:linked res)) (count (:already res)))
            secs (quot (- (System/currentTimeMillis) started) 1000)
            _ (when n
                (remote/notice! env (assoc n :step "done" :show true :request (:request got)
                                           :state (if (seq not-linked) "failed" "done")
                                           :detail (if (seq not-linked)
                                                     (str "Linked " linked " of " (+ linked (count not-linked)) " clips; "
                                                          (count not-linked) " didn't come: run it again")
                                                     (str "Plays the originals · " linked " clip" (when (not= 1 linked) "s") ", "
                                                          (remote/size (reduce + 0 (keep :bytes (:pieces got)))) " in "
                                                          (if (< secs 60) (str secs " s") (str (Math/round (/ secs 60.0)) " min"))))))
                (reset! (:notice ctx) nil))]
        [(apply array-map
                (concat head
                        [:remote (cond got (str (count (:pieces got)) " part" (when (not= 1 (count (:pieces got))) "s") " from Black Box Source (request "
                                                (:request got) (when (:reused got) ", asked for before") "): " (:state got) ", "
                                                (remote/progress (:pieces got)))
                                       (:remote? here) "nothing to fetch"
                                       :else "at the office: the originals are on the NAS")
                         :linked (count (:linked res))
                         :already_linked (count (:already res))
                         :not_linked (if (seq not-linked) (names not-linked) "none")
                         :not_fetched (if (seq failed) (vec (sort failed)) "none")]))
         (cond-> []
           (seq (:linked res))
           (conj (str "The timeline \"" timeline "\" plays the originals now (each clip's proxy kept as its proxy"
                      (when (seq elsewhere) (str ", in " (count elsewhere) " other timeline" (when (next elsewhere) "s") " too")) ")"))
           (seq not-linked)
           (conj (str "Resolve didn't link " (count not-linked) " clip" (when (next not-linked) "s")
                      (if (:remote? here) ": its original isn't on this Mac (see not_fetched)" ": is the NAS mounted?")))
           true
           (conj "Run it again after adding clips from proxies: only those are fetched and linked"))]))))
