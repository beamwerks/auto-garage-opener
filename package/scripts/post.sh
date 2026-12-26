#!/system/bin/sh
# After install or update, before the services start. The gps service runs as uid system,
# so it must be able to read the jar.
D=/data/nemesis/apps/garage.field
chmod 755 $D $D/bin $D/svc $D/scripts
chmod 644 $D/garage.jar $D/roots.pem
# an older optimized copy of the jar is rebuilt from the new one
rm -f /data/dalvik-cache/data@nemesis@apps@garage.field@garage.jar@classes.dex
exit 0
