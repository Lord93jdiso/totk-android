"""The pure Java geometry and axis model behind the Android on-screen controller
(games/totk/java/com/aure/totk/TouchPadModel.java), run on a host JVM.
"""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
TOTK = ROOT / 'games/totk'
MODEL = TOTK / 'android/java/com/aure/totk/TouchPadModel.java'
LAYOUT = TOTK / 'android/java/com/aure/totk/TouchLayout.java'
PROBE = TOTK / 'tests/touch/TouchPadProbe.java'


class TouchPadTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        javac, java = shutil.which('javac'), shutil.which('java')
        if not javac or not java:
            raise unittest.SkipTest('javac/java not found')
        cls.java = java
        cls.temp = tempfile.TemporaryDirectory(prefix='totk-touch-')
        subprocess.run([javac, '--release', '17', '-encoding', 'UTF-8', '-d', cls.temp.name, str(MODEL), str(LAYOUT), str(PROBE)],
                       check=True, capture_output=True, text=True)

    @classmethod
    def tearDownClass(cls):
        cls.temp.cleanup()

    def run_probe(self, *commands):
        result = subprocess.run([self.java, '-cp', self.temp.name, 'com.aure.totk.TouchPadProbe'],
                                input='\n'.join(commands) + '\n', capture_output=True, text=True, timeout=60, check=True)
        return result.stdout.splitlines()

    def fields(self, line):
        return dict(pair.split('=', 1) for pair in line.split() if '=' in pair)

    def test_layout_matches_totkdroid_classic_scheme(self):
        l = self.fields(self.run_probe('layout 2400 1080')[0])
        self.assertEqual((l['unit'], l['radius']), ('10.800', '140.400'))
        self.assertEqual((l['left'], l['right']), ('237.600,788.400', '1708.800,788.400'))
        self.assertEqual(l['controls'], '16')
        for label in ('A', 'B', 'X', 'Y', 'L', 'ZL', 'R', 'ZR', '−', '+', '▲', '▼', '◀', '▶', 'L3', 'R3'):
            self.assertIn(label, l)

    def test_hit_testing_buttons_and_stick_halves(self):
        u = 10.8
        # A is east of the face diamond's centre, X north, B south, Y west.
        self.assertEqual(self.run_probe(f'hit 2400 1080 {2400-11*u:.3f} {1080-27*u:.3f}',
                                        f'hit 2400 1080 {2400-24*u:.3f} {1080-14*u:.3f}',
                                        f'hit 2400 1080 {2400-24*u:.3f} {1080-40*u:.3f}',
                                        f'hit 2400 1080 {2400-37*u:.3f} {1080-27*u:.3f}'),
                         ['0', '1', '2', '3'])
        self.assertEqual(self.run_probe('hit 2400 1080 400 600', 'hit 2400 1080 1400 600',
                                        f'hit 2400 1080 {11.5*u:.3f} {20*u:.3f}'),
                         ['-2', '-3', '6'])   # left stick, right camera area, L shoulder

    def test_sensitivity_curve(self):
        values = [float(v) for v in self.run_probe('sens 0', 'sens 25', 'sens 50', 'sens 75', 'sens 100',
                                                   'sens -1', 'sens 101')]
        self.assertEqual(values[:3], [0.5, 1.25, 2.0])
        self.assertAlmostEqual(values[3], 4.472136, places=5)
        self.assertAlmostEqual(values[4], 10.0, places=5)
        self.assertEqual(values[5:], [0.5, 10.0])   # clamped, never an absurd multiplier

    def test_stick_axes_direction_dead_zone_and_clamp(self):
        r = 140.4
        axes = self.run_probe('stick 140.4 0 140.4 1', 'stick 0 -140.4 140.4 1',
                              'stick -140.4 0 140.4 1', 'stick 0 140.4 140.4 1',
                              'stick 140.4 0 140.4 0.25', 'stick 140.4 0 140.4 4',
                              'stick 0 0 140.4 1')
        self.assertEqual(axes, ['32767,0', '0,32767', '-32767,0', '0,-32767', '8192,0', '32767,0', '0,0'])
        # Half a stick radius at neutral speed is half tilt.
        self.assertEqual(self.run_probe('stick 70.2 0 140.4 1')[0], '16384,0')

    def test_saved_layout_moves_and_resizes_controls(self):
        line = self.run_probe('custom 2400 1080 A=0.5,0.25,1.5 L=0.1,0.1,0.8 '
                              'STICK_L=0.25,0.75,1.2 STICK_R=0.8,0.7,0.9')[0]
        parts = line.split()
        got = dict(p.split('=', 1) for p in parts if '=' in p)
        self.assertEqual(got['left'], '600.000,810.000,168.480')
        self.assertEqual(got['right'], '1920.000,756.000,126.360')
        self.assertEqual(got['A'], '1200.000,270.000,121.500')
        self.assertEqual(got['L'], '240.000,108.000,64.800')
        self.assertEqual(got['empty'], 'false')
        self.assertEqual(self.run_probe('roundtrip A=0.5,0.25,1.5 STICK_L=0.25,0.75,1.2')[0], 'ok')
        self.assertEqual(self.fields(self.run_probe('custom 2400 1080')[0])['empty'], 'true')

    def test_drag_camera_is_speed_based_and_sensitivity_scales_it(self):
        # 80% of the screen height per second divided by sensitivity = full tilt; y is up. One 30 fps frame moves
        # 28.8 px at h=1080. Neutral is now 2x (432 px/s for full tilt), maximum 10x (86 px/s).
        samples = [tuple(float(v) for v in line.split(','))
                   for line in self.run_probe('drag 0 -28.8 0.0333333 1080 2', 'drag 0 -28.8 0.0333333 1080 10',
                                              'drag 28.8 0 0.0333333 1080 2', 'drag 0 0 0.0333333 1080 2')]
        for got, want in zip(samples, [(0, 2), (0, 10), (2, 0), (0, 0)]):
            for a, b in zip(got, want): self.assertAlmostEqual(a, b, places=4)
        # TOTKDroid's smoothing and dead zone: still for no motion, a small tilt for a slow drag, full for a fast one.
        self.assertEqual(self.run_probe('axes 0 0', 'axes 0 0.05', 'axes 0 1', 'smooth 0 1', 'smooth 1 1'),
                         ['0,0', '0,6308', '0,32767', '0.500000', '1.000000'])


if __name__ == '__main__':
    unittest.main()
