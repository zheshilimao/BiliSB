import json
import sys
import urllib.parse
import urllib.request

BSB = "https://bsb.prts.cc"
HEADERS = {"accept": "application/json", "origin": "bilibilizq", "user-agent": "Mozilla/5.0"}


def get(url, headers=None):
    req = urllib.request.Request(url, headers=headers or HEADERS)
    with urllib.request.urlopen(req, timeout=30) as resp:
        return resp.read().decode("utf-8", "replace")


def cid_of(bvid):
    body = get(
        "https://api.bilibili.com/x/web-interface/view?bvid=" + bvid,
        {"user-agent": "Mozilla/5.0", "referer": "https://www.bilibili.com"},
    )
    data = json.loads(body)
    if data.get("code") != 0:
        return None, None, data.get("message")
    page = (data.get("data", {}).get("pages") or [{}])[0]
    return data["data"].get("cid"), page.get("cid"), data["data"].get("title")


def segments(bvid, cid):
    url = (
        f"{BSB}/api/skipSegments?videoID={urllib.parse.quote(bvid)}"
        f"&cid={cid}&actionTypes=%5B%22skip%22%5D"
    )
    return get(url)


def main():
    for bvid in sys.argv[1:]:
        cid, first, title = cid_of(bvid)
        print(f"== {bvid} cid={cid} firstPageCid={first} title={title!r}")
        if cid is None:
            continue
        body = segments(bvid, cid)
        print("   raw:", body[:600])
        try:
            data = json.loads(body)
        except Exception:
            continue
        print(f"   entries={len(data)}")
        for entry in data:
            for seg in entry.get("segments") or []:
                print(
                    "     ",
                    seg.get("category"),
                    seg.get("segment"),
                    seg.get("actionType"),
                    "cid=" + str(seg.get("cid")),
                )


if __name__ == "__main__":
    main()
