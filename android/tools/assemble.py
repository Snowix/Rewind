"""Insert classes.dex and the arm64 native library into the aapt2 output.

the app no longer ships a Google `adb` executable. ADB is implemented
end-to-end as a protocol in Java (AdbClient + AdbUsb), so only libtmdiff.so
has to be page-aligned. Native libraries stay uncompressed for zipalign;
everything else keeps the compression aapt2 chose.
"""
import os
import sys
import zipfile

src, out, dex = sys.argv[1:4]
sos = sys.argv[4:]
if not sos:
    raise SystemExit("need at least one native library")

with zipfile.ZipFile(src, "r") as zin, zipfile.ZipFile(out, "w") as zout:
    for item in zin.infolist():
        info = zipfile.ZipInfo(item.filename, date_time=item.date_time)
        info.compress_type = item.compress_type
        info.external_attr = item.external_attr
        info.internal_attr = item.internal_attr
        info.create_system = item.create_system
        zout.writestr(info, zin.read(item.filename))
    zout.write(dex, "classes.dex", compress_type=zipfile.ZIP_DEFLATED)
    for so in sos:
        zout.write(so, "lib/arm64-v8a/" + os.path.basename(so),
                   compress_type=zipfile.ZIP_STORED)

with zipfile.ZipFile(out) as z:
    names = z.namelist()
    for required in ("classes.dex", "lib/arm64-v8a/libtmdiff.so",
                     "AndroidManifest.xml", "resources.arsc", "assets/www/index.html"):
        if required not in names:
            raise SystemExit("MISSING FROM APK: " + required)
    if any(n.startswith("lib/") and n.endswith("libadb.so") for n in names):
        raise SystemExit("adb executable must not be packaged")
    arsc = z.getinfo("resources.arsc")
    lib = z.getinfo("lib/arm64-v8a/libtmdiff.so")
    print("assembled %d entries" % len(names))
    print("resources.arsc compress_type=%d (0=stored)" % arsc.compress_type)
    print("libtmdiff.so   compress_type=%d (0=stored)" % lib.compress_type)
    for so in sos:
        e = z.getinfo("lib/arm64-v8a/" + os.path.basename(so))
        print("%-14s compress_type=%d size=%d" % (os.path.basename(so), e.compress_type, e.file_size))
    if lib.compress_type != zipfile.ZIP_STORED:
        raise SystemExit("libtmdiff.so must be STORED for 16KB page alignment")
    if arsc.compress_type != zipfile.ZIP_STORED:
        raise SystemExit("resources.arsc must be STORED for targetSdk 30+")
