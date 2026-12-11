import sys, os, zipfile
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from dexscan import load

APK = r"E:\Android\app\bilibili\BRX\01-official\iBiliPlayer-release-9.22.0-b32282519.apk"

# 1) which classes mention "main_preferences"
print("=== string 'main_preferences' holders ===")
for name, dex in load(APK):
    n = dex.data.count(b"main_preferences")
    if n:
        print(f"  {name}: {n} occurrence(s)")

# 2) androidx.preference.Preference public methods we need
print()
print("=== Preference / PreferenceScreen API in host ===")
WANT = {
    "Landroidx/preference/Preference;",
    "Landroidx/preference/PreferenceScreen;",
    "Landroidx/preference/PreferenceFragmentCompat;",
    "Landroidx/preference/PreferenceGroup;",
}
for name, dex in load(APK):
    for desc, sup, cdo, ifaces in dex.classes():
        if desc not in WANT or not cdo:
            continue
        hits = []
        for idx, acc, code, is_static in dex.class_methods(cdo):
            cls, mname, ret, params = dex.method(idx)
            if mname in (
                "setFragment", "getFragment", "setLayoutResource", "setTitle", "setSummary",
                "setKey", "setOrder", "setPersistent", "setSelectable", "addPreference",
                "setPreferencesFromResource", "addPreferencesFromResource",
                "onPreferenceStartFragment", "onPreferenceTreeClick", "setPreferenceScreen",
                "findPreference", "getPreferenceScreen", "setVisible", "setEnabled",
                "setOnPreferenceClickListener", "getPreferenceCount", "getPreference",
                "addPreference", "removePreference", "setIcon",
            ):
                hits.append(f"    {mname}{params} -> {ret}")
        if hits:
            print(f"[{name}] {desc} extends {sup}")
            for h in sorted(set(hits)):
                print(h)
