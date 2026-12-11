import sys, zipfile, re
apk = sys.argv[1]
needle = sys.argv[2].encode()
z = zipfile.ZipFile(apk)
for n in z.namelist():
    if n.endswith(".arsc") or n.endswith(".xml"):
        d = z.read(n)
        if needle in d:
            print(n, len(d))
