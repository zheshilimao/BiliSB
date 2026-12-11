import sys, os
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from dexscan import load

APK = r"E:\Android\app\bilibili\BRX\01-official\iBiliPlayer-release-9.22.0-b32282519.apk"

IFACE = "Landroidx/preference/PreferenceFragmentCompat$OnPreferenceStartFragmentCallback;"
IFACE2 = "Landroidx/preference/PreferenceFragmentCompat$OnPreferenceStartScreenCallback;"

print("=== implementers ===")
for name, dex in load(APK):
    for desc, sup, cdo, ifaces in dex.classes():
        if IFACE in ifaces or IFACE2 in ifaces:
            print(f"  [{name}] {desc} extends {sup} ifaces={ifaces}")

print()
print("=== PreferenceFragmentCompat.onPreferenceTreeClick / onNavigateToScreen disasm hint ===")
print("(checked separately)")
