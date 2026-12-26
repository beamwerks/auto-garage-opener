#!/system/bin/sh
# Service garage.field/geofence (root): watches the GPS and calls the open and close URLs.
# Log: /data/nemesis/logs/garage.field/geofence.log
exec /system/bin/sh /data/nemesis/apps/garage.field/bin/run.sh daemon
