#!/usr/bin/env python3
"""檢查收集程式最近有沒有正常運作（在 Mac 上透過掛載的 NAS 資料夾讀取）。

用法：python3 check_collector.py <data 資料夾> [天數，預設 7]

會檢查：
- 程式還在不在跑（心跳檔多久沒更新）
- 最近幾天每天各種資料的檔案大小：哪一天突然變少或沒有
- 下載失敗次數，以及公車進出站資料中斷超過 10 分鐘的時段
- 磁碟剩餘空間

有問題時結束代碼是 1，並在最後一行列出問題。
"""

from __future__ import annotations

import csv
import fcntl
import gzip
import io
import json
import os
import shutil
import sys
import time
from collections import Counter, defaultdict
from datetime import date, datetime, timedelta
from pathlib import Path

GAP_MINUTES = 10


def read_fresh(path: Path) -> bytes:
    """不經過 Mac 的檔案快取讀取。

    透過 SMB 讀 NAS 上正在追加的檔案時，Mac 可能沿用舊的快取，新寫入的第一段會讀成全是 0，
    看起來像 gzip 壞掉。關掉快取（F_NOCACHE）直接向 NAS 讀就正常。
    """
    fd = os.open(path, os.O_RDONLY)
    try:
        if hasattr(fcntl, "F_NOCACHE"):  # 只有 macOS 有
            fcntl.fcntl(fd, fcntl.F_NOCACHE, 1)
        chunks = []
        while chunk := os.read(fd, 1 << 20):
            chunks.append(chunk)
        return b"".join(chunks)
    finally:
        os.close(fd)

LOW_DISK_GB = 20


def main() -> int:
    if len(sys.argv) < 2:
        print(__doc__)
        return 2
    root = Path(sys.argv[1])
    days = int(sys.argv[2]) if len(sys.argv) > 2 else 7
    problems: list[str] = []
    if not root.exists():
        print(f"找不到資料夾：{root}（NAS 的共用資料夾可能沒有掛載）")
        return 1

    # 心跳
    try:
        beat = json.loads((root / "meta" / "heartbeat.json").read_text())
        age = time.time() - beat["time"]
        print(f"心跳：{age:.0f} 秒前更新")
        if age > 300:
            problems.append(f"收集程式已經 {age / 3600:.1f} 小時沒有回應")
        stale = sorted(k for k, t in beat.get("last_ok", {}).items() if time.time() - t > 7200)
        if stale:
            problems.append("超過 2 小時沒有成功下載：" + "、".join(stale))
    except (OSError, ValueError, KeyError):
        problems.append("讀不到心跳檔")

    # 每天的檔案大小
    today = date.today()
    day_list = [(today - timedelta(days=i)).isoformat() for i in range(days, -1, -1)]
    kinds = {
        "進出站": lambda d: list((root / "events" / d).glob("*.csv.gz")),
        "官方預估": lambda d: list((root / "eta" / d).glob("*.csv.gz")),
        "道路車速": lambda d: list((root / "traffic" / d).glob("*.csv.gz")),
        "天氣": lambda d: [root / "weather" / "open-meteo" / f"{d}.csv.gz"],
        "雨量站": lambda d: [root / "weather" / "cwa-O-A0002-001" / f"{d}.jsonl.gz"],
        "氣象站": lambda d: [root / "weather" / "cwa-O-A0001-001" / f"{d}.jsonl.gz"],
    }
    print("\n每天的資料量（MB）：")
    print("日期        " + "".join(f"{k:>8}" for k in kinds))
    sizes: dict[str, list[float]] = defaultdict(list)
    for d in day_list:
        row = []
        for kind, files in kinds.items():
            size = sum(f.stat().st_size for f in files(d) if f.exists()) / 1e6
            sizes[kind].append(size)
            row.append(f"{size:8.1f}")
        print(d + "  " + "".join(row))
    # 已經結束的日子（不含今天）裡，有哪天某種資料是 0
    started = next((i for i, d in enumerate(day_list) if sizes["進出站"][i] > 0), None)
    if started is None:
        problems.append("最近幾天完全沒有進出站資料")
    else:
        for kind, values in sizes.items():
            for i in range(started, len(day_list) - 1):
                if values[i] == 0 and (kind not in ("雨量站", "氣象站") or any(values)):
                    problems.append(f"{day_list[i]} 沒有{kind}資料")

    # 下載失敗與中斷
    failures: Counter = Counter()
    event_times: dict[str, list[datetime]] = defaultdict(list)
    for d in day_list:
        path = root / "meta" / "fetches" / f"{d}.csv.gz"
        if not path.exists():
            continue
        try:
            with io.StringIO(gzip.decompress(read_fresh(path)).decode("utf-8")) as f:
                for r in csv.DictReader(f):
                    if r.get("ok") == "0":
                        failures[f"{r['city']}/{r['file']}"] += 1
                    elif r.get("file") == "GetBusEvent":
                        event_times[r["city"]].append(datetime.fromisoformat(r["fetched_at"]))
        except (OSError, EOFError, ValueError) as error:
            problems.append(f"{path.name} 讀取失敗：{error}")
    print("\n下載失敗：" + ("無" if not failures else "、".join(f"{k} {v} 次" for k, v in failures.most_common())))
    gaps = []
    for city, times in event_times.items():
        times.sort()
        for a, b in zip(times, times[1:]):
            if b - a > timedelta(minutes=GAP_MINUTES):
                gaps.append(f"{city} {a:%m/%d %H:%M}～{b:%m/%d %H:%M}（{(b - a).total_seconds() / 60:.0f} 分鐘）")
    print("進出站資料中斷超過 %d 分鐘：" % GAP_MINUTES + ("無" if not gaps else ""))
    for g in gaps[:20]:
        print("  " + g)
    if len(gaps) > 20:
        print(f"  …另外還有 {len(gaps) - 20} 段")
    if gaps:
        problems.append(f"進出站資料有 {len(gaps)} 段中斷超過 {GAP_MINUTES} 分鐘")
    total_failures = sum(failures.values())
    if total_failures > 500:
        problems.append(f"下載失敗 {total_failures} 次")

    # 磁碟空間
    free = shutil.disk_usage(root).free / 1e9
    total = sum(f.stat().st_size for f in root.rglob("*") if f.is_file()) / 1e9
    print(f"\n已收集 {total:.2f} GB；磁碟剩 {free:.0f} GB")
    if free < LOW_DISK_GB:
        problems.append(f"磁碟只剩 {free:.0f} GB")

    print()
    if problems:
        print("⚠️ 有問題：" + "；".join(problems))
        return 1
    print("✅ 一切正常")
    return 0


if __name__ == "__main__":
    sys.exit(main())
