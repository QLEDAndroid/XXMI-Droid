#!/system/bin/sh
SKIPUNZIP=0

ui_print "- Installing XXMI-Droid Zygisk Injector (arm64-v8a)"
set_perm_recursive "$MODPATH" 0 0 0755 0644
if [ -d "$MODPATH/zygisk" ]; then
  set_perm_recursive "$MODPATH/zygisk" 0 0 0755 0755
fi
ui_print "- Reboot device to activate Zygisk injection"
