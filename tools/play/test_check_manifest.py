"""Checks for check-manifest.py: python3 -B tools/play/test_check_manifest.py (stdlib only)."""
import importlib.util
import os
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
spec = importlib.util.spec_from_file_location("check_manifest", os.path.join(HERE, "check-manifest.py"))
cm = importlib.util.module_from_spec(spec)
spec.loader.exec_module(cm)

REVIEWED = """
# comment
permission android.permission.INTERNET
permission android.permission.READ_EXTERNAL_STORAGE maxSdkVersion=32
exported com.example.Main
exported androidx.work.SystemJobService guarded-by=android.permission.BIND_JOB_SERVICE
"""

A = 'xmlns:android="http://schemas.android.com/apk/res/android"'


def manifest(perms='<uses-permission android:name="android.permission.INTERNET"/>'
             '<uses-permission android:name="android.permission.READ_EXTERNAL_STORAGE" android:maxSdkVersion="32"/>',
             app_attrs='android:allowBackup="false" android:usesCleartextTraffic="false" android:networkSecurityConfig="@xml/n"'
                       ' android:dataExtractionRules="@xml/d" android:fullBackupContent="@xml/b"',
             components='<activity android:name="com.example.Main" android:exported="true"/>'
                        '<service android:name="androidx.work.SystemJobService" android:exported="true" android:permission="android.permission.BIND_JOB_SERVICE"/>',
             sdk='<uses-sdk android:minSdkVersion="30" android:targetSdkVersion="36"/>', extra=""):
    return f'<manifest {A} package="p">{sdk}{perms}{extra}<application {app_attrs}>{components}</application></manifest>'


def failures(xml, **kw):
    return [r for r in cm.check(xml, REVIEWED, **kw) if not r.ok]


class CheckManifestTest(unittest.TestCase):
    def test_a_matching_manifest_passes(self):
        self.assertEqual([], failures(manifest()))

    def test_an_extra_permission_fails(self):
        bad = failures(manifest(perms='<uses-permission android:name="android.permission.INTERNET"/>'
                                      '<uses-permission android:name="android.permission.READ_EXTERNAL_STORAGE" android:maxSdkVersion="32"/>'
                                      '<uses-permission android:name="android.permission.CAMERA"/>'))
        self.assertTrue(any("CAMERA" in r.message for r in bad), [r.message for r in bad])

    def test_a_missing_permission_fails_too(self):
        bad = failures(manifest(perms='<uses-permission android:name="android.permission.INTERNET"/>'))
        self.assertTrue(any("READ_EXTERNAL_STORAGE" in r.message for r in bad))

    def test_a_changed_max_sdk_fails(self):
        bad = failures(manifest(perms='<uses-permission android:name="android.permission.INTERNET"/>'
                                      '<uses-permission android:name="android.permission.READ_EXTERNAL_STORAGE" android:maxSdkVersion="33"/>'))
        self.assertTrue(bad)

    def test_a_component_without_an_explicit_exported_fails(self):
        bad = failures(manifest(components='<activity android:name="com.example.Main" android:exported="true"/>'
                                           '<service android:name="androidx.work.SystemJobService" android:exported="true" android:permission="android.permission.BIND_JOB_SERVICE"/>'
                                           '<receiver android:name="x.R"/>'))
        self.assertTrue(any("x.R" in r.message for r in bad))

    def test_a_new_exported_component_fails(self):
        bad = failures(manifest(components='<activity android:name="com.example.Main" android:exported="true"/>'
                                           '<service android:name="androidx.work.SystemJobService" android:exported="true" android:permission="android.permission.BIND_JOB_SERVICE"/>'
                                           '<activity android:name="com.example.Debug" android:exported="true"/>'))
        self.assertTrue(any("com.example.Debug" in r.message for r in bad))

    def test_an_exported_library_component_must_keep_its_guard(self):
        bad = failures(manifest(components='<activity android:name="com.example.Main" android:exported="true"/>'
                                           '<service android:name="androidx.work.SystemJobService" android:exported="true"/>'))
        self.assertTrue(any("guard" in r.message for r in bad))

    def test_debuggable_and_test_only_fail(self):
        self.assertTrue(failures(manifest(app_attrs='android:debuggable="true" android:allowBackup="false" android:usesCleartextTraffic="false"'
                                                     ' android:networkSecurityConfig="@xml/n" android:dataExtractionRules="@xml/d" android:fullBackupContent="@xml/b"')))
        self.assertTrue(failures(manifest(app_attrs='android:testOnly="true" android:allowBackup="false" android:usesCleartextTraffic="false"'
                                                     ' android:networkSecurityConfig="@xml/n" android:dataExtractionRules="@xml/d" android:fullBackupContent="@xml/b"')))

    def test_backup_and_cleartext_rules(self):
        self.assertTrue(failures(manifest(app_attrs='android:allowBackup="true" android:usesCleartextTraffic="false" android:networkSecurityConfig="@xml/n" android:dataExtractionRules="@xml/d" android:fullBackupContent="@xml/b"')))
        self.assertTrue(failures(manifest(app_attrs='android:allowBackup="false" android:usesCleartextTraffic="true" android:networkSecurityConfig="@xml/n" android:dataExtractionRules="@xml/d" android:fullBackupContent="@xml/b"')))
        self.assertTrue(failures(manifest(app_attrs='android:allowBackup="false" android:usesCleartextTraffic="false"')))

    def test_target_sdk_below_the_play_minimum_fails(self):
        self.assertTrue(failures(manifest(sdk='<uses-sdk android:minSdkVersion="30" android:targetSdkVersion="35"/>'), min_target=36))
        self.assertEqual([], failures(manifest(sdk='<uses-sdk android:minSdkVersion="30" android:targetSdkVersion="36"/>'), min_target=36))

    def test_queries_must_be_absent(self):
        self.assertTrue(failures(manifest(extra='<queries><package android:name="com.other"/></queries>')))

    def test_a_foreground_service_needs_its_type(self):
        xml = manifest(components='<activity android:name="com.example.Main" android:exported="true"/>'
                                  '<service android:name="androidx.work.SystemJobService" android:exported="true" android:permission="android.permission.BIND_JOB_SERVICE"/>'
                                  '<service android:name="androidx.work.impl.foreground.SystemForegroundService" android:exported="false"/>')
        self.assertTrue(any("foregroundServiceType" in r.message for r in failures(xml)))


class ApkPermissionsTest(unittest.TestCase):
    DUMP = """package: com.example
uses-permission: name='android.permission.INTERNET'
uses-permission: name='android.permission.READ_EXTERNAL_STORAGE' maxSdkVersion='32'
"""

    def test_the_aapt2_dump_is_read_with_its_max_sdk(self):
        self.assertEqual({"android.permission.INTERNET": "", "android.permission.READ_EXTERNAL_STORAGE": "maxSdkVersion=32"}, cm.permissions_from_aapt2(self.DUMP))

    def test_equal_lists_have_no_problem_and_a_difference_is_found(self):
        have = cm.permissions_from_aapt2(self.DUMP)
        self.assertEqual([], cm.compare_permissions(have, REVIEWED, "apk"))
        have["android.permission.CAMERA"] = ""
        self.assertEqual(1, len(cm.compare_permissions(have, REVIEWED, "apk")))


if __name__ == "__main__":
    unittest.main()
