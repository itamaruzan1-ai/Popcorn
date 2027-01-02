P=com.ozan.popcorn
pip install -q cryptography --break-system-packages 2>/dev/null || pip install -q cryptography
adb install -r app/build/outputs/apk/release/app-release.apk; adb logcat -c; adb forward tcp:47815 tcp:47815
s() { adb exec-out screencap -p > shots/$1.png; }; k() { adb shell input keyevent $1; }
adb shell am start -n $P/.MainActivity; sleep 12
g() { adb shell am start -S -n $P/.MainActivity --es open genre:$1; sleep $(($2+6)); }
for n in 1 2; do k 20; sleep 1; done; k 19; k 20; sleep .3; k 21; adb shell screenrecord --time-limit 12 --bit-rate 9000000 /sdcard/a.mp4 & sleep 2; for n in 1 2 3 4; do k 21; sleep 2.3; done; wait; adb pull /sdcard/a.mp4 shots/a.mp4
g comedy 12; k 20; sleep 2; adb shell screenrecord --time-limit 14 --bit-rate 9000000 /sdcard/b.mp4 & sleep 1; k 20; sleep 4; k 20; sleep 4; k 21; sleep 5; wait; adb pull /sdcard/b.mp4 shots/b.mp4
g action 12; k 20; sleep 1; k 20; sleep 1.4; s 20; sleep .7; s 21; sleep .6; s 22; s 23
adb logcat -d | grep -E "FATAL|AndroidRuntime: (java|	at|Caused|Process)|Popcorn *:" | grep -v "Nsd" | tail -60 >> shots/log.txt
true
