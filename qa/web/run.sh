#!/usr/bin/env bash
set -euo pipefail
qa=$(cd "$(dirname "$0")" && pwd)
cd "${1:-$qa/../..}"
out=$(mktemp -d)
trap 'rm -rf -- "$out"' EXIT
mkdir -p "$out/tmp"
set -x
java -version
java -m jdk.compiler/com.sun.tools.javac.Main -encoding UTF-8 -d "$out" Mill.java Production.java Warehouse.java Settlement.java Supply.java Relocation.java "$qa"/*.java
java -ea -Djava.io.tmpdir="$out/tmp" -cp "$out" WebStatus
java -ea -Djava.io.tmpdir="$out/tmp" -cp "$out" WebShifts
java -ea -Djava.io.tmpdir="$out/tmp" -cp "$out" WebRecovery "$qa/fixtures/e1.b64"
