"""Finds out whether ytmusicapi works on Android. It only reads, and never stores or shows the sign-in."""
import json
import platform
import time


def _timed(lines, name, call):
    start = time.perf_counter()
    result = call()
    lines.append(f"{name}: {time.perf_counter() - start:.2f} s")
    return result


def _clean(error, secrets):
    """What went wrong, without anything from the sign-in."""
    text = f"{type(error).__name__}: {error}"
    for secret in secrets:
        text = text.replace(secret, "[hidden]")
    return text[:300]


def _secrets(headers):
    found = set()
    for value in headers.values():
        value = str(value)
        for part in [value, *value.replace(";", " ").replace("=", " ").split()]:
            if len(part) >= 8:
                found.add(part)
    return sorted(found, key=len, reverse=True)


def _songs(results):
    for song in results:
        artists = ", ".join(a["name"] for a in song.get("artists") or [])
        yield f"  {song.get('title')} - {artists} ({song.get('duration')})"


def run(auth=None):
    """Without auth, a search only. With the text of browser.json, also the names of the playlists. Returns (worked, report)."""
    lines, secrets, step = [f"Python {platform.python_version()} on {platform.machine()}"], [], "import"
    try:
        def load():
            import ytmusicapi
            return ytmusicapi
        ytmusicapi = _timed(lines, "Import ytmusicapi", load)
        step = "sign-in file"
        headers = None
        if auth is not None:
            try:
                headers = json.loads(auth)
            except ValueError:
                # The error of json.loads can quote the file.
                return False, "This is not a browser.json file. Nothing was sent."
            if not isinstance(headers, dict) or "cookie" not in {k.lower() for k in headers}:
                return False, "This file has no sign-in in it. It must be the browser.json that ytmusicapi made. Nothing was sent."
            secrets = _secrets(headers)
        step = "connect"
        music = _timed(lines, "Connect", lambda: ytmusicapi.YTMusic(headers))
        step = "search"
        found = _timed(lines, "Search for Kesariya", lambda: music.search("Kesariya", filter="songs", limit=5))[:5]
        lines += _songs(found)
        if headers is not None:
            step = "playlists"
            lists = _timed(lines, "Your playlists", lambda: music.get_library_playlists(limit=25))
            lines += [f"  {p['title']}" for p in lists] or ["  none"]
            step = "one playlist"
            real = [p for p in lists if p.get("playlistId") not in ("LM", "SE")]
            if real:
                songs = _timed(lines, f"Songs in {real[0]['title']}", lambda: music.get_playlist(real[0]["playlistId"], limit=5))["tracks"][:5]
                lines += _songs(songs)
        return True, "\n".join(lines)
    except Exception as error:  # noqa: BLE001  The user sees what failed.
        lines.append(f"FAILED at {step}. {_clean(error, secrets)}")
        return False, "\n".join(lines)
