import json
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent.parent
RES = ROOT / "android/app/src/main/res"
TOKENS = json.loads((ROOT / "brand/tokens.json").read_text())


# Colours in the splash and launcher drawables that are not tokens, each with its reason.
HAND_KEPT = {}


def token_colours():
    found = set()
    for theme in TOKENS["colors"].values():
        found.update(v.upper() for v in theme.values())
    found.update(v.upper() for v in TOKENS["gradient"].values())
    return found


def paper(path):
    return re.search(r'<color name="paper">(#[0-9A-Fa-f]{6})</color>', path.read_text()).group(1).upper()


class ResourcesMatchTokens(unittest.TestCase):
    def test_light_paper_resource_is_the_light_paper_token(self):
        self.assertEqual(paper(RES / "values/colors.xml"), TOKENS["colors"]["light"]["paper"].upper())

    def test_night_paper_resource_is_the_dark_paper_token(self):
        self.assertEqual(paper(RES / "values-night/colors.xml"), TOKENS["colors"]["dark"]["paper"].upper())

    def test_the_app_theme_paints_the_window_with_paper(self):
        text = (RES / "values/themes.xml").read_text()
        style = re.search(r'<style name="Theme.RostdavMfa" .*?</style>|<style name="Theme.RostdavMfa"[^>]*/>', text, re.S).group(0)
        self.assertIn('android:windowBackground">@color/paper', style)

    def test_splash_and_launcher_literals_are_tokens(self):
        known = token_colours() | {k.upper() for k in HAND_KEPT}
        for name in ("ic_splash.xml", "ic_launcher_background.xml", "ic_launcher_foreground.xml"):
            for literal in re.findall(r"#[0-9A-Fa-f]{6,8}\b", (RES / "drawable" / name).read_text()):
                if literal.upper() == "#000000":
                    continue
                self.assertIn(literal.upper(), known, "%s: %s is neither a token nor listed in HAND_KEPT" % (name, literal))

    def test_hand_kept_colours_each_have_a_reason_and_are_not_tokens(self):
        for colour, reason in HAND_KEPT.items():
            self.assertTrue(reason.strip(), colour)
            self.assertNotIn(colour.upper(), token_colours(), colour)


if __name__ == "__main__":
    unittest.main()
