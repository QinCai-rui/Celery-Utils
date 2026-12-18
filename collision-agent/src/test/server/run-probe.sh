#!/usr/bin/env bash
set -euo pipefail

# Requires an already unpacked Purpur 26.3 build 2662 runtime and both built jars.
: "${JAVA_HOME:?Set JAVA_HOME to JDK 25}"
: "${PURPUR_RUNTIME:?Set PURPUR_RUNTIME to the unpacked runtime directory}"
: "${PURPUR_JAR:?Set PURPUR_JAR to the Purpur 2662 bootstrap jar}"
ROOT="$(cd "$(dirname "$0")/../../../.." && pwd)"
WORK="$(mktemp -d /tmp/opencode/celery-farm-probe.XXXXXXXX)"
trap 'rm -rf -- "$WORK"' EXIT
mkdir -p "$WORK/server/plugins/CeleryUtils/modules/farm-animals" "$WORK/classes"
cp -a --reflink=auto "$PURPUR_RUNTIME"/. "$WORK/server/"
cp "$ROOT/target/CeleryUtils-1.0.0-SNAPSHOT.jar" "$WORK/server/plugins/"
CP="$(find "$PURPUR_RUNTIME/libraries" -name '*.jar' -printf '%p:')$PURPUR_RUNTIME/versions/26.3/purpur-26.3.jar"
"$JAVA_HOME/bin/javac" -cp "$CP" -d "$WORK/classes" "$ROOT/collision-agent/src/test/server/FarmAnimalProbe.java"
cat > "$WORK/classes/plugin.yml" <<'EOF'
name: FarmAnimalProbe
version: '1'
main: probe.FarmAnimalProbe
api-version: '1.21'
depend: [CeleryUtils]
EOF
"$JAVA_HOME/bin/jar" cf "$WORK/server/plugins/FarmAnimalProbe.jar" -C "$WORK/classes" .
cp "$ROOT/src/main/resources/config.yml" "$WORK/server/plugins/CeleryUtils/config.yml"
sed -i '/farm-animals:/{n;s/enabled: false/enabled: true/;}' "$WORK/server/plugins/CeleryUtils/config.yml"
sed -i '/update-checker:/{n;s/enabled: true/enabled: false/;}' "$WORK/server/plugins/CeleryUtils/config.yml"
cat > "$WORK/server/plugins/CeleryUtils/modules/farm-animals/config.yml" <<'EOF'
config-version: 1
radius: 4
interval-ticks: 40
reduced-from: 2
quiet-from: 3
minimal-from: 4
reduce-pushing: true
collision-from: 2
species: [CHICKEN, COW, PIG, SHEEP]
EOF
cat > "$WORK/server/server.properties" <<'EOF'
server-ip=127.0.0.1
server-port=25595
online-mode=false
level-type=minecraft:flat
spawn-protection=0
view-distance=2
simulation-distance=2
enable-rcon=false
enable-query=false
EOF
sed -i "s/server-port=25595/server-port=${PROBE_PORT:-25595}/" "$WORK/server/server.properties"
printf 'eula=true\n' > "$WORK/server/eula.txt"
cd "$WORK/server"
OPTIONS=()
if [[ "${PROBE_NO_AGENT:-false}" == true ]]; then
    OPTIONS+=(-Dcelery.probe.noagent=true)
else
    OPTIONS+=(-javaagent:"$ROOT/collision-agent/target/celery-collision-agent-1.0.0-SNAPSHOT.jar")
fi
timeout 180 "$JAVA_HOME/bin/java" -Xms512M -Xmx2G "${OPTIONS[@]}" -jar "$PURPUR_JAR" --nogui 2>&1 | tee "$WORK/output.log"
grep -q 'FARM_PROBE_PASS:' "$WORK/output.log"
