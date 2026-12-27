"""python3 test_spike.py   needs ytmusicapi and, for the first test, the internet."""
import json
import pathlib
import sys
import unittest
from unittest import mock

sys.path.insert(0, str(pathlib.Path(__file__).parent / "app/src/main/python"))
import spike  # noqa: E402

COOKIE = "__Secure-3PAPISID=madeUpSecret123/abc; SID=anotherMadeUpSecret"
AUTH = json.dumps({"cookie": COOKIE, "authorization": "SAPISIDHASH madeuphash99", "x-goog-authuser": "0"})


class Fake:
    fail = None

    def __init__(self, auth=None):
        pass

    def search(self, *_, **__):
        if self.fail:
            raise self.fail
        return [{"title": "A song", "artists": [{"name": "Someone"}], "duration": "3:21"}]

    def get_library_playlists(self, limit):
        return [{"title": "Liked Music", "playlistId": "LM"}, {"title": "Drive", "playlistId": "PL1"}]

    def get_playlist(self, playlist, limit):
        assert playlist == "PL1"
        return {"tracks": [{"title": "Road", "artists": None, "duration": None}]}


class SpikeTest(unittest.TestCase):
    def test_real_search_without_sign_in(self):
        worked, report = spike.run()
        print(report)
        self.assertTrue(worked, report)

    def test_playlists(self):
        with mock.patch("ytmusicapi.YTMusic", Fake):
            worked, report = spike.run(AUTH)
        self.assertTrue(worked, report)
        self.assertIn("Drive", report)
        self.assertIn("Road", report)

    def test_a_failure_shows_nothing_of_the_sign_in(self):
        class Failing(Fake):
            fail = RuntimeError(f"401 for {COOKIE} with SAPISIDHASH madeuphash99")
        with mock.patch("ytmusicapi.YTMusic", Failing):
            worked, report = spike.run(AUTH)
        self.assertFalse(worked)
        self.assertIn("FAILED at search", report)
        for secret in ("madeUpSecret123", "anotherMadeUpSecret", "madeuphash99"):
            self.assertNotIn(secret, report)

    def test_wrong_files(self):
        for text in ("cookie: abc secret", "[]", "{}", '{"a": 1}'):
            worked, report = spike.run(text)
            self.assertFalse(worked)
            self.assertIn("Nothing was sent", report)
            self.assertNotIn("secret", report)


if __name__ == "__main__":
    unittest.main()
