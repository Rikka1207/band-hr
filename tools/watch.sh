#!/usr/bin/env bash
# 轮询 /hr 并记录 CSV：watch.sh [输出文件] [间隔秒]
OUT="${1:-/sdcard/Download/DSH-Go/hr-$(date +%Y%m%d).csv}"
INTERVAL="${2:-1}"
echo "ts,bpm,connected,age_ms,device" > "$OUT"
python3 - "$OUT" "$INTERVAL" <<'EOF'
import sys, time, json, urllib.request
out, interval = sys.argv[1], float(sys.argv[2])
while True:
    try:
        d = json.loads(urllib.request.urlopen("http://127.0.0.1:8765/hr", timeout=2).read())
        bpm = "" if d.get("bpm") is None else d["bpm"]
        age = "" if d.get("age_ms") is None else d["age_ms"]
        with open(out, "a") as f:
            f.write(f"{int(time.time()*1000)},{bpm},{str(d.get('connected')).lower()},{age},{d.get('device','')}\n")
    except Exception:
        pass
    time.sleep(interval)
EOF
