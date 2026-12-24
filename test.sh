#!/bin/sh
set -e
cd "$(dirname "$0")"
rm -rf out && mkdir out
javac -encoding UTF-8 -nowarn -d out src/com/brokengear/indigo/*.java test/com/brokengear/indigo/*.java
java -cp out com.brokengear.indigo.PhrasebookTest
