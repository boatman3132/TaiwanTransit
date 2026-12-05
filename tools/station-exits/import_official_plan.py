"""北捷位置圖 → 地理多邊形與分段框線。用法見 README。需要 numpy、opencv-python。"""
import argparse
import hashlib
import json
from pathlib import Path

import cv2
import numpy as np


def register(controls):
    """用公尺擬合相似轉換：平移、旋轉、單一比例尺，保留原圖各邊的形狀。"""
    lat0, lon0 = controls[0]["lat"], controls[0]["lon"]
    north_m = 110_780
    east_m = 111_320 * np.cos(np.deg2rad(lat0))

    def target(p):
        return complex((p["lon"] - lon0) * east_m, (p["lat"] - lat0) * north_m)

    def pixel(p):
        return complex(p[0], -p[1])

    design = np.array([[pixel(p["pixel"]), 1] for p in controls])
    coef, _, rank, _ = np.linalg.lstsq(design, [target(p) for p in controls], rcond=None)
    if len(controls) < 3 or rank != 2 or abs(coef[0]) == 0:
        raise ValueError("需要至少三個分散的控制點")

    def project(p):
        return pixel(p) * coef[0] + coef[1]

    def geo(p):
        z = project(p)
        return {"lat": round(lat0 + z.imag / north_m, 7), "lon": round(lon0 + z.real / east_m, 7)}

    def residual(point):
        return abs(project(point["pixel"]) - target(point))

    return geo, residual


def edge_runs(start, end, red):
    """沿輪廓的法線採樣；以局部紅線覆蓋率區分連續紅線、虛線和無框開口。"""
    delta = end - start
    length = np.linalg.norm(delta)
    normal = np.array([-delta[1], delta[0]]) / length
    points = np.linspace(start, end, round(length) + 1)
    probes = np.rint(points[:, None] + normal * np.arange(-3, 4)[None, :, None]).astype(int)
    h, w = red.shape
    covered = red[probes[:, :, 1].clip(0, h - 1), probes[:, :, 0].clip(0, w - 1)].any(axis=1)
    window = min(15, len(covered))
    density = np.convolve(covered, np.ones(window) / window, mode="valid")
    density = np.pad(density, (window // 2, window - 1 - window // 2), mode="edge")
    styles = np.where(density >= 0.90, "solid", np.where(density <= 0.14, "open", "dashed"))
    breaks = np.flatnonzero(styles[1:] != styles[:-1]) + 1
    for i in np.r_[0, breaks]:
        yield points[i], str(styles[i])


def extract(bgr, seeds, geo):
    hsv = cv2.cvtColor(bgr, cv2.COLOR_BGR2HSV)
    yellow = cv2.inRange(hsv, (20, 150, 150), (34, 255, 255))
    hue, sat, value = cv2.split(hsv)
    red = ((hue < 10) | (hue > 177)) & (sat > 145) & (value > 150)
    _, labels = cv2.connectedComponents(yellow)
    footprints = []
    selected = set()
    for x, y in seeds:
        if not (0 <= x < labels.shape[1] and 0 <= y < labels.shape[0]):
            raise ValueError("種子不在原圖範圍內")
        label = labels[y, x]
        if not label or label in selected:
            raise ValueError("每個種子必須位於不同的亮黃色站體內")
        selected.add(label)
        contours, _ = cv2.findContours((labels == label).astype('uint8'), cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_SIMPLE)
        ring = cv2.approxPolyDP(max(contours, key=cv2.contourArea), 1.8, True).reshape(-1, 2)
        vertices, edges = [], []
        for start, end in zip(ring, np.roll(ring, -1, axis=0)):
            for point, style in edge_runs(start, end, red):
                coord = geo(point)
                # 關閉多邊形時各頂點只出現一次
                if vertices and vertices[-1] == coord:
                    edges[-1] = style
                else:
                    vertices.append(coord)
                    edges.append(style)
        if vertices[-1] == vertices[0]:
            vertices.pop()
            edges.pop()
        if len(vertices) < 3:
            raise ValueError("選取的區域無法形成站體")
        footprints.append({"ring": vertices, "edges": edges})
    return footprints


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("calibration", type=Path)
    ap.add_argument("image", type=Path)
    ap.add_argument("--write", action="store_true", help="更新該站的 overrides.json，其他車站保留")
    args = ap.parse_args()
    cfg = json.loads(args.calibration.read_text())
    raw = args.image.read_bytes()
    if hashlib.sha256(raw).hexdigest() != cfg["sha256"]:
        ap.error("圖檔版本已變，請重新核對控制點及種子")
    exits = {entry["ref"]: entry for entry in cfg["exits"]}
    controls = [dict(p, **exits[p["exit"]]) if "exit" in p else p for p in cfg["controls"]]
    geo, residual = register(controls)
    if "reviewedRings" in cfg:
        # 轉乘站及被電梯、停車等符號遮住的外緣，依原圖複核頂點與框線。
        footprints = [{"ring": [geo(p) for p in ring["pixels"]],
                       "edges": [ring["edge"]] * len(ring["pixels"])}
                      for ring in cfg["reviewedRings"]]
    else:
        footprints = extract(cv2.imdecode(np.frombuffer(raw, np.uint8), cv2.IMREAD_COLOR), cfg["seeds"], geo)
    for group, points in (("controls", controls), ("checks", cfg["checks"])):
        for p in points:
            print(f'{group:8} {p["name"]}: {residual(p):.1f} m')
    for fp in footprints:
        print(f'{len(fp["ring"])} 個輪廓頂點，線型：{", ".join(sorted(set(fp["edges"])))}')
    if args.write:
        path = Path(__file__).with_name("overrides.json")
        overrides = json.loads(path.read_text())
        record = overrides.setdefault(cfg["station"], {})
        record.update(footprints=footprints, planSource=cfg["image"], exits=cfg["exits"])
        path.write_text(json.dumps(overrides, ensure_ascii=False, indent=2) + "\n")


if __name__ == "__main__":
    main()
