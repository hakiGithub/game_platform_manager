"""Tests for the LinuxGSM metadata refresh helpers.

Run from the repository root:

    python scripts/test_refresh_linuxgsm_metadata.py
"""

from __future__ import annotations

import sys
import unittest
from pathlib import Path

import yaml

sys.path.insert(0, str(Path(__file__).resolve().parent))

import refresh_linuxgsm_metadata as refresh


class RenderMetadataDescriptionTests(unittest.TestCase):
    def render(self, *, existing_description: str | None = None, newline: str = "\r\n") -> str:
        game = refresh.UpstreamGame(tag="ac", server="ac", name="Assetto Corsa", os="linux")
        return refresh.render_metadata(
            game,
            {"game": 9600},
            "/icons/ac.png",
            newline=newline,
            existing_description=existing_description,
        )

    def test_keeps_existing_game_description(self) -> None:
        intro = "《神力科莎》（Assetto Corsa）是一款写实派赛车模拟游戏，支持单人练习与多人联机竞速。"

        parsed = yaml.safe_load(self.render(existing_description=intro))

        self.assertEqual(parsed["game"]["description"], intro)
        self.assertNotIn("LinuxGSM", parsed["game"]["description"])

    def test_falls_back_to_default_description_for_new_entries(self) -> None:
        default = "Assetto Corsa 游戏服务端（基于 LinuxGSM Docker 部署）"

        for existing in (None, "", "   "):
            with self.subTest(existing=existing):
                parsed = yaml.safe_load(self.render(existing_description=existing))
                self.assertEqual(parsed["game"]["description"], default)

    def test_quotes_descriptions_that_need_yaml_escaping(self) -> None:
        intro = "Demo Game: 一款包含冒号的测试介绍"

        content = self.render(existing_description=intro, newline="\n")

        self.assertNotIn("\r\n", content)
        self.assertEqual(yaml.safe_load(content)["game"]["description"], intro)


if __name__ == "__main__":
    unittest.main()
