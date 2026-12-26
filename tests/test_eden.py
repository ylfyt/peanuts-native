"""Side-by-side Eden Room multiplayer: pure-JVM self-checks (config, lobby state, public rooms, recents) and host/launcher wiring."""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / 'app/src'
EDEN = APP / 'main/java/dev/peanuts/eden'
TEST = APP / 'jvmtest/java/dev/peanuts/eden'


def src(p):
    return p.read_text(encoding='utf-8')


class Wiring(unittest.TestCase):
    def test_manifest_and_backup_rules(self):
        m = src(APP / 'main/AndroidManifest.xml')
        self.assertIn('android:name="dev.peanuts.eden.EdenRoomService"', m)
        self.assertIn('android:exported="false" android:stopWithTask="true"', m)
        self.assertIn('FOREGROUND_SERVICE_SPECIAL_USE', m)
        self.assertIn('android:foregroundServiceType="specialUse"', m)
        self.assertIn('android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE', m)
        act_start = m.index('android:name="dev.peanuts.eden.EdenLobbyActivity"')
        act_block = m[act_start:m.index('/>', act_start)]
        self.assertIn('android:exported="false"', act_block)
        self.assertIn('android:launchMode="singleTask"', act_block)
        self.assertIn('android:name="${applicationId}.EdenJoin"', m)
        self.assertIn('<data android:scheme="peanuts-eden" android:host="join" />', m)
        alias_start = m.index('android:name="${applicationId}.EdenJoin"')
        alias_block = m[alias_start:m.index('</activity-alias>', alias_start)]
        self.assertIn('android:exported="true"', alias_block)
        self.assertNotIn('pathPrefix', alias_block)
        svc = src(EDEN / 'EdenRoomService.java')
        self.assertIn('Build.VERSION.SDK_INT >= 34', svc)
        self.assertIn('FOREGROUND_SERVICE_TYPE_SPECIAL_USE', svc)
        b = src(APP / 'main/res/xml/data_extraction_rules.xml')
        self.assertEqual(b.count('<exclude domain="file" path="eden" />'), 2)

    def test_eden_host_only_in_nxeden(self):
        app_cm = src(APP / 'main/cpp/CMakeLists.txt')
        host_cm = src(ROOT / 'app/host/CMakeLists.txt')
        self.assertIn('eden_host.c', app_cm)
        self.assertNotIn('eden_host.c', host_cm)
        self.assertNotIn('COOP_EDEN_TEST_SERVER', src(ROOT / 'engine/peanuts/coop_eden/coop_eden.h'))
        self.assertNotIn('COOP_EDEN_TEST_SERVER', src(ROOT / 'engine/peanuts/coop_eden/eden_room.c'))

    def test_password_redacted_in_run_log(self):
        c = src(APP / 'main/cpp/nxlaunch.c')
        self.assertIn('!strcmp(k, "DM_EDEN_PASS")', c)

    def test_host_dispatch_and_cmake_option(self):
        h = src(ROOT / 'engine/host/hle_coop.c')
        self.assertIn('coop_node *n = atomic_load(&g_node_made);\n    return is_eden() ? NULL : n;', h)
        self.assertIn('coop_node *n = dm_coop_node();\n    if (!n || !is_eden()) return 0;', h)
        cm = src(ROOT / 'app/host/CMakeLists.txt')
        self.assertIn('option(NX_COOP_EDEN ', cm)

    def test_hud_skips_room_on_minimal_preset(self):
        h = src(APP / 'main/java/dev/peanuts/overlay/Hud.java')
        self.assertEqual(h.count('!"minimal".equals(preset(p)) && item(c, "room")'), 2)

    def test_ingame_players_tab_keeps_local_untouched(self):
        mp = src(APP / 'main/java/dev/peanuts/app/ModsPanel.java')
        self.assertIn('EdenRoomTab.fill(a, box, v -> style(a, v))', mp)
        pm = src(APP / 'main/java/dev/peanuts/play/PlayMode.java')
        self.assertIn('public static boolean inEdenMode()', pm)

    def test_library_hands_scanned_title_ids_to_eden(self):
        lib = src(APP / 'main/java/dev/peanuts/ui/Library.java')
        start = lib.index('private static void handToRooms(')
        body = lib[start:lib.index('\n    }', start)]
        self.assertIn('dev.peanuts.eden.EdenRoom.setScannedTitleIds(names.keySet());', body)


@unittest.skipUnless(shutil.which('javac') and shutil.which('java'), 'no JDK')
class Jvm(unittest.TestCase):
    def test_eden_jvm_suites(self):
        srcs = [
            APP / 'main/java/dev/peanuts/ctl/Json.java',
            EDEN / 'EdenRoomConfig.java',
            EDEN / 'EdenRoomCode.java',
            EDEN / 'EdenHostConfig.java',
            EDEN / 'EdenLobbyState.java',
            EDEN / 'EdenPublicRoom.java',
            EDEN / 'EdenPublicLobbyFetch.java',
            EDEN / 'EdenRecentRooms.java',
            TEST / 'EdenRoomConfigJvmTest.java',
            TEST / 'EdenRoomCodeJvmTest.java',
            TEST / 'EdenHostConfigJvmTest.java',
            TEST / 'EdenLobbyStateJvmTest.java',
            TEST / 'EdenPublicRoomJvmTest.java',
            TEST / 'EdenRecentRoomsJvmTest.java',
        ]
        with tempfile.TemporaryDirectory() as t:
            c = subprocess.run(['javac', '-Xlint:all', '-Werror', '-encoding', 'UTF-8', '-d', t] + [str(s) for s in srcs],
                               capture_output=True, text=True)
            self.assertEqual(c.returncode, 0, c.stderr)
            for name in ('EdenRoomConfigJvmTest', 'EdenRoomCodeJvmTest', 'EdenHostConfigJvmTest', 'EdenLobbyStateJvmTest',
                         'EdenPublicRoomJvmTest', 'EdenRecentRoomsJvmTest'):
                r = subprocess.run(['java', '-ea', '-cp', t, f'dev.peanuts.eden.{name}'], capture_output=True, text=True)
                self.assertEqual(r.returncode, 0, f'{name}: {r.stderr}')
                self.assertEqual(r.stdout.strip(), 'ok', name)


@unittest.skipUnless(shutil.which('clang') or shutil.which('gcc'), 'no C compiler')
class Native(unittest.TestCase):
    def test_eden_host_native(self):
        cc = shutil.which('clang') or shutil.which('gcc')
        coop = ROOT / 'engine/peanuts/coop_eden'
        enet = sorted((ROOT / 'third_party/enet').glob('*.c'))
        with tempfile.TemporaryDirectory() as t:
            exe = Path(t) / 't_eden_host'
            cmd = [
                cc, '-O1', '-g', '-Wall', '-Wextra', '-Wno-unused-parameter', '-pthread',
                '-DCE_NO_ZSTD=1', f'-I{coop}', f'-I{ROOT / "third_party/enet/include"}',
                str(coop / 'tests/t_eden_host.c'), str(coop / 'eden_host.c'), str(coop / 'eden_wire.c'),
                *[str(f) for f in enet], '-o', str(exe),
            ]
            c = subprocess.run(cmd, capture_output=True, text=True)
            self.assertEqual(c.returncode, 0, c.stderr)
            r = subprocess.run([str(exe)], capture_output=True, text=True, timeout=30)
            self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
            self.assertIn('OK: t_eden_host', r.stdout)


if __name__ == '__main__':
    unittest.main()
