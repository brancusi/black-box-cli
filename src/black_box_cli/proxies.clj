(ns black-box-cli.proxies
  "The proxy inventory on this Mac. Count directory entries only, without reading file contents or following links.
  This is a sync diagnostic, never evidence that an original or a server job is missing."
  (:require
   [babashka.fs :as fs]
   [babashka.process :as process]
   [black-box-cli.out :as out]
   [clojure.string :as str])
  (:import
   (java.time LocalDate)))

(defn root
  "Only the proxies tree of a local media_meta. find's default -P keeps links below it out of the walk."
  [meta]
  (let [p (fs/normalize (fs/absolutize (fs/path meta "proxies")))]
    (when (and (not (re-find #"(?i)^/(Volumes|VideoSource|AssetSource)(/|$)" (str p)))
               (not (fs/sym-link? meta)) (not (fs/sym-link? p)) (fs/directory? p))
      p)))

(defn- kind [rel]
  (let [s (str/lower-case rel)]
    (cond
      (re-find #"\.proxy\.(mp4|mov)$" s) "video"
      (str/ends-with? s ".proxy.jpg") "photo"
      (re-find #"\.(wav|aif|aiff|mp3|m4a|aac|flac|bwf)$" s) "audio")))

(defn- date-of
  "Both YYYY/MM/DD and YYYY/M-YYYY/M-DD-YYYY, plus loose files, as the server groups them."
  [rel]
  (let [[_ y m my folder] (re-find #"^[^/]+/(\d{4})/(\d{1,2})(?:-(\d{4}))?/(?:([^/]+)/)?" rel)
        [_ fm fd fy] (when folder (re-matches #"(\d{1,2})-(\d{1,2})-(\d{4})" folder))
        day (cond
              (and folder (re-matches #"\d{2}" folder)) (parse-long folder)
              (and fm (= y fy) (= (parse-long m) (parse-long fm))) (parse-long fd))]
    (if (and y (or (nil? my) (= y my)) (<= 1 (parse-long m) 12))
      (let [n (parse-long m)
            last-day (.lengthOfMonth (LocalDate/of (parse-long y) n 1))]
        [(format "%s-%02d" y n) (if (and day (<= 1 day last-day)) (format "%02d" day) "other")])
      ["undated" "other"])))

(defn- listing [dir tests]
  (let [{:keys [exit out]} (apply process/sh "find" "-P" (str dir) "-type" "f" (concat tests ["-print0"]))]
    (when-not (zero? exit)
      (out/fail! "proxy-inventory" "Could not list this Mac’s proxy folder. Check Dropbox and folder permissions."))
    (remove str/blank? (str/split out #"\x00"))))

(defn- rows [dir]
  (let [mac? (= "Mac OS X" (System/getProperty "os.name"))
        online (if mac? (set (listing dir ["-flags" "+dataless"])) #{})
        empty-files (set (listing dir ["-size" "0c"]))
        start (inc (count (str dir)))
        add (fn [counts path]
              (let [rel (subs path start)
                    k (kind rel)]
                (if (or (nil? k) (re-find #"(?:^|/)\." rel))
                  counts
                  (let [field (cond (online path) :online_only (empty-files path) :empty :else :available)]
                    (update-in counts [(conj (date-of rel) k) field] (fnil inc 0))))))]
    (->> (reduce add (sorted-map) (listing dir []))
         (mapv (fn [[[month day k] v]]
                 (array-map :month month :day day :kind k :available (:available v 0)
                            :online_only (:online_only v 0) :empty (:empty v 0)))))))

(defn summary [rows]
  (let [sum (fn [field] (reduce + (map field rows)))
        total (fn [kind] (reduce + (for [r rows :when (= kind (:kind r))]
                                     (+ (:available r) (:online_only r) (:empty r)))))]
    (array-map :video (total "video") :audio (total "audio") :photo (total "photo")
               :available (sum :available) :online_only (sum :online_only) :empty (sum :empty))))

(defn inventory
  "Counts by logical day and media kind. A missing tree is distinct from an empty one."
  [meta]
  (when-let [dir (and meta (root meta))]
    (let [days (rows dir)]
      {:days days :summary (summary days)})))

(defn for-index
  "Keep search usable if Dropbox won't list proxies. An incomplete walk cannot give counts."
  [meta]
  (try (inventory meta)
       (catch clojure.lang.ExceptionInfo e
         (if (= "proxy-inventory" (:code (out/error-of e)))
           {:issue (ex-message e)}
           (throw e)))))

(defn changes
  "Count arrivals, removals and changes in local availability, without storing any filenames."
  [before after]
  (let [key-of (juxt :month :day :kind)
        old (into {} (map (juxt key-of identity)) before)
        new (into {} (map (juxt key-of identity)) after)]
    (reduce + (for [key (into (set (keys old)) (keys new))
                    :let [diff (map #(- (get-in new [key %] 0) (get-in old [key %] 0))
                                    [:available :online_only :empty])]]
                (max (reduce + (filter pos? diff)) (- (reduce + (filter neg? diff))))))))
