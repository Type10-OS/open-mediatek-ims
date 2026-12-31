#!/bin/bash
# SPDX-License-Identifier: MIT
# Runs the service on the PC against Android's own IMS classes and a simulated radio. Needs a tree in
# which the framework has been built.
# Usage: test.sh TREE OUT_DIR [verbose]
set -euo pipefail
tree=$1
here=$(cd "$(dirname "$0")" && pwd)
mkdir -p "$2"
out=$(cd "$2" && pwd)/test
bin=$tree/out/host/linux-x86/bin
jdk=$tree/prebuilts/jdk/jdk21/linux-x86/bin
inter=$tree/out/soong/.intermediates
framework=$inter/frameworks/base/framework-minus-apex/android_common/combined/framework.jar
connectivity_dir=$inter/packages/modules/Connectivity/framework/framework-connectivity-pre-jarjar
connectivity=$connectivity_dir/android_common/combined/framework-connectivity-pre-jarjar.jar
ims=$inter/frameworks/opt/net/ims/ims-common/android_common/combined/ims-common.jar

rm -rf "$out"
mkdir -p "$out"/{gen,classes}
find "$here/../aidl" -name '*.aidl' -print0 | xargs -0 "$bin/aidl" --lang=java --structured \
    --stability=vintf --min_sdk_version=37 --omit_invocation \
    -I "$here/../aidl" -I "$tree/hardware/interfaces/radio/aidl" -o "$out/gen"
find "$out/gen" "$here/../src" "$here/fakes" "$here/src" -name '*.java' > "$out/sources"
"$jdk/javac" -nowarn -Xlint:-options -proc:none -classpath "$connectivity:$framework:$ims" \
    -d "$out/classes" "@$out/sources"
"$jdk/java" ${3:+-Dverbose=true} -Xmx512m -cp "$out/classes:$connectivity:$framework:$ims" \
    org.type10.mediatekims.Tests
