import sys

path = sys.argv[1]
mode = sys.argv[2] if len(sys.argv) > 2 else "auto"
key = sys.argv[3] if len(sys.argv) > 3 else "sb_mode_intro"

data = open(path, encoding="utf-8").read()
entry = f'    <string name="{key}">{mode}</string>\n'
if f'name="{key}"' in data:
    import re
    data = re.sub(rf'    <string name="{key}">[^<]*</string>\n', entry, data)
else:
    data = data.replace("</map>", entry + "</map>")
open(path, "w", encoding="utf-8", newline="\n").write(data)
print(data)
