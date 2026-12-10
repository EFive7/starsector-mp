import os
import sys
import zipfile

SRC_LWJGL = sys.argv[1]
SHIM_CLASSES_DIR = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "build", "server-classes")
OUT_JAR = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "dist", "ss-server", "lwjgl-headless.jar")

shim_files = {}
lwjgl_root = os.path.join(SHIM_CLASSES_DIR, "org", "lwjgl")
for dirpath, _, filenames in os.walk(lwjgl_root):
    for fn in filenames:
        if fn.endswith(".class"):
            full = os.path.join(dirpath, fn)
            rel = os.path.relpath(full, SHIM_CLASSES_DIR).replace("\\", "/")
            shim_files[rel] = full

os.makedirs(os.path.dirname(OUT_JAR), exist_ok=True)
with zipfile.ZipFile(SRC_LWJGL, "r") as zin, zipfile.ZipFile(OUT_JAR, "w", zipfile.ZIP_DEFLATED) as zout:
    zout.writestr("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\r\nCreated-By: ss-server-builder\r\n\r\n")
    for item in zin.infolist():
        name = item.filename
        if name.upper().startswith("META-INF/"):
            continue
        if name in shim_files:
            continue
        zout.writestr(item, zin.read(name))
    for rel, full in shim_files.items():
        zout.write(full, rel)

print(f"Built {OUT_JAR} (overrode {len(shim_files)} LWJGL classes, stripped sealing)")
