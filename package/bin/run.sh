#!/system/bin/sh
# Starts garage.jar under app_process, the way /system/bin/am starts am.jar.
#   sh bin/run.sh daemon|keepgps|test|open|close|sethome|gps
D=${GARAGE_HOME:-/data/nemesis/apps/garage.field}
export GARAGE_HOME=$D
[ -n "$ANDROID_ROOT" ] || export ANDROID_ROOT=/system
[ -n "$ANDROID_DATA" ] || export ANDROID_DATA=/data
# The nemesis command (status line, Set Home) is in /data/nemesis/bin. Buttons have it on PATH;
# a service may not.
case ":$PATH:" in *:/data/nemesis/bin:*) ;; *) export PATH=/data/nemesis/bin:${PATH:-/system/bin:/system/xbin} ;; esac
# init gives every service BOOTCLASSPATH; this is the Gen5W list, in case it is missing.
[ -n "$BOOTCLASSPATH" ] || export BOOTCLASSPATH=/system/framework/core.jar:/system/framework/conscrypt.jar:/system/framework/okhttp.jar:/system/framework/core-junit.jar:/system/framework/bouncycastle.jar:/system/framework/ext.jar:/system/framework/framework.jar:/system/framework/framework2.jar:/system/framework/telephony-common.jar:/system/framework/voip-common.jar:/system/framework/mms-common.jar:/system/framework/android.policy.jar:/system/framework/services.jar:/system/framework/apache-xml.jar:/system/framework/webviewchromium.jar:/system/framework/automotive.jar
export CLASSPATH=$D/garage.jar
exec /system/bin/app_process /system/bin com.beamwerks.garage.Main "$@"
