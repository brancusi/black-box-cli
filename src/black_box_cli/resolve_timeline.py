"""Online a timeline in DaVinci Resolve that was built from proxies: black-box-cli's `online --timeline` runs this
with Resolve's own Python and a plan (JSON) it wrote, twice.

  {"mode": "read"}: the timeline open in Resolve: each of its clips (a Media Pool clip: its unique id, file, frame
  rate) and the frames each timeline item uses of it, in this timeline and in the project's other timelines (a clip
  linked to its original is the original everywhere it's used, so every part used must be there).

  {"mode": "link", "project": <id>, "timeline": <id>, "links": [{"clip": <id>, "path": <original>}]}: links each
  clip to its original (MediaPoolItem.LinkFullResolutionMedia, Resolve 20 and later; a sound-only clip by
  ReplaceClip): the clip, in every timeline, becomes the original at its path, its proxy kept as its proxy. Resolve
  refuses while the original isn't on the Mac. Nothing else is changed; the project is saved.

    ResolvePython resolve_timeline.py plan.json

Prints one JSON object on stdout: the result, or {"error": {"code", "message"}}.
"""

import importlib.machinery
import importlib.util
import json
import os
import sys

LIB = "/Applications/DaVinci Resolve/DaVinci Resolve.app/Contents/Libraries/Fusion/fusionscript.so"


class Fail(Exception):
    def __init__(self, code, message):
        super().__init__(message)
        self.code = code


def script_module():
    lib = os.environ.get("RESOLVE_SCRIPT_LIB", LIB)
    loader = importlib.machinery.ExtensionFileLoader("fusionscript", lib)
    spec = importlib.util.spec_from_loader("fusionscript", loader)
    module = importlib.util.module_from_spec(spec)
    loader.exec_module(module)
    return module


def connect():
    """Resolve, open, or a Fail: this never starts Resolve (the timeline to online is one open in it)."""
    resolve = script_module().scriptapp("Resolve")
    if not (resolve and resolve.GetProjectManager()):
        raise Fail("resolve-not-running", "DaVinci Resolve isn't open (or doesn't let scripts connect: Preferences → "
                                          "System → General → External scripting using → Local)")
    return resolve


def items(timeline):
    """(kind, timeline item) for every item on every video and audio track."""
    for kind in ("video", "audio"):
        for n in range(1, (timeline.GetTrackCount(kind) or 0) + 1):
            for it in timeline.GetItemListInTrack(kind, n) or []:
                yield kind, it


def clip_of(it):
    try:
        return it.GetMediaPoolItem()
    except Exception:  # a title or generator has none
        return None


def timelines(project):
    for i in range(1, (project.GetTimelineCount() or 0) + 1):
        tl = project.GetTimelineByIndex(i)
        if tl is not None:
            yield tl


def read(resolve):
    project = resolve.GetProjectManager().GetCurrentProject()
    if project is None:
        raise Fail("no-project", "Resolve has no project open")
    timeline = project.GetCurrentTimeline()
    if timeline is None:
        raise Fail("no-timeline", f"no timeline is open in Resolve's project {project.GetName()}")
    tid = timeline.GetUniqueId()
    clips, uses = {}, []

    def take(tl, mine):
        for kind, it in items(tl):
            m = clip_of(it)
            if m is None:
                continue
            cid = m.GetUniqueId()
            if cid not in clips:
                if not mine:
                    continue  # another timeline's clip that this one doesn't use
                p = m.GetClipProperty() or {}
                clips[cid] = {"clip": cid, "path": p.get("File Path") or "", "name": p.get("Clip Name") or "",
                              "fps": p.get("FPS") or "", "proxy": p.get("Proxy Media Path") or ""}
            uses.append({"clip": cid, "timeline": tl.GetName(), "here": mine, "kind": kind,
                         "from": it.GetSourceStartFrame(), "to": it.GetSourceEndFrame()})

    take(timeline, True)
    for tl in timelines(project):
        if tl.GetUniqueId() != tid:
            take(tl, False)
    return {"project": project.GetName(), "project_id": project.GetUniqueId(), "timeline": timeline.GetName(),
            "timeline_id": tid, "clips": list(clips.values()), "uses": uses}


def linked_to(m, path):
    """Links clip m to its original at path. A video clip by LinkFullResolutionMedia (its proxy kept as its proxy); a
    sound-only clip (a recorder, whose copy in media_meta is the whole WAV) Resolve won't link so, and is replaced:
    ReplaceClip, its uses in every timeline kept (tried on 21.2)."""
    ok = m.LinkFullResolutionMedia(path)
    if not ok and (m.GetClipProperty("Type") or "") == "Audio":
        ok = m.ReplaceClip(path)
    return bool(ok) and (m.GetClipProperty("File Path") or "") == path


def link(resolve, plan):
    pm = resolve.GetProjectManager()
    project = pm.GetCurrentProject()
    if project is None or project.GetUniqueId() != plan["project"]:
        raise Fail("other-project", f"the project {plan.get('project_name') or ''} isn't the one open in Resolve now: "
                                    "open it, then run this again")
    timeline = next((tl for tl in timelines(project) if tl.GetUniqueId() == plan["timeline"]), None)
    if timeline is None:
        raise Fail("no-timeline", f"the timeline {plan.get('timeline_name') or ''} isn't in the project any more")
    want = {x["clip"]: x["path"] for x in plan["links"]}
    linked, already, failed, seen = [], [], [], set()
    for _, it in items(timeline):
        m = clip_of(it)
        cid = m.GetUniqueId() if m is not None else None
        if cid not in want or cid in seen:
            continue
        seen.add(cid)
        path = want[cid]
        if (m.GetClipProperty("File Path") or "") == path:
            already.append(cid)
        elif linked_to(m, path):
            linked.append(cid)
        else:
            failed.append(cid)
    pm.SaveProject()
    return {"linked": linked, "already": already, "failed": failed, "not_found": [c for c in want if c not in seen]}


def main(plan_path):
    with open(plan_path, encoding="utf-8") as f:
        plan = json.load(f)
    resolve = connect()
    return read(resolve) if plan.get("mode") == "read" else link(resolve, plan)


if __name__ == "__main__":
    try:
        result = main(sys.argv[1])
    except Fail as e:
        result = {"error": {"code": e.code, "message": str(e)}}
    except Exception as e:  # anything Resolve threw: report it, never a traceback on stdout
        result = {"error": {"code": "resolve-failed", "message": f"{type(e).__name__}: {e}"}}
    print(json.dumps(result))
