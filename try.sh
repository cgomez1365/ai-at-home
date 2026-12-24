#!/bin/sh
set -e
cd "$(dirname "$0")"
rm -rf out && mkdir out
javac -encoding UTF-8 -nowarn -d out src/com/brokengear/aiathome/*.java
exec java -cp out com.brokengear.aiathome.AtHome "$@"
