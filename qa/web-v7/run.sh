#!/usr/bin/env bash
set -uo pipefail
qa=$(cd "$(dirname "$0")" && pwd) || exit 2
root=$(cd "${1:-$qa/../..}" && pwd) || { echo 'ENV invalid project root'; exit 2; }
tmp=$(mktemp -d) || exit 2
trap 'rm -rf -- "$tmp"' EXIT
tmp=$(cd "$tmp" && pwd)
cd "$tmp" || exit 2
mkdir old new io || exit 2
pkg="$root/src/main/java/ru/stok/kingdoms"
res="$root/src/main/resources"
fix="$qa/fixtures"
model=0 envfail=0 skip=0
step(){
    local id=$1 type=$2 rc
    shift 2
    echo "BEGIN $id"
    timeout -k 3s 60s "$@"
    rc=$?
    if ((rc==0)); then echo "OK $id"; return 0; fi
    if [[ $type == ENV || $rc == 2 || $rc -ge 124 ]]; then
        echo "ENV $id exit=$rc"; ((envfail+=1))
    else
        echo "FAIL $id exit=$rc"; ((model+=1))
    fi
    return 1
}
omit(){ echo "SKIP $*"; ((skip+=1)); }
jvm(){ local set=$1; shift; step "$1-$set" MODEL java -ea -Djava.io.tmpdir="$tmp/io" -cp "$tmp/$set:$res" "$@"; }
javac_cmd=(java -m jdk.compiler/com.sun.tools.javac.Main -source 21 -target 21 -encoding UTF-8)
java -version || exit 2
for set in old new; do
    dir=residents
    [[ $set == old ]] && dir=fallback-residents
    src="$root/$dir/src/main/java/ru/stok/residents"
    if [[ ! -f "$src/Residents.java" ]]; then
        if [[ $set == old ]]; then omit 'fallback unavailable, use frozen fixtures'
        else echo 'ENV candidate missing'; ((envfail+=1)); fi
        continue
    fi
    sha256sum "$src/Residents.java"
    if ! step "compile-$set" ENV "${javac_cmd[@]}" -d "$set" "$src"/*.java "$qa/Legacy.java"; then
        omit "Y1 $set"; continue
    fi
    if [[ $set == old ]]; then
        jvm old Legacy generate "$tmp/io" "$fix/sites.csv" || continue
        if [[ -n ${EXPORT_FIXTURES:-} ]]; then cp io/LEG*.bin "$EXPORT_FIXTURES/" || exit 2; fi
        for f in io/LEG*.bin; do
            cmp "$f" "$fix/${f##*/}" || { echo "ENV fixture drift $f"; ((envfail+=1)); }
        done
    fi
    jvm "$set" Legacy "$set" "$fix"
done
if [[ -f "$fix/SHA256SUMS" ]]; then
    (cd "$fix" && sha256sum -c SHA256SUMS) || ((envfail+=1))
fi
# Additional suites run independently of the migration outcome.
if step compile-core ENV "${javac_cmd[@]}" -d core "$pkg"/core/*.java "$qa/Economy.java"; then
    for mode in direct submit crash; do
        for stock in 0 319 320; do
            step "Y2-$mode-$stock" MODEL java -ea -Djava.io.tmpdir="$tmp/io" -cp "$tmp/core:$res" ru.stok.kingdoms.core.Economy "$mode" "$stock"
        done
    done
else
    omit Y2
fi
for set in old new; do
    if [[ ! -f $set/Legacy.class || ! -f core/ru/stok/kingdoms/core/MineLedger.class ]]; then
        omit "Y3-$set"; continue
    fi
    if ! step "compile-demo-$set" ENV "${javac_cmd[@]}" -cp "$set:core" -d "$set" "$pkg"/Demo{Layout,State}.java "$qa/DemoProbe.java"; then
        omit "Y3-$set"; continue
    fi
    cpDemo="$tmp/$set:$tmp/core:$res"
    demo=(java -ea -Djava.io.tmpdir="$tmp/io" -cp "$cpDemo" ru.stok.kingdoms.DemoProbe)
    if step "Y3-$set-write" MODEL "${demo[@]}" write "$tmp/$set.demo"; then
        step "Y3-$set-read" MODEL "${demo[@]}" read "$tmp/$set.demo"
    else omit "Y3-$set-read"; fi
    if [[ $set == new ]]; then
        if [[ -f old.demo ]]; then step Y3-migration MODEL "${demo[@]}" read "$tmp/old.demo"
        else omit Y3-migration; fi
    fi
done
if [[ ${BASELINE:-0} == 1 ]]; then source "$qa/baseline.sh"; fi
echo "SUMMARY failed_suites=$model environment=$envfail skipped_suites=$skip"
((envfail==0)) || exit 2
((model==0)) || exit 1
((skip==0)) || exit 3
exit 0
