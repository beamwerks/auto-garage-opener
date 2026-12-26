#!/system/bin/sh
# Runs a button's command. NEMESIS shows the first line a button prints and reads errors along
# with it, so errors (a linker warning, a Java trace) go to the log; only our sentence is printed.
#   sh bin/button.sh test|open|close|sethome
L=/data/nemesis/logs/garage.field
[ -d $L ] || L=/data/local/tmp
exec /system/bin/sh /data/nemesis/apps/garage.field/bin/run.sh "$@" 2>>$L/buttons.log
