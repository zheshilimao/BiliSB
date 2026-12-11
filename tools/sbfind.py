import hashlib
import json
import sys
import urllib.request

SERVER = "https://bsb.prts.cc"


def get(url):
    req = urllib.request.Request(url, headers={"accept": "application/json", "origin": "bilibilizq"})
    with urllib.request.urlopen(req, timeout=30) as resp:
        return resp.status, resp.read().decode("utf-8", "replace")


def main():
    bvid = sys.argv[1] if len(sys.argv) > 1 else "BV1GJ411x7h7"
    prefix = hashlib.sha256(bvid.encode()).hexdigest()[:4]
    url = f"{SERVER}/api/skipSegments/{prefix}"
    status, body = get(url)
    print("bvid", bvid, "prefix", prefix, "status", status, "len", len(body))
    try:
        data = json.loads(body)
    except Exception as exc:
        print("not json:", exc, body[:300])
        return
    print("entries", len(data))
    for entry in data:
        vid = entry.get("videoID")
        segs = entry.get("segments") or []
        print(f"  {vid}  segments={len(segs)}")
        for seg in segs[:3]:
            print("     ", seg.get("category"), seg.get("segment"), seg.get("actionType"))


if __name__ == "__main__":
    main()
