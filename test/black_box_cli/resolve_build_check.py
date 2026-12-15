"""Checks how resolve_build finds the originals already in a project, with stand-ins for Resolve's media pool (no
Resolve, no files): run by resolve_test. Prints one JSON object."""
import importlib.util
import json
import os
import sys
import unicodedata

spec = importlib.util.spec_from_file_location("resolve_build", sys.argv[1])
rb = importlib.util.module_from_spec(spec)
spec.loader.exec_module(rb)
asked = []  # every clip whose path was asked for


class Item:
    def __init__(self, path, bin_):
        self.path, self.bin = path, bin_

    def GetName(self):
        return os.path.basename(self.path)

    def GetMediaId(self):
        return self.bin + ":" + self.path

    def GetClipProperty(self, key):
        asked.append(self.path)
        return self.path if key == "File Path" else ""

    def ReplaceClip(self, path):
        self.path = path
        return True


class Folder:
    def __init__(self, name, items=(), subs=()):
        self.name, self.items, self.subs = name, [Item(p, name) for p in items], list(subs)

    def GetName(self):
        return self.name

    def GetUniqueId(self):
        return "id-" + self.name

    def GetClipList(self):
        return self.items

    def GetSubFolderList(self):
        return self.subs


class Placed:
    def __init__(self, item):
        self.item = item

    def GetMediaPoolItem(self):
        return self.item


class Timeline:
    def __init__(self, name, tracks):
        self.name, self.tracks = name, tracks

    def GetName(self):
        return self.name

    def GetTrackCount(self, kind):
        return 1 if kind in self.tracks else 0

    def GetItemListInTrack(self, kind, n):
        return [Placed(i) for i in self.tracks.get(kind, [])] if n == 1 else []


class Project:
    def __init__(self, shown):
        self.shown = shown

    def GetCurrentTimeline(self):
        return self.shown

    def SetCurrentTimeline(self, t):
        self.shown = t
        return True


class MediaPool:
    """Resolve's import of an FCP 7 XML, as it behaved on 21.2: each clip to the one at its path in the bins it's
    given (only those, not their sub-bins), else to the first there with its name; the timeline made is shown."""

    def __init__(self, root, project):
        self.root, self.project, self.deleted, self.xml = root, project, [], None

    def GetRootFolder(self):
        return self.root

    def SetCurrentFolder(self, f):
        return True

    def ImportTimelineFromFile(self, path, options):
        import re
        import urllib.parse
        with open(path, encoding="utf-8") as f:
            self.xml = f.read()
        given = [i for f in options["sourceClipsFolders"] for i in f.GetClipList()]

        def link(m):
            p = urllib.parse.unquote(m.group(2)[len("file://"):])
            return (next((i for i in given if i.path == p), None)
                    or next((i for i in given if i.GetName() == os.path.basename(p)), None))
        tracks = {k: [link(m) for m in re.finditer(r'<clipitem id="probe (video|audio) \d+">.*?<pathurl>(.*?)</pathurl>',
                                                   self.xml) if m.group(1) == k]
                  for k in ("video", "audio")}
        self.project.shown = Timeline(options["timelineName"], tracks)
        return self.project.shown

    def DeleteTimelines(self, timelines):
        self.deleted += timelines
        return True


A = "/Volumes/Video/media/2026/09/16/fx3/C0001.MP4"
B = "/Volumes/Video/media/2026/09/17/fx3/C0002.MP4"
C = "/Volumes/Video/media/2026/09/18/fx3/C0003.MP4"
R = "/Volumes/Video/media/2026/09/16/audio/REC01.WAV"
W = "/Volumes/Video/media/2026/09/18/audio/REC02 b's.WAV"
ours = Folder("Black Box", subs=[Folder("an earlier cut", [R, "/Volumes/Video/media/2026/09/01/audio/OTHER.WAV"])])
root = Folder("Master", subs=[
    Folder("Elsewhere", ["/Volumes/Other/cards/C0003.MP4", "/Volumes/Other/cards/C0001.MP4"]),  # same names, found first
    ours,
    Folder("Editor media", [A, "/Volumes/Video-1/media/2026/09/17/fx3/C0002.MP4"] + [f"/x/other{i}.mov" for i in range(500)],
           subs=[Folder("Sound", [W])]),
])
STAND_IN = "/Users/x/Dropbox/media_meta/proxies/media/2026/09/16/audio/REC01.WAV"
REMOTE = "/VideoSource/media/2026/09/16/audio/REC01.WAV"
editors = Timeline("the editor's own", {})
project = Project(editors)
pool = MediaPool(root, project)
have = rb.in_our_bin(ours, [A, B, C, R, W])
ours_asked = len(asked)
rest = [{"path": p, "tc": "10:00:00:00", "fps": 25, "video": p.endswith(".MP4")} for p in [A, B, C, W]]
xml = os.path.join(sys.argv[2], "online-x-probe.xml")
found = rb.found_by_resolve(project, pool, ours, xml, rest, "probe")


class Clip:
    def __init__(self, path, frames):
        self.path, self.frames = path, frames

    def GetClipProperty(self, key):
        return {"File Path": self.path, "Frames": str(self.frames), "FPS": "23.976"}.get(key, "")


class PlacingPool:
    """Resolve's AppendToTimeline as it turns clips down: one ending past its last frame, or one at a frame another
    clip already covers; without a recordFrame, after the last clip."""

    def __init__(self):
        self.track = []  # [record, end, path]

    def AppendToTimeline(self, specs):
        s = specs[0]
        n = s["endFrame"] - s["startFrame"]
        at = s.get("recordFrame", max([e for _, e, _ in self.track], default=1000))
        if s["endFrame"] > s["mediaPoolItem"].frames or any(a < at + n and at < e for a, e, _ in self.track):
            return []
        self.track.append([at, at + n, os.path.basename(s["mediaPoolItem"].path)])
        return [object()]


class Line:
    def GetStartFrame(self):
        return 1000


def clip(path, a, b, record):
    return {"source_path": path, "in_frame": a, "out_frame": b, "record_frame": record}


plan_clips = [clip(A, 0, 100, 0), clip(B, 50, 152, 100), clip(C, 0, 100, 150), clip("/nowhere/X.MP4", 0, 10, 250)]
clip_have = {A: Clip(A, 500), B: Clip(B, 150), C: Clip(C, 500)}
by_frame, appended = PlacingPool(), PlacingPool()
placing = {"refused": rb.place_clips(by_frame, Line(), plan_clips, clip_have),
           "track": by_frame.track,
           "appended_refused": rb.place_clips(appended, Line(), plan_clips, clip_have, by_frame=False),
           "appended": appended.track}

# At the office: a partial original from Black Box Source (the NAS has it now), one the NAS still hasn't, and a clip
# this cut uses from an older NAS that's gone (the NAS has it): the first and last move to /VideoSource's file.
TO, FROM = os.path.join(sys.argv[2], "VideoSource"), os.path.join(sys.argv[2], "remote")
for f in ["media/2026/05/08/fx3/A.MP4", "media/2026/05/09/fx3/C.MP4"]:
    os.makedirs(os.path.dirname(os.path.join(TO, f)), exist_ok=True)
    open(os.path.join(TO, f), "w").close()
cut = Folder("a cut", [FROM + "/media/2026/05/08/fx3/A.MP4", FROM + "/media/2026/05/08/fx3/B.MP4",
                       "/nowhere/old NAS/media/2026/05/09/fx3/C.MP4"])
moved = rb.relink(Folder("Black Box", subs=[cut]), {TO + "/media/2026/05/09/fx3/C.MP4": cut.items[2]},
                  {"to": TO, "from": FROM})
relinked = {"moved": moved, "paths": [i.path.replace(sys.argv[2], "") for i in cut.items],
            "none_without_a_rule": rb.relink(Folder("Black Box"), {}, None)}

# Resolve expanded the link in File Path. Ignore an offline bin item with the same media/
# suffix, a different card with the same name, and even a stale item after a failed relink.
alias = os.path.join(sys.argv[2], "SourceLink")
os.symlink(TO, alias)
requested = alias + "/media/2026/05/08/fx3/A.MP4"
current = Item(os.path.realpath(requested), "imported")
stale = Item(FROM + "/media/2026/05/08/fx3/A.MP4", "old")
another = Item(os.path.realpath(requested).replace("/08/", "/07/"), "other")
aliases = rb.source_aliases([requested])
assert rb.available([requested])
assert not rb.available([requested + ".absent"])
assert not rb.verified_items([stale, another], [requested], aliases)
matched = rb.verified_items([current, stale, another], [requested], aliases)
assert matched == {requested: current}
assert rb.placed_sources([Placed(current)], [{"source_path": requested}], matched)
assert not rb.placed_sources([Placed(stale)], [{"source_path": requested}], matched)
accent = requested.replace("A.MP4", "Café.MP4")
nfd = Item(unicodedata.normalize("NFD", accent), "imported")
assert rb.verified_items([nfd], [accent], rb.source_aliases([accent])) == {accent: nfd}

print(json.dumps({"relinked": relinked, "placing": placing, "in_our_bin": {p.split("/media/")[1]: i.bin for p, i in have.items()},
                  "asked_in_our_bin": ours_asked,
                  "by_resolve": {p.split("/media/")[1]: [i.bin, i.path] for p, i in found.items()},
                  "probe_deleted": len(pool.deleted),
                  "shown_after": project.GetCurrentTimeline().GetName(),
                  "xml_written": os.path.isfile(xml),
                  "xml_has_format": "<format>" in pool.xml and "<timecode><string>10:00:00:00</string>" in pool.xml,
                  "xml_quoted": "REC02%20b%27s.WAV" in pool.xml,
                  "stand_ins": [rb.original_of(fp, ps, rb.by_media_key(ps)) for fp, ps in [
                      (STAND_IN, [REMOTE]),            # the partial original isn't the stand-in asked for
                      (REMOTE, [STAND_IN]),            # nor the stand-in the original asked for
                      (STAND_IN, [STAND_IN]),          # the stand-in itself is
                      ("/Volumes/Video-1/media/2026/09/16/audio/REC01.WAV", [R])]],   # the NAS mounted another way is
                  "names": [rb.unique(n, {"Kiln"}) for n in ["Credits: A, B (selects)", 'a/b\\c?d*e"f<g>h|i', "Kiln"]]}))
