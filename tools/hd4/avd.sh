#!/usr/bin/env bash
set -euo pipefail
umask 077
src="$PWD/tools/hd4"
export NF_HOST_REGRESSION=1 GOWORK=off GOTOOLCHAIN=local
source buildScript/lib/core/get_source_env.sh
test "$NF_HD3_EMBEDDED" == 1
bash buildScript/lib/core/get_source.sh
work="$RUNNER_TEMP/hd4"
mkdir -p "$work"/{classes,assets,lib}
aar=$(find native -name libcore.aar -print -quit)
grep -Fx "source=$NF_CORE_COMMIT" "$(dirname "$aar")/nf-embedded-build-info.txt"
unzip -q "$aar" classes.jar 'jni/x86_64/*.so' -d "$work"
cd "$work"
mv jni/x86_64 lib/
phase=compile
trap 'echo "::error title=HD4::$phase failed at line $LINENO"' ERR
image='system-images;android-35;default;x86_64'
sudo chown "$USER" /dev/kvm
sdkmanager 'platforms;android-35' 'build-tools;35.0.1' platform-tools emulator "$image"
bt="$ANDROID_HOME/build-tools/35.0.1"
jar="$ANDROID_HOME/platforms/android-35/android.jar"
javac -source 11 -target 11 -classpath "$jar:classes.jar" -d classes "$src/Hd.java" \
    "$src/../../app/src/main/java/com/niefigger/hub/bg/HandshakeSocket.java"
"$bt/d8" --min-api 28 --lib "$jar" --output . classes/org/nf/*.class classes/com/niefigger/hub/bg/*.class classes.jar
export ANDROID_AVD_HOME="$work/avds"
mkdir -p "$ANDROID_AVD_HOME"
avdmanager create avd -n hd4 -k "$image" --device pixel_6 <<<no
"$ANDROID_HOME/emulator/emulator" -avd hd4 -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader -cores 2 >emulator.log 2>&1 &
pid=$!
cleanup() {
  adb emu kill >/dev/null 2>&1 || true
  if [[ -n "${host:-}" ]];then kill "$host" 2>/dev/null || true;fi
}
trap cleanup EXIT
phase=host
(cd "$NF_CORE_SOURCE/sing-box" && go test -mod=readonly -tags with_gvisor,with_wireguard,with_quic,with_masque,badlinkname,tfogo_checklinkname0,nf_hd3_host -c -o "$work/host" ./transport/wireguard)
for i in {1..100};do
  kill -0 "$pid"
  [[ "$(adb shell getprop sys.boot_completed 2>/dev/null|tr -d '\r')" != 1 ]] || break
  sleep 3
done
python3 "$src/instrumentation/run.py" "$(adb get-serialno)"
adb shell input keyevent 82
adb shell settings put global captive_portal_mode 0
HD3_FIXTURE="$work/fixture" ./host -test.run '^TestHD3Host$' -test.v >host.log 2>&1 &
host=$!
for i in {1..60};do test ! -s fixture || break; kill -0 "$host";sleep .2;done
python3 "$src/profiles.py" assets
phase=apk
"$bt/aapt2" link -o lab.apk -I "$jar" --manifest "$NF_CORE_CHECKOUT/buildScript/hd3/AndroidManifest.xml" -A assets
zip -q lab.apk classes.dex lib/x86_64/*.so
keytool -genkeypair -keystore lab.jks -alias lab -keyalg RSA -validity 1 -dname CN=DisposableLab -storepass android -keypass android
"$bt/apksigner" sign --ks lab.jks --ks-pass pass:android lab.apk
adb install lab.apk
adb shell appops set --user 0 org.nf ACTIVATE_VPN allow
sleep 2
phase=vpn
adb logcat -c
adb shell am start -W -n 'org.nf/.Hd\$Start'
for i in {1..100};do
  adb logcat -d -s HD4:I >events
  if grep -qE 'PASS|FAIL' events;then break;fi
  if [[ $i == 4 ]] && adb shell dumpsys window | grep 'mCurrentFocus' | grep -q 'com.android.vpndialogs';then
    adb shell uiautomator dump /data/local/tmp/ui.xml
    adb exec-out cat /data/local/tmp/ui.xml | python3 -c '
import re, subprocess, sys, xml.etree.ElementTree as et
for n in et.fromstring(sys.stdin.buffer.read()).iter("node"):
    if n.get("package")=="com.android.vpndialogs" and n.get("resource-id")=="android:id/button1":
        x,y,a,b=map(int,re.findall("[0-9]+",n.get("bounds")))
        subprocess.run(["adb","shell","input","tap",str((x+a)//2),str((y+b)//2)],check=True)
        break'
  fi
  sleep 1
done
grep 'HD4' events |cut -c1-150|paste -sd '|'|while read -r line;do echo "::notice title=Embedded::$line";done || true
grep -q 'PASS protected=6' events
test "$(grep -c 'tcp_in_tun' events)" == 2
test "$(grep -c 'dns_in_tun' events)" == 2
test "$(grep -c 'stages_verified=10' events)" == 2
test "$(grep -c 'reset_closed_vpn_retained' events)" == 2
grep -q 'direct_refused' events
touch fixture.done
wait "$host"
host=
grep -E 'direct_drop_seen|peer_generation=' host.log|while read -r line;do echo "::notice title=Peer::$line";done
