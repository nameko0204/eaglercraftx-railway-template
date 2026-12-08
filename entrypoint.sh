#!/bin/sh
# EaglercraftX Browser Server entrypoint
# - seeds /data from the image's pre-patched seed on first boot (marker-guarded,
#   never re-fires after the first boot: plugin configs and worlds persist on the volume)
# - computes the JVM heap from the container cgroup memory limit:
#     heap = clamp(1/2 x cgroup limit, floor 512M, cap 4096M), -Xms256m, NO AlwaysPreTouch
# - prints the Eaglercraft join banner, then execs Paper 1.12.2 (EaglerXServer injected)

set -eu

cd /data

# ---- one-time seed (first boot only) ----
if [ ! -f /data/.seed-complete ]; then
    echo "[entrypoint] first boot: seeding /data from the pre-patched image seed"
    cp -a /opt/seed/. /data/
    touch /data/.seed-complete
else
    echo "[entrypoint] seed already present: keeping existing world, plugins, and configs"
fi

# ---- one-shot restore from a backup zip (set RESTORE_BACKUP_URL; runs once per URL) ----
# Current worlds are moved aside (never deleted) to <name>.pre-restore-<time>.
restore_backup() {
    URL="$1"
    TS=$(date +%Y%m%d-%H%M%S)
    W=/tmp/restore
    rm -rf "$W" && mkdir -p "$W" || return 1
    echo "[restore] downloading backup"
    curl -fsSL --retry 3 --max-time 900 -o "$W/b.zip" "$URL" || return 1
    echo "[restore] extracting worlds and player data"
    unzip -q -o "$W/b.zip" '*/world/*' '*/world_nether/*' '*/world_the_end/*' \
        '*/plugins/AuthMe/authme.db' '*/usercache.json' '*/banned-players.json' '*/banned-ips.json' \
        -d "$W/x" || return 1
    ROOT=$(dirname "$(find "$W/x" -type f -path '*/world/level.dat' | head -n1)")
    ROOT=$(dirname "$ROOT")
    [ -d "$ROOT/world" ] || { echo "[restore] no world/ in backup"; return 1; }
    for d in world world_nether world_the_end; do
        [ -d "$ROOT/$d" ] || continue
        [ -d "/data/$d" ] && mv "/data/$d" "/data/$d.pre-restore-$TS"
        mv "$ROOT/$d" "/data/$d"
        echo "[restore] restored $d"
    done
    for f in plugins/AuthMe/authme.db usercache.json banned-players.json banned-ips.json; do
        if [ -f "$ROOT/$f" ]; then
            mkdir -p "/data/$(dirname "$f")"
            [ -f "/data/$f" ] && cp "/data/$f" "/data/$f.pre-restore-$TS"
            cp "$ROOT/$f" "/data/$f"
            echo "[restore] restored $f"
        fi
    done
    rm -rf "$W"
}

# Set CLEAN_PRE_RESTORE=1 to permanently delete the old worlds kept aside by a restore.
if [ "${CLEAN_PRE_RESTORE:-}" = "1" ]; then
    rm -rf /data/*.pre-restore-* && echo "[entrypoint] removed *.pre-restore-* backups"
fi

if [ -n "${RESTORE_BACKUP_URL:-}" ]; then
    MARK="/data/.restored-$(printf '%s' "$RESTORE_BACKUP_URL" | cksum | cut -d' ' -f1)"
    if [ ! -f "$MARK" ]; then
        if restore_backup "$RESTORE_BACKUP_URL"; then
            touch "$MARK"
            echo "[restore] done"
        else
            echo "[restore] FAILED - starting with the existing data (nothing was deleted)"
            rm -rf /tmp/restore
        fi
    else
        echo "[restore] this backup was already restored: skipping"
    fi
fi

# ---- always refresh our own plugin (existing volumes never re-seed) ----
mkdir -p /data/plugins && cp /opt/AdminTag.jar /data/plugins/AdminTag.jar \
    && cp /opt/IllusionStar.jar /data/plugins/IllusionStar.jar
cp /opt/seed/server-icon.png /data/server-icon.png

# ---- cgroup-aware heap ----
read_mem_max() {
    # cgroup v2, then v1; "max" (v2) and 9223372036854775807 (v1) mean unlimited
    if [ -r /sys/fs/cgroup/memory.max ]; then
        M=$(cat /sys/fs/cgroup/memory.max 2>/dev/null || echo 0)
    elif [ -r /sys/fs/cgroup/memory/memory.limit_in_bytes ]; then
        M=$(cat /sys/fs/cgroup/memory/memory.limit_in_bytes 2>/dev/null || echo 0)
    else
        M=0
    fi
    case "$M" in
        ''|max|*[!0-9]*) M=0 ;;
    esac
    if [ "$M" -gt 9000000000000000 ]; then M=0; fi
    echo "$M"
}

MEM_LIMIT=$(read_mem_max)
if [ "$MEM_LIMIT" -le 0 ]; then
    # unknown limit (local run outside a cgroup): assume a 4 GB cap
    MEM_LIMIT=$((4 * 1000 * 1000 * 1000))
    echo "[entrypoint] no cgroup limit found: assuming 4 GB cap"
fi

HALF=$((MEM_LIMIT / 2))
FLOOR=$((512 * 1024 * 1024))
CAP=$((4096 * 1024 * 1024))

HEAP=$HALF
if [ "$HEAP" -lt "$FLOOR" ]; then HEAP=$FLOOR; fi
if [ "$HEAP" -gt "$CAP" ]; then HEAP=$CAP; fi
HEAP_MB=$((HEAP / 1024 / 1024))

MEM_LIMIT_MB=$((MEM_LIMIT / 1024 / 1024))
echo "[entrypoint] container memory limit: ${MEM_LIMIT_MB}MB -> JVM heap: -Xms256m -Xmx${HEAP_MB}M (no AlwaysPreTouch)"

# ---- join banner (K5) ----
DOMAIN="${RAILWAY_PUBLIC_DOMAIN:-}"
if [ -n "$DOMAIN" ]; then
    echo ""
    echo "=============================================================="
    echo "  EAGLERCRAFT JOIN URL: wss://$DOMAIN"
    echo "=============================================================="
    echo ""
    echo "  Browser players:"
    echo "    1. Open https://eaglercraft.com and grab the Eaglercraft 1.12.2 client"
    echo "    2. Direct Connect to:  wss://$DOMAIN"
    echo "    3. In game, run:  /register <password> <password>"
    echo "       (choose your own password - you are the first player here,"
    echo "        this account is yours: change-it-now is the whole point)"
    echo ""
    echo "  Java Edition players (any version 1.8 - latest via ViaVersion):"
    TCPD="${RAILWAY_TCP_PROXY_DOMAIN:-}"
    TCPP="${RAILWAY_TCP_PROXY_PORT:-}"
    if [ -n "$TCPD" ] && [ -n "$TCPP" ]; then
        echo "    Connect to the TCP proxy host:port from your Variables tab:"
        echo "      $TCPD:$TCPP"
    else
        echo "    TCP proxy host:port appear in the Variables tab as"
        echo "    RAILWAY_TCP_PROXY_DOMAIN and RAILWAY_TCP_PROXY_PORT"
    fi
    echo ""
else
    echo "=============================================================="
    echo "  EAGLERCRAFT JOIN URL: (RAILWAY_PUBLIC_DOMAIN not set yet)"
    echo "  Railway generates the domain on first deploy - redeploy once"
    echo "  or check the Settings > Networking tab for your public domain."
    echo "=============================================================="
fi

# ---- exec Paper (nogui flags; heap above; JAVA_ARGS override optional) ----
JAVA_ARGS_EXTRA="${JAVA_ARGS:-}"
run_server() {
  java -Xms256m -Xmx${HEAP_MB}M \
    -XX:+UseG1GC -XX:+ParallelRefProcEnabled \
    -XX:+UnlockExperimentalVMOptions \
    -XX:MaxGCPauseMillis=200 \
    -XX:+DisableExplicitGC \
    -XX:G1NewSizePercent=30 -XX:G1MaxNewSizePercent=40 \
    -XX:G1HeapRegionSize=8M -XX:G1ReservePercent=20 \
    -XX:InitiatingHeapOccupancyPercent=15 \
    -Dsun.jnu.encoding=UTF-8 -Dfile.encoding=UTF-8 \
    -Dcom.mojang.eula.agree=true \
    -DPaper.IgnoreJavaVersion=true \
    $JAVA_ARGS_EXTRA \
    -jar /data/server.jar nogui
}

# ---- supervise: /refresh in game writes /data/.restart-requested, then stops the
# server; we start it again inside the same container (world stays on the volume).
# SIGTERM from Railway is forwarded to java so a normal stop still saves the world.
JPID=""
trap 'if [ -n "$JPID" ]; then kill -TERM "$JPID" 2>/dev/null; wait "$JPID" 2>/dev/null; fi; exit 0' TERM INT
# Console input: write a command into /data/console.in (railway ssh) and Paper runs it.
# Opened read-write so the pipe never reports EOF between writes.
[ -p /data/console.in ] || { rm -f /data/console.in; mkfifo /data/console.in; }
exec 3<>/data/console.in

while true; do
    rm -f /data/.restart-requested
    run_server <&3 &
    JPID=$!
    CODE=0
    wait "$JPID" || CODE=$?
    JPID=""
    if [ -f /data/.restart-requested ]; then
        echo "[entrypoint] restart requested in game: starting the server again"
        continue
    fi
    exit "$CODE"
done
