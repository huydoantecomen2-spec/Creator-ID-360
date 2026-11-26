"""Ảnh mẫu cho test Android 0.10 (khử bóng da, tông mẫu, màu cảnh) từ mã bản PC 0.14.1 + patch cảnh sặc sỡ.

Chạy: python tools/make_fixtures_0_10.py <thư mục mã PC (có net_anh/)> <ảnh cảnh .jpg>
Ghi vào core/src/test/resources/parity/. Cần numpy + opencv-python (không cần torch: các bước này không có model).
"""
import json
import sys
from pathlib import Path

import cv2
import numpy as np

sys.path.insert(0, sys.argv[1])
try:
    import torch  # noqa: F401
except ImportError:  # các bước dùng ở đây không cần torch: giả lập để import được restore.py
    import types
    t = types.ModuleType("torch")
    t.no_grad = lambda *a, **k: (lambda f: f)
    t.__getattr__ = lambda name: None
    sys.modules["torch"] = t
from net_anh import deshine, look, restore  # noqa: E402

OUT = Path(__file__).resolve().parents[1] / "core/src/test/resources/parity"
ref = {}

# ---- khử bóng: ảnh 2 mặt phóng 2×, thêm vệt bóng trắng ở trán và sống mũi mặt trái
img = cv2.imread(str(OUT / "faces.png"))
img = cv2.resize(img, None, fx=2, fy=2, interpolation=cv2.INTER_CUBIC)
faces = json.load(open(OUT / "faces_ref.json"))
h, w = img.shape[:2]
f = img.astype(np.float32)
yy, xx = np.mgrid[0:h, 0:w].astype(np.float32)
for fc in faces:
    lm = np.array(fc[5:15], np.float32).reshape(5, 2) * 2
    ed = float(np.linalg.norm(lm[0] - lm[1]))
    for (cx, cy, s, k) in ((lm[:2, 0].mean(), lm[:2, 1].mean() - 0.75 * ed, 0.28 * ed, 70.0),
                           (lm[2, 0], lm[2, 1] - 0.15 * ed, 0.12 * ed, 55.0)):
        g = np.exp(-((xx - cx) ** 2 + (yy - cy) ** 2) / (2 * s * s))
        f += k * g[..., None]
img = np.clip(f + 0.5, 0, 255).astype(np.uint8)
cv2.imwrite(str(OUT / "shine_faces.png"), img)
mask = np.zeros((h, w), np.float32)
for fc in faces:
    b = np.array(fc[:4]) * 2
    c = (int((b[0] + b[2]) / 2), int((b[1] + b[3]) / 2))
    cv2.ellipse(mask, c, (int(0.42 * (b[2] - b[0])), int(0.55 * (b[3] - b[1]))), 0, 0, 360, 1.0, -1)
mask = cv2.GaussianBlur(mask, (0, 0), 3)
cv2.imwrite(str(OUT / "shine_mask.png"), (mask * 255 + 0.5).astype(np.uint8))
mask = cv2.imread(str(OUT / "shine_mask.png"), cv2.IMREAD_GRAYSCALE).astype(np.float32) / 255
fw = float((faces[0][2] - faces[0][0]) * 2)
st = {}
res = deshine.remove_shine(img, mask, 0.8, fw, st)
cv2.imwrite(str(OUT / "expected_deshine.png"), res)
ref["deshine"] = {"face_px": fw, "amount": 0.8, "shine": st["shine"]}

# ---- tông mẫu: cùng ảnh (không vệt bóng), mặt nạ dựng từ elip + màu, ghi PNG để hai bên dùng đúng một mặt nạ
img = cv2.resize(cv2.imread(str(OUT / "faces.png")), None, fx=2, fy=2, interpolation=cv2.INTER_CUBIC)
lab = cv2.cvtColor(img.astype(np.float32) / 255, cv2.COLOR_BGR2LAB)
core = np.zeros((h, w), np.uint8); skin = np.zeros((h, w), np.float32)
lips = np.zeros((h, w), np.float32); hair = np.zeros((h, w), np.float32)
for fc in faces:
    b = np.array(fc[:4]) * 2
    lm = np.array(fc[5:15], np.float32).reshape(5, 2) * 2
    bw, bh = b[2] - b[0], b[3] - b[1]
    c = (int((b[0] + b[2]) / 2), int((b[1] + b[3]) / 2))
    cv2.ellipse(core, (c[0], int(lm[2, 1])), (int(0.25 * bw), int(0.22 * bh)), 0, 0, 360, 1, -1)
    cv2.ellipse(skin, c, (int(0.45 * bw), int(0.55 * bh)), 0, 0, 360, 1.0, -1)
    mc = ((lm[3] + lm[4]) / 2).astype(int)
    cv2.ellipse(lips, (int(mc[0]), int(mc[1])), (int(0.35 * np.linalg.norm(lm[4] - lm[3])), int(0.12 * bw)), 0, 0, 360, 1.0, -1)
    cv2.ellipse(hair, (c[0], int(b[1])), (int(0.55 * bw), int(0.3 * bh)), 0, 0, 360, 1.0, -1)
hair *= (lab[..., 0] < 35).astype(np.float32)
for name, m in (("core", core.astype(np.float32)), ("skin", cv2.GaussianBlur(skin, (0, 0), 2)),
                ("lips", cv2.GaussianBlur(lips, (0, 0), 1.5)), ("hair", cv2.GaussianBlur(hair, (0, 0), 2))):
    cv2.imwrite(str(OUT / f"look_mask_{name}.png"), (m * 255 + 0.5).astype(np.uint8))
rd = lambda n: cv2.imread(str(OUT / f"look_mask_{n}.png"), cv2.IMREAD_GRAYSCALE).astype(np.float32) / 255
mk = look.Masks(core=(rd("core") > 0.5).astype(np.float32), skin=rd("skin"), lips=rd("lips"), hair=rd("hair"))
for key in ("trong_sang", "da_dep_the"):
    out, info = look.apply(img, mk, look.LOOKS[key], 1.0)
    cv2.imwrite(str(OUT / f"expected_look_{key}.png"), out)
    ref[f"look_{key}"] = {k: [float(x) for x in v] if isinstance(v, tuple) else v for k, v in info.items()}

# phông trơn: ảnh thẻ vẽ sẵn, mặt nạ theo màu da / tóc
bg = cv2.imread(str(OUT / "bg_portrait.png"))
blab = cv2.cvtColor(bg.astype(np.float32) / 255, cv2.COLOR_BGR2LAB)
sk = ((blab[..., 1] > 8) & (blab[..., 1] < 25) & (blab[..., 0] > 45)).astype(np.float32)
hr = (blab[..., 0] < 22).astype(np.float32) * (np.arange(bg.shape[0])[:, None] < 200)
cv2.imwrite(str(OUT / "look_bg_skin.png"), (sk * 255).astype(np.uint8))
cv2.imwrite(str(OUT / "look_bg_hair.png"), (hr * 255).astype(np.uint8))
sk = cv2.imread(str(OUT / "look_bg_skin.png"), 0).astype(np.float32) / 255
hr = cv2.imread(str(OUT / "look_bg_hair.png"), 0).astype(np.float32) / 255
mkb = look.Masks(core=cv2.erode(sk, np.ones((9, 9), np.uint8)), skin=cv2.GaussianBlur(sk, (0, 0), 2),
                 lips=np.zeros_like(sk), hair=cv2.GaussianBlur(hr, (0, 0), 2))
out, info = look.apply(bg, mkb, look.LOOKS["trong_sang"], 1.0)
cv2.imwrite(str(OUT / "expected_look_bg.png"), out)
ref["look_bg"] = {k: [float(x) for x in v] if isinstance(v, tuple) else v for k, v in info.items()}

# ---- màu cảnh
sc = cv2.imread(sys.argv[2])
sc = cv2.resize(sc, (720, int(720 * sc.shape[0] / sc.shape[1])), interpolation=cv2.INTER_AREA)
cv2.imwrite(str(OUT / "scene_in.png"), sc)
v, note = restore.scene_vivid(sc, 1.0, None)
cv2.imwrite(str(OUT / "expected_scene_vivid.png"), v)
cv2.imwrite(str(OUT / "expected_scene_finish.png"), restore.scene_finish(v, 1.0))
ref["scene"] = {"note": note, "skip_plain": restore.scene_vivid(bg, 1.0)[1]}
json.dump(ref, open(OUT / "ref_0_10.json", "w"), ensure_ascii=False, indent=1)
print(json.dumps(ref, ensure_ascii=False, indent=1))
