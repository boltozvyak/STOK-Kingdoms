#!/usr/bin/env bash
set -euo pipefail
qa=$(cd "$(dirname "$0")" && pwd)
root=$(cd "${1:-$qa/../..}" && pwd)
res="$root/residents/src/main/java/ru/stok/residents/Residents.java"
layout=${WEB_LAYOUT:-}
if [[ -n "$layout" && "$layout" != /* ]]; then layout="$PWD/$layout"; fi
out=$(mktemp -d)
trap 'rm -rf -- "$out"' EXIT
out=$(cd "$out" && pwd)
mkdir -p "$out/tmp" "$out/generated"
compile() { java -m jdk.compiler/com.sun.tools.javac.Main -encoding UTF-8 -d "$out" "$@"; }
run() { java -ea -Djava.io.tmpdir="$out/tmp" -cp "$out" "$@"; }
java -version
core="$root/src/main/java/ru/stok/kingdoms/core"
prefix=
if [[ -f "$core/CoreData.java" ]]; then
    prefix=ru.stok.kingdoms.core.
    for f in "$qa"/Web*.java; do
        { echo 'package ru.stok.kingdoms.core;'; cat "$f"; } > "$out/generated/${f##*/}"
    done
    cd "$out"
    mkdir -p stokkingdoms/core
    cp "$root"/src/main/resources/stokkingdoms/core/{production.csv,rules.properties,messages_ru.properties,mill.txt,crossing.txt} stokkingdoms/core/
    cp -R stokkingdoms/core data
    compile "$core"/{CoreData,Mill,Production,Warehouse,Settlement,Supply,Relocation}.java generated/*.java
else
    cd "$root"
    compile Mill.java Production.java Warehouse.java Settlement.java Supply.java Relocation.java "$qa"/Web*.java
fi
run "${prefix}WebStatus"
run "${prefix}WebShifts"
run "${prefix}WebRecovery" "$qa/fixtures/e1.b64"
compile "$qa/optional/WebSites.java"
run WebSites "$layout"
if [[ -f "$res" ]]; then
    compile -cp "$out" "$res" "$qa/optional/WebResidents.java"
    run WebResidents "$layout"
else
    echo 'SKIP W86 Residents.java missing'
fi
