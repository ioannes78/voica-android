import importlib.util
import io
import zipfile
import warnings
import pathlib
import unittest
import xml.etree.ElementTree as ET

spec = importlib.util.spec_from_file_location("coreqa", pathlib.Path(__file__).with_name("verify-stage17-coreqa-apk.py"))
gate = importlib.util.module_from_spec(spec)
spec.loader.exec_module(gate)

BASE = """<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="io.github.ioannes78.voica.coreqa">
<application android:name="io.github.ioannes78.voica.CoreQaPreflightApplication" android:allowBackup="false" android:usesCleartextTraffic="false">
<activity android:name="io.github.ioannes78.voica.MainActivity" android:enabled="false" android:exported="false"/>
<provider android:name="androidx.core.content.FileProvider" android:enabled="false" android:exported="false" android:authorities="io.github.ioannes78.voica.coreqa.fileprovider"/>
<activity android:name="io.github.ioannes78.voica.CoreQaPreflightActivity" android:exported="true"><intent-filter><action android:name="android.intent.action.MAIN"/><category android:name="android.intent.category.LAUNCHER"/></intent-filter></activity>
</application></manifest>"""

class TestManifestGate(unittest.TestCase):
    def test_accepts_only_preflight(self):
        gate.check_manifest(ET.fromstring(BASE))

    def test_library_candidate_has_separate_exact_mode(self):
        library = BASE.replace("CoreQaPreflightApplication", "CoreQaLibraryApplication").replace(
            "CoreQaPreflightActivity", "CoreQaLibraryActivity")
        gate.check_manifest(ET.fromstring(library), "library")
        with self.assertRaises(AssertionError):
            gate.check_manifest(ET.fromstring(library))
        with self.assertRaises(AssertionError):
            gate.check_manifest(ET.fromstring(BASE), "library")

    def test_catalog_gate_rejects_missing_truncated_same_size_tamper_and_duplicates(self):
        for entries in ([], [b""], [b"x" * gate.CATALOG_BYTES],
                        [b"x" * gate.CATALOG_BYTES, b"x" * gate.CATALOG_BYTES]):
            with self.subTest(entries=len(entries)):
                packed = io.BytesIO()
                with zipfile.ZipFile(packed, "w") as z:
                    with warnings.catch_warnings():
                        warnings.simplefilter("ignore", UserWarning)
                        for entry in entries:
                            z.writestr(gate.CATALOG_ASSET, entry)
                with zipfile.ZipFile(packed) as z:
                    with self.assertRaises(AssertionError):
                        gate.check_catalog_asset(z, "library")
                    if entries:
                        with self.assertRaises(AssertionError):
                            gate.check_catalog_asset(z, "preflight")
                    else:
                        gate.check_catalog_asset(z, "preflight")

    def test_rejects_mutations(self):
        bad = [
            BASE.replace("CoreQaPreflightApplication", "VoicaApplication"),
            BASE.replace('android:enabled="false"', 'android:enabled="true"', 1),
            BASE.replace("</application>", '<service android:name="x" android:exported="false"/></application>'),
            BASE.replace("</application>", '<receiver android:name="x" android:enabled="true"/></application>'),
            BASE.replace("</application>", '<activity android:name="io.github.ioannes78.voica.Stage17P1LocalLlmActivity" android:enabled="false"/></application>'),
            BASE.replace("</manifest>", '<uses-permission android:name="android.permission.INTERNET"/></manifest>'),
            BASE.replace('android:allowBackup="false"', 'android:allowBackup="true"'),
            BASE.replace("io.github.ioannes78.voica.coreqa.fileprovider", "io.github.ioannes78.voica.qa.fileprovider"),
            BASE.replace('android:exported="false"', 'android:exported="true"', 1),
            BASE.replace("io.github.ioannes78.voica.coreqa\"", "io.github.ioannes78.voica.qa\"", 1),
        ]
        for xml in bad:
            with self.subTest(xml=xml):
                with self.assertRaises(AssertionError):
                    gate.check_manifest(ET.fromstring(xml))
