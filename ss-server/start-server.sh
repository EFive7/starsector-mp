#!/usr/bin/env bash
set -euo pipefail

SRV_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

STARSECTOR_DIR="${1:-${STARSECTOR_DIR:-}}"
if [ -z "$STARSECTOR_DIR" ]; then
    if [ -f "$SRV_DIR/starfarer_obf.jar" ] || [ -f "$SRV_DIR/starsector-core/starfarer_obf.jar" ]; then
        STARSECTOR_DIR="$SRV_DIR"
    elif [ -f "$SRV_DIR/../starfarer_obf.jar" ] || [ -f "$SRV_DIR/../starsector-core/starfarer_obf.jar" ]; then
        STARSECTOR_DIR="$(cd "$SRV_DIR/.." && pwd)"
    else
        echo "Usage: $0 /path/to/starsector" >&2
        exit 1
    fi
fi

if [ ! -d "$STARSECTOR_DIR" ]; then
    echo "[ERROR] Starsector directory not found: $STARSECTOR_DIR" >&2
    exit 1
fi
STARSECTOR_DIR="$(cd "$STARSECTOR_DIR" && pwd)"

if [ -f "$STARSECTOR_DIR/starfarer_obf.jar" ]; then
    CORE_DIR="$STARSECTOR_DIR"
elif [ -f "$STARSECTOR_DIR/starsector-core/starfarer_obf.jar" ]; then
    CORE_DIR="$STARSECTOR_DIR/starsector-core"
else
    echo "[ERROR] starfarer_obf.jar not found under $STARSECTOR_DIR or $STARSECTOR_DIR/starsector-core" >&2
    exit 1
fi

if [ -n "${JAVA_BIN:-}" ] && [ -x "$JAVA_BIN" ]; then
    JAVA_EXE="$JAVA_BIN"
elif [ -x "$STARSECTOR_DIR/jre_linux/bin/java" ]; then
    JAVA_EXE="$STARSECTOR_DIR/jre_linux/bin/java"
elif [ -x "$STARSECTOR_DIR/jre/bin/java" ]; then
    JAVA_EXE="$STARSECTOR_DIR/jre/bin/java"
elif command -v java >/dev/null 2>&1; then
    JAVA_EXE="$(command -v java)"
else
    echo "[ERROR] Java 17 runtime not found. Set JAVA_BIN or include jre_linux/jre." >&2
    exit 1
fi

DATA_DIR="$SRV_DIR"
if [ "$SRV_DIR" = "$STARSECTOR_DIR" ] || [[ "$SRV_DIR" == "$STARSECTOR_DIR/"* ]]; then
    DATA_DIR="${XDG_DATA_HOME:-$HOME/.local/share}/starsector-mp/server"
fi
mkdir -p "$DATA_DIR/logs" "$DATA_DIR/mods" "$DATA_DIR/saves" "$DATA_DIR/screenshots"

WORK_CORE="$DATA_DIR/runtime/starsector-core"
mkdir -p "$WORK_CORE"

STAMP_OBF="$(stat -c '%s:%Y' "$CORE_DIR/starfarer_obf.jar" 2>/dev/null || ls -l "$CORE_DIR/starfarer_obf.jar")"
PREP_STAMP="$CORE_DIR|$STAMP_OBF"
MARKER_FILE="$WORK_CORE/.prepared_source"
NEED_SYNC=1
if [ -f "$MARKER_FILE" ] && [ -f "$WORK_CORE/starfarer_obf.jar" ]; then
    OLD_STAMP="$(cat "$MARKER_FILE" 2>/dev/null || true)"
    if [ "$OLD_STAMP" = "$PREP_STAMP" ]; then
        NEED_SYNC=0
    fi
fi

if [ "$NEED_SYNC" -eq 1 ]; then
    echo "[ss-server] Preparing Linux runtime core in $WORK_CORE ..."
    shopt -s nullglob
    for item in "$CORE_DIR"/*.jar "$CORE_DIR"/*.json "$CORE_DIR"/*.txt; do
        if command -v rsync >/dev/null 2>&1; then
            rsync -a "$item" "$WORK_CORE/"
        else
            cp -a "$item" "$WORK_CORE/"
        fi
    done
    shopt -u nullglob
    for dir in data graphics sounds native; do
        if [ -d "$CORE_DIR/$dir" ]; then
            if command -v rsync >/dev/null 2>&1; then
                rsync -a "$CORE_DIR/$dir/" "$WORK_CORE/$dir/"
            else
                mkdir -p "$WORK_CORE/$dir"
                cp -a "$CORE_DIR/$dir/." "$WORK_CORE/$dir/"
            fi
        fi
    done
    printf '%s' "$PREP_STAMP" > "$MARKER_FILE"
fi
mkdir -p "$WORK_CORE/native/linux"

CFG_FILE="$SRV_DIR/server.properties"
if [ ! -f "$CFG_FILE" ]; then
    CFG_FILE="$DATA_DIR/server.properties"
fi

CP="$SRV_DIR/ss-server.jar:$SRV_DIR/lwjgl-headless.jar:$CORE_DIR/janino.jar:$CORE_DIR/commons-compiler.jar:$CORE_DIR/commons-compiler-jdk.jar:$CORE_DIR/starfarer.api.jar:$CORE_DIR/starfarer_obf.jar:$CORE_DIR/jogg-0.0.7.jar:$CORE_DIR/jorbis-0.0.15.jar:$CORE_DIR/json.jar:$CORE_DIR/jinput.jar:$CORE_DIR/log4j-1.2.9.jar:$CORE_DIR/lwjgl_util.jar:$CORE_DIR/fs.sound_obf.jar:$CORE_DIR/fs.common_obf.jar:$CORE_DIR/xstream-1.4.10.jar:$CORE_DIR/txw2-3.0.2.jar:$CORE_DIR/jaxb-api-2.4.0-b180830.0359.jar:$CORE_DIR/webp-imageio-0.1.6.jar"

XMS="${SS_SERVER_XMS:-512m}"
XMX="${SS_SERVER_XMX:-2048m}"

JAVA_ARGS=(
    -noverify
    -XX:+UnlockDiagnosticVMOptions
    -XX:-BytecodeVerificationLocal
    -XX:-BytecodeVerificationRemote
    "-Xmx$XMX"
    "-Xms$XMS"
    -Djava.library.path=native/linux
    -Djava.util.Arrays.useLegacyMergeSort=true
    --enable-preview
    --add-opens=java.base/sun.nio.ch=ALL-UNNAMED
    --add-opens=java.base/java.nio=ALL-UNNAMED
    --add-opens=java.base/java.util=ALL-UNNAMED
    --add-opens=java.base/java.util.concurrent=ALL-UNNAMED
    --add-opens=java.base/java.util.concurrent.locks=ALL-UNNAMED
    --add-opens=java.base/jdk.internal.ref=ALL-UNNAMED
    --add-opens=java.base/java.lang.reflect=ALL-UNNAMED
    --add-opens=java.base/java.lang.ref=ALL-UNNAMED
    --add-opens=java.base/java.text=ALL-UNNAMED
    --add-opens=java.desktop/java.awt.font=ALL-UNNAMED
    --add-opens=java.desktop/java.awt=ALL-UNNAMED
    --add-exports=java.base/jdk.internal.ref=ALL-UNNAMED
    --add-exports=java.base/jdk.internal.misc=ALL-UNNAMED
    --add-exports=java.base/sun.nio.ch=ALL-UNNAMED
    "-Dss.server.config=$CFG_FILE"
    "-Dcom.fs.starfarer.settings.paths.logs=$DATA_DIR/logs"
    "-Dcom.fs.starfarer.settings.paths.saves=$DATA_DIR/saves"
    "-Dcom.fs.starfarer.settings.paths.screenshots=$DATA_DIR/screenshots"
    "-Dcom.fs.starfarer.settings.paths.mods=$DATA_DIR/mods"
    -cp "$CP"
    ssmp.server.SsServerMain
)

cd "$WORK_CORE"
if [ -z "${DISPLAY:-}" ]; then
    if command -v xvfb-run >/dev/null 2>&1; then
        exec xvfb-run -a -s "-screen 0 1024x768x24" "$JAVA_EXE" "${JAVA_ARGS[@]}"
    else
        echo "[ERROR] No DISPLAY found on headless Linux. Install xvfb first (Debian/Ubuntu: sudo apt-get install -y xvfb | CentOS/RHEL: sudo dnf install -y xorg-x11-server-Xvfb)." >&2
        exit 1
    fi
fi

exec "$JAVA_EXE" "${JAVA_ARGS[@]}"