#!/usr/bin/env python3
"""Build data.json for the Duty Board: Akasa Air (QP / AKJ) departures from
Bengaluru (BLR), from FlightStats, for yesterday .. day after tomorrow (India time).
Usage: python3 tools/fetch_days.py [OUTPUT_PATH]   (default: data.json)

Each flight: {"no", "std", "to", "code"} plus, when something changed:
  "was"  original scheduled time (std is then the new / estimated time)
  "d"    1 when the new time falls on the next day
  "tag"  short label the app shows in brackets, e.g. "delayed 1 h 18 min",
         "early 15 min", "cancelled", "new flight", "removed from schedule - check OCC",
         "time changed"
  "cx"   true when cancelled (app strikes it out, no alerts)
  "src"  "live" (FlightStats flight page), "manual" (changes.json), "sched" (schedule compare)

Live status: for every flight scheduled from 3 h ago to 8 h ahead, the flight's own
FlightStats page is read for its estimated / actual departure and cancellation.
changes.json (manual, e.g. from OCC) wins over live status.
If a day fails completely, the previous data for that day is kept and marked stale."""
import json, sys, datetime as dt, os, time, urllib.request

IST = dt.timezone(dt.timedelta(hours=5, minutes=30))
UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124 Mobile Safari/537.36"
LIVE_BACK, LIVE_AHEAD = dt.timedelta(hours=3), dt.timedelta(hours=8)
MIN_SHIFT = 10          # minutes: smaller differences are not shown as delayed / early
KEEP = ("was", "d", "tag", "cx", "src")

def get_next_data(url):
    req = urllib.request.Request(url, headers={"User-Agent": UA})
    s = urllib.request.urlopen(req, timeout=40).read().decode("utf-8", "replace")
    key = "__NEXT_DATA__ = "
    if key not in s:
        raise ValueError("page format changed")
    d, _ = json.JSONDecoder().raw_decode(s[s.index(key) + len(key):])
    return d["props"]["initialState"]["flightTracker"]

def fetch_window(day, hour):
    url = (f"https://www.flightstats.com/v2/flight-tracker/departures/BLR/AKJ"
           f"?year={day.year}&month={day.month}&date={day.day}&hour={hour}")
    label = f"{hour:02d}:00-{hour + 6:02d}:00"
    try:
        route = get_next_data(url)["route"]
    except ValueError:
        return None, f"{label} page format changed"
    except Exception as e:
        return None, f"{label} failed to load ({type(e).__name__})"
    if route.get("header", {}).get("date", "") != day.strftime("%d-%b-%Y"):
        return None, f"{label} returned the wrong date"
    rows = []
    for f in route.get("flights") or []:
        if f.get("operatedBy"):        # codeshare run by another airline
            continue
        rows.append({"no": "QP " + f["carrier"]["flightNumber"], "std": f["departureTime"]["time24"],
                     "to": f["airport"]["city"], "code": f["airport"]["fs"], "_url": f.get("url") or ""})
    return rows, None

def fmt_min(m):
    h, mm = divmod(abs(m), 60)
    return (f"{h} h {mm} min" if mm else f"{h} h") if h else f"{mm} min"

def set_time(f, day, new_dt, tag, src):
    """Move flight f (scheduled on `day`) to new_dt (India time)."""
    f["was"] = f["std"]; f["std"] = new_dt.strftime("%H:%M")
    if new_dt.date() > day:
        f["d"] = 1
    f["tag"] = tag; f["src"] = src

def live_status(f, day):
    """Read the flight's own page. Returns None, or ("cancelled",) / ("time", datetime, departed)."""
    if not f.get("_url"):
        return None
    try:
        fl = get_next_data("https://www.flightstats.com/v2" + f["_url"])["flight"] or {}
    except Exception as e:
        print("  status failed", f["no"], type(e).__name__)
        return None
    sch, note, st = fl.get("schedule") or {}, fl.get("flightNote") or {}, fl.get("status") or {}
    if (sch.get("scheduledDeparture") or "")[11:16] != f["std"]:
        return None                    # not the same flight / date
    if note.get("canceled") or st.get("statusCode") == "C":
        return ("cancelled",)
    est = sch.get("estimatedActualDeparture")
    if not est:
        return None
    departed = bool(note.get("hasDepartedGate") or note.get("hasDepartedRunway") or st.get("statusCode") in ("A", "L"))
    return ("time", dt.datetime.fromisoformat(est[:19]).replace(tzinfo=IST), departed)

def apply_live(f, day):
    r = live_status(f, day)
    time.sleep(0.4)
    if not r:
        return False
    if r[0] == "cancelled":
        f["tag"] = "cancelled"; f["cx"] = True; f["src"] = "live"
        return True
    sched = dt.datetime.combine(day, dt.time.fromisoformat(f["std"]), IST)
    diff = round((r[1] - sched).total_seconds() / 60)
    if diff >= MIN_SHIFT:
        set_time(f, day, r[1], ("departed " if r[2] else "delayed ") + fmt_min(diff) + (" late" if r[2] else ""), "live")
    elif diff <= -MIN_SHIFT:
        set_time(f, day, r[1], ("departed " if r[2] else "early ") + fmt_min(diff) + (" early" if r[2] else ""), "live")
    return True

def load_changes(out):
    """Manual time changes (changes.json next to data.json):
    {"flights": {"YYYY-MM-DD|QP 1234": {"std": "HH:MM", "why": "...", "cancelled": false}}}"""
    p = os.path.join(os.path.dirname(os.path.abspath(out)), "changes.json")
    try:
        return json.load(open(p)).get("flights", {})
    except Exception:
        return {}

def apply_manual(f, day, c):
    for k in KEEP:
        f.pop(k, None)
    if c.get("cancelled"):
        f["tag"] = "cancelled"; f["cx"] = True; f["src"] = "manual"
    elif c.get("std") and c["std"] != f["std"]:
        new = dt.datetime.combine(day, dt.time.fromisoformat(c["std"]), IST)
        if c.get("nextDay"):
            new += dt.timedelta(days=1)
        set_time(f, day, new, (c.get("why") or "time changed").lower(), "manual")

def main():
    out = sys.argv[1] if len(sys.argv) > 1 else "data.json"
    changes = load_changes(out)
    old = {}
    if os.path.exists(out):
        try:
            old = json.load(open(out)).get("days", {})
        except Exception:
            old = {}
    now = dt.datetime.now(IST)
    days = {}
    for off in range(-1, 3):
        day = now.date() + dt.timedelta(days=off)
        iso = day.isoformat()
        flights, gaps, seen, ok_windows = [], [], set(), 0
        for hour in (0, 6, 12, 18):
            rows, err = fetch_window(day, hour)
            if err:
                gaps.append(err)
            else:
                ok_windows += 1
            for r in rows or []:
                k = (r["no"], r["std"])
                if k not in seen:
                    seen.add(k); flights.append(r)
        if ok_windows == 0 and iso in old:   # total failure: keep last good data
            keep = dict(old[iso]); keep["stale"] = True
            days[iso] = keep
            print(iso, "FAILED - kept previous data")
            continue

        prev = old.get(iso) or {}
        prev_ok = bool(prev) and prev.get("complete") and not prev.get("stale")
        prev_by = {(p["no"], p.get("was") or p["std"]): p for p in prev.get("flights") or []}
        prev_nos = {p["no"] for p in prev.get("flights") or []}
        for f in flights:
            p = prev_by.get((f["no"], f["std"]))
            c = changes.get(iso + "|" + f["no"])
            sched = dt.datetime.combine(day, dt.time.fromisoformat(f["std"]), IST)
            if c:
                apply_manual(f, day, c)
            elif now - LIVE_BACK <= sched <= now + LIVE_AHEAD and apply_live(f, day):
                pass
            elif p and p.get("src") == "live":   # not re-checked this time: keep the last live result
                f["std"] = p["std"]               # the live (new) time, not only the "was" / tag
                for k in KEEP:
                    if k in p:
                        f[k] = p[k]
            if "tag" not in f and prev_ok and f["no"] not in prev_nos:
                f["tag"] = "new flight"; f["src"] = "sched"
            elif "tag" not in f and p and p.get("tag") == "new flight":
                f["tag"] = "new flight"; f["src"] = "sched"
            f.pop("_url", None)
        # flights that were on the schedule earlier today and have now gone
        if prev_ok and not gaps:
            now_nos = {f["no"] for f in flights}
            for p in prev.get("flights") or []:
                if p["no"] not in now_nos and not p.get("cx"):
                    q = {k: p[k] for k in ("no", "std", "to", "code", "was", "d") if k in p}
                    q["tag"] = "removed from schedule - check OCC"; q["src"] = "sched"
                    flights.append(q)
        flights.sort(key=lambda r: (r.get("d", 0), r["std"]))
        days[iso] = {"flights": flights, "complete": not gaps, "gaps": gaps,
                     "updatedAt": now.isoformat(timespec="seconds")}
        tagged = [f'{f["no"]} ({f["tag"]})' for f in flights if f.get("tag")]
        print(iso, len(flights), "flights", "complete" if not gaps else "GAPS: " + "; ".join(gaps),
              ("| " + ", ".join(tagged)) if tagged else "")
    data = {"updatedAt": now.isoformat(timespec="seconds"), "source": "FlightStats", "days": days}
    with open(out, "w") as fh:
        json.dump(data, fh, separators=(",", ":"))

if __name__ == "__main__":
    main()
