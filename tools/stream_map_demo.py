"""
MotoNav Live Map Demo Streamer (PC -> ESP32 qua WiFi TCP)
Tai ban do OpenStreetMap that (co cache cuc bo), ve tuyen duong + thanh dan duong
kieu Google Maps, xoay heading-up va stream JPEG 240x320 sang ESP32.

Cai dat:
    pip install pillow

Chay:
    python tools/stream_map_demo.py --host 192.168.4.1
    (Hoac dung --prefetch truoc khi noi vao WiFi AP MotoNav-Map de tai san tile ban do)
"""

import argparse
import io
import math
import os
import socket
import struct
import time
import urllib.request
from PIL import Image, ImageDraw, ImageFont

CACHE_DIR = os.path.join(os.path.dirname(__file__), "tile_cache")
TILE_SIZE = 256
ZOOM = 17

# Tuyen duong demo tai trung tam Q1, TP.HCM (Le Loi -> Nguyen Hue -> Ton Duc Thang)
DEMO_ROUTE = [
    (10.77250, 106.69805),  # Cho Ben Thanh
    (10.77345, 106.69945),  # Le Loi
    (10.77445, 106.70095),  # Giao Le Loi - Pasteur
    (10.77540, 106.70240),  # Giao Le Loi - Nguyen Hue
    (10.77410, 106.70345),  # Re phai vao Nguyen Hue
    (10.77280, 106.70450),  # Pho di bo Nguyen Hue
    (10.77175, 106.70540),  # Gan Ton Duc Thang
]


def latlon_to_global_px(lat: float, lon: float, zoom: int):
    lat_rad = math.radians(lat)
    n = 2.0 ** zoom
    x = (lon + 180.0) / 360.0 * n * TILE_SIZE
    y = (1.0 - math.asinh(math.tan(lat_rad)) / math.pi) / 2.0 * n * TILE_SIZE
    return x, y


def fetch_tile(z: int, x: int, y: int) -> Image.Image:
    os.makedirs(CACHE_DIR, exist_ok=True)
    path = os.path.join(CACHE_DIR, f"{z}_{x}_{y}.png")
    if os.path.exists(path):
        return Image.open(path).convert("RGB")

    url = f"https://tile.openstreetmap.org/{z}/{x}/{y}.png"
    req = urllib.request.Request(url, headers={"User-Agent": "MotoNavESP32Demo/1.0"})
    try:
        with urllib.request.urlopen(req, timeout=8) as resp:
            data = resp.read()
        with open(path, "wb") as f:
            f.write(data)
        return Image.open(io.BytesIO(data)).convert("RGB")
    except Exception as e:
        print(f"[Canh bao] Khong tai duoc tile {z}/{x}/{y}: {e}")
        img = Image.new("RGB", (TILE_SIZE, TILE_SIZE), (35, 42, 52))
        d = ImageDraw.Draw(img)
        d.rectangle([0, 0, TILE_SIZE - 1, TILE_SIZE - 1], outline=(55, 65, 80))
        return img


def build_base_map(route_latlon):
    pts = [latlon_to_global_px(lat, lon, ZOOM) for lat, lon in route_latlon]
    xs = [p[0] for p in pts]
    ys = [p[1] for p in pts]
    min_tx = int(min(xs) // TILE_SIZE) - 2
    max_tx = int(max(xs) // TILE_SIZE) + 2
    min_ty = int(min(ys) // TILE_SIZE) - 2
    max_ty = int(max(ys) // TILE_SIZE) + 2

    w = (max_tx - min_tx + 1) * TILE_SIZE
    h = (max_ty - min_ty + 1) * TILE_SIZE
    canvas = Image.new("RGB", (w, h))

    total = (max_tx - min_tx + 1) * (max_ty - min_ty + 1)
    print(f"Dang tai/doc {total} tile ban do OpenStreetMap (zoom {ZOOM})...")
    for tx in range(min_tx, max_tx + 1):
        for ty in range(min_ty, max_ty + 1):
            tile = fetch_tile(ZOOM, tx, ty)
            canvas.paste(tile, ((tx - min_tx) * TILE_SIZE, (ty - min_ty) * TILE_SIZE))

    ox = min_tx * TILE_SIZE
    oy = min_ty * TILE_SIZE
    local_pts = [(x - ox, y - oy) for x, y in pts]

    # Ve tuyen duong kieu Google Maps (vien xanh dam + ruot xanh duong)
    draw = ImageDraw.Draw(canvas)
    draw.line(local_pts, fill=(25, 103, 210), width=14, joint="curve")
    draw.line(local_pts, fill=(66, 133, 244), width=9, joint="curve")

    return canvas, local_pts


def interpolate_route(pts, steps_per_seg=25):
    samples = []
    for i in range(len(pts) - 1):
        x0, y0 = pts[i]
        x1, y1 = pts[i + 1]
        dx, dy = x1 - x0, y1 - y0
        # Heading theo do (0 = Bac/len tren, 90 = Dong/phai)
        heading = (math.degrees(math.atan2(dx, -dy))) % 360.0
        for s in range(steps_per_seg):
            t = s / steps_per_seg
            samples.append((x0 + dx * t, y0 + dy * t, heading, i))
    return samples


def render_frame(base_map: Image.Image, cx: float, cy: float, heading: float,
                 dist_m: int, street: str, turn_right: bool, speed_kmh: int) -> bytes:
    # Cat vung vuong quanh xe du rong de xoay khong bi den goc
    half = 220
    crop = base_map.crop((cx - half, cy - half, cx + half, cy + half))
    # Xoay nguoc chieu kim dong ho theo heading de huong di luon huong len tren
    rotated = crop.rotate(heading, resample=Image.BILINEAR)

    # Cat khung ban do 240x264 (dat xe o (120, 195))
    map_w, map_h = 240, 264
    bike_y_in_map = 195
    left = half - map_w // 2
    top = half - bike_y_in_map
    map_view = rotated.crop((left, top, left + map_w, top + map_h))

    # Ghep khung hinh 240x320
    frame = Image.new("RGB", (240, 320), (15, 15, 15))
    frame.paste(map_view, (0, 56))
    draw = ImageDraw.Draw(frame)

    # Thanh dan duong xanh la kieu Google Maps (56px)
    draw.rectangle([0, 0, 240, 56], fill=(11, 110, 79))

    # Ve mui ten chi dan ben trai
    if turn_right:
        draw.line([(24, 44), (24, 20), (44, 20)], fill=(255, 255, 255), width=5)
        draw.polygon([(48, 20), (36, 11), (36, 29)], fill=(255, 255, 255))
    else:
        draw.line([(30, 44), (30, 14)], fill=(255, 255, 255), width=5)
        draw.polygon([(30, 8), (20, 20), (40, 20)], fill=(255, 255, 255))

    try:
        font_lg = ImageFont.truetype("arialbd.ttf", 22)
        font_sm = ImageFont.truetype("arial.ttf", 14)
    except OSError:
        font_lg = ImageFont.load_default()
        font_sm = ImageFont.load_default()

    draw.text((62, 6), f"{dist_m} m", fill=(255, 255, 255), font=font_lg)
    draw.text((62, 33), street, fill=(215, 245, 230), font=font_sm)

    # Bieu tuong xe (vong tron trang + mui ten xanh Google Maps)
    bx, by = 120, 56 + bike_y_in_map
    draw.ellipse([bx - 14, by - 14, bx + 14, by + 14], fill=(255, 255, 255), outline=(66, 133, 244), width=3)
    draw.polygon([(bx, by - 9), (bx - 7, by + 7), (bx, by + 3), (bx + 7, by + 7)], fill=(26, 115, 232))

    # Hop toc do goc duoi trai
    draw.rounded_rectangle([8, 276, 68, 312], radius=8, fill=(255, 255, 255), outline=(180, 180, 180), width=2)
    draw.text((16, 281), f"{speed_kmh}", fill=(20, 20, 20), font=font_lg)
    draw.text((44, 292), "km", fill=(90, 90, 90), font=font_sm)

    buf = io.BytesIO()
    frame.save(buf, format="JPEG", quality=78, subsampling=0)
    return buf.getvalue()


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--host", default="192.168.4.1", help="IP cua ESP32")
    parser.add_argument("--port", type=int, default=8080, help="Cong TCP cua ESP32")
    parser.add_argument("--prefetch", action="store_true", help="Chi tai san tile vao cache roi thoat")
    args = parser.parse_args()

    base_map, local_pts = build_base_map(DEMO_ROUTE)
    if args.prefetch:
        print("Da tai xong cache ban do! Bay gio ban co the ket noi WiFi MotoNav-Map va chay lai.")
        return

    samples = interpolate_route(local_pts, steps_per_seg=25)
    print(f"Dang ket noi toi ESP32 {args.host}:{args.port} ...")

    with socket.create_connection((args.host, args.port), timeout=5) as sock:
        sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        print("Da ket noi! Dang stream ban do (Ctrl+C de dung)...")

        idx = 0
        t_fps = time.time()
        frames = 0
        while True:
            cx, cy, heading, seg = samples[idx % len(samples)]
            # Tinh khoang cach gia lap den nga re Nguyen Hue (seg 3)
            if seg < 3:
                dist_m = max(10, int((3 * 25 - (idx % len(samples))) * 5))
                street = "Re phai Nguyen Hue"
                turn_right = True
            else:
                dist_m = max(20, int((len(samples) - (idx % len(samples))) * 5))
                street = "Di thang Nguyen Hue"
                turn_right = False

            jpg = render_frame(base_map, cx, cy, heading, dist_m, street, turn_right, 35)
            header = b"MN" + struct.pack("<I", len(jpg))
            sock.sendall(header + jpg)

            ack = sock.recv(1)
            if not ack:
                print("ESP32 da dong ket noi.")
                break

            frames += 1
            idx += 1
            now = time.time()
            if now - t_fps >= 2.0:
                print(f"FPS: {frames / (now - t_fps):.1f} | Kich thuoc JPEG: {len(jpg) / 1024:.1f} KB")
                frames = 0
                t_fps = now


if __name__ == "__main__":
    main()
