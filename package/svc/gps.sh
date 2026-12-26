#!/system/bin/sh
# Service garage.field/gps (uid system): keeps the GPS running so fixes keep coming.
# Log: /data/nemesis/logs/garage.field/gps.log
exec /system/bin/sh /data/nemesis/apps/garage.field/bin/run.sh keepgps
