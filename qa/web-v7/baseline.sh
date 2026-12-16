# Optional v7 kit checks, sourced inside the temporary directory by run.sh.
if [[ ! -f "$root/validation/Bridge.java" || ! -f "$root/qa/web/WebStatus.java" ]]; then
    omit 'baseline kit absent'
    return
fi
mkdir generated
for source in "$root"/qa/web/Web*.java; do
    # Limit legacy W79 to three pairs per mode in a disposable compilation copy.
    { echo 'package ru.stok.kingdoms.core;'; sed 's/int RUNS = 40;/int RUNS = 3;/' "$source"; } > "generated/${source##*/}"
done
grep -q 'int RUNS = 3;' generated/WebShifts.java || { omit 'unknown W79 limit'; return; }
cp -R "$res/stokkingdoms/core" data || { ((envfail+=1)); return; }
cp -R "$root/residents/data/." data/ || { ((envfail+=1)); return; }
if step compile-controls ENV "${javac_cmd[@]}" -cp new:core -d controls \
     "$root"/residents/tests/*.java "$root"/world/layout/src/main/java/ru/stok/layout/*.java \
     "$root/validation/Bridge.java" generated/*.java "$root"/qa/web/optional/*.java; then
    base=(java -ea -Djava.io.tmpdir="$tmp/io" -cp "$tmp/controls:$tmp/new:$tmp/core:$res")
    step Residents MODEL "${base[@]}" ru.stok.residents.Check
    step Bridge MODEL "${base[@]}" ru.stok.kingdoms.Bridge
    step W78 MODEL "${base[@]}" ru.stok.kingdoms.core.WebStatus
    step W79-81 MODEL "${base[@]}" ru.stok.kingdoms.core.WebShifts
    step W82-84 MODEL "${base[@]}" ru.stok.kingdoms.core.WebRecovery "$root/qa/web/fixtures/e1.b64"
    step W85 MODEL "${base[@]}" WebSites "$root/sites.csv"
    step W86 MODEL "${base[@]}" WebResidents "$root/sites.csv"
fi
if step compile-minimal ENV "${javac_cmd[@]}" -cp old -d minimal "$root/validation/Old.java"; then
    cp "$root/sites.csv" . || { ((envfail+=1)); return; }
    if step minimal-write MODEL java -cp minimal:old Old minimal.bin; then
        step minimal-read MODEL java -cp minimal:new Old minimal.bin read
    fi
fi
