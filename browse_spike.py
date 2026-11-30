"""
Standalone YouTube Music Browsing Spike Script
Proves the YouTube Music browse endpoint works with cookies and SAPISIDHASH.
"""

import sys
import os
import time
import json
import hashlib
import urllib.request
import urllib.error


def parse_netscape_cookies(cookie_file_path):
    """Parses a Netscape format cookies.txt file and returns a dict of cookie name -> value."""
    cookies = {}
    if not os.path.exists(cookie_file_path):
        return cookies

    with open(cookie_file_path, "r", encoding="utf-8", errors="replace") as f:
        for line in f:
            line = line.strip()
            if not line or line.startswith("#"):
                continue
            parts = line.split("\t")
            if len(parts) >= 7:
                name = parts[5]
                val = parts[6]
                cookies[name] = val
    return cookies


def get_sapisid_hash(sapisid, origin="https://music.youtube.com"):
    """Computes SAPISIDHASH Authorization header: SAPISIDHASH <timestamp>_<sha1>."""
    now_sec = str(int(time.time()))
    payload = f"{now_sec} {sapisid} {origin}"
    digest = hashlib.sha1(payload.encode("utf-8")).hexdigest()
    return f"SAPISIDHASH {now_sec}_{digest}"


def build_headers(cookies=None):
    """Builds HTTP headers for YouTube Music WEB_REMIX client."""
    headers = {
        "User-Agent": (
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
            "AppleWebKit/537.36 (KHTML, like Gecko) "
            "Chrome/126.0.0.0 Safari/537.36"
        ),
        "Accept": "*/*",
        "Accept-Language": "en-US,en;q=0.9",
        "Content-Type": "application/json",
        "Origin": "https://music.youtube.com",
        "Referer": "https://music.youtube.com/",
        "X-Origin": "https://music.youtube.com",
    }

    if cookies:
        cookie_header = "; ".join(f"{k}={v}" for k, v in cookies.items())
        headers["Cookie"] = cookie_header
        sapisid = cookies.get("SAPISID") or cookies.get("__Secure-3PAPISID")
        if sapisid:
            headers["Authorization"] = get_sapisid_hash(sapisid)

    return headers


def ytm_browse(browse_id, headers):
    """Calls YouTube Music browse endpoint with browseId."""
    url = "https://music.youtube.com/youtubei/v1/browse?prettyPrint=false"
    payload = {
        "context": {
            "client": {
                "clientName": "WEB_REMIX",
                "clientVersion": "1.20240101.01.00",
                "hl": "en",
                "gl": "US",
            }
        },
        "browseId": browse_id,
    }
    req = urllib.request.Request(
        url,
        data=json.dumps(payload).encode("utf-8"),
        headers=headers,
        method="POST",
    )
    with urllib.request.urlopen(req, timeout=15) as resp:
        return json.loads(resp.read().decode("utf-8"))


def extract_artist_name(data):
    header = data.get("header", {})
    for renderer_name in ["musicImmersiveHeaderRenderer", "musicVisualHeaderRenderer", "musicHeaderRenderer"]:
        if renderer_name in header:
            runs = header[renderer_name].get("title", {}).get("runs", [])
            if runs:
                return runs[0].get("text")
    return "Unknown Artist"


def extract_sections(data):
    """Extracts sections (Songs, Albums, Singles, etc.) and their browse / playlist IDs."""
    sections = []
    tabs = data.get("contents", {}).get("singleColumnBrowseResultsRenderer", {}).get("tabs", [])
    if not tabs:
        return sections

    contents = tabs[0].get("tabRenderer", {}).get("content", {}).get("sectionListRenderer", {}).get("contents", [])
    for s in contents:
        # MusicShelfRenderer (usually Top songs)
        shelf = s.get("musicShelfRenderer")
        if shelf:
            title_runs = shelf.get("title", {}).get("runs", [])
            title = title_runs[0].get("text") if title_runs else "Songs"
            browse_id = None
            if title_runs and "navigationEndpoint" in title_runs[0]:
                browse_id = title_runs[0]["navigationEndpoint"].get("browseEndpoint", {}).get("browseId")
            if not browse_id and "bottomEndpoint" in shelf:
                browse_id = shelf["bottomEndpoint"].get("browseEndpoint", {}).get("browseId")
            sections.append({"title": title, "browseId": browse_id, "type": "shelf", "raw": shelf})

        # MusicCarouselShelfRenderer (Albums, Singles, etc.)
        carousel = s.get("musicCarouselShelfRenderer")
        if carousel:
            h = carousel.get("header", {}).get("musicCarouselShelfBasicHeaderRenderer", {})
            title_runs = h.get("title", {}).get("runs", [])
            title = title_runs[0].get("text") if title_runs else "Unknown"
            browse_id = None
            more_btn = h.get("moreContentButton", {}).get("buttonRenderer", {})
            if "navigationEndpoint" in more_btn:
                browse_id = more_btn["navigationEndpoint"].get("browseEndpoint", {}).get("browseId")
            sections.append({"title": title, "browseId": browse_id, "type": "carousel", "raw": carousel})

    return sections


def extract_songs_from_shelf(shelf, limit=10):
    """Extracts songs and videoIds directly from a musicShelfRenderer."""
    tracks = []
    contents = shelf.get("contents", [])
    for it in contents:
        mrir = it.get("musicResponsiveListItemRenderer", {})
        flex_cols = mrir.get("flexColumns", [])
        title = "Unknown"
        if flex_cols:
            runs = flex_cols[0].get("musicResponsiveListItemFlexColumnRenderer", {}).get("text", {}).get("runs", [])
            if runs:
                title = runs[0].get("text")

        video_id = mrir.get("playlistItemData", {}).get("videoId")
        if not video_id and flex_cols:
            runs = flex_cols[0].get("musicResponsiveListItemFlexColumnRenderer", {}).get("text", {}).get("runs", [{}])
            nav = runs[0].get("navigationEndpoint", {})
            video_id = nav.get("watchEndpoint", {}).get("videoId")

        if video_id:
            tracks.append((title, video_id))
        if len(tracks) >= limit:
            break
    return tracks


def extract_songs_from_playlist(playlist_browse_id, headers, limit=10):
    """Fetches a full songs playlist and extracts top tracks."""
    try:
        data = ytm_browse(playlist_browse_id, headers)
    except Exception as e:
        print(f"  [!] Failed to browse playlist {playlist_browse_id}: {e}")
        return []

    tracks = []
    tc = data.get("contents", {}).get("twoColumnBrowseResultsRenderer", {})
    sec_contents = tc.get("secondaryContents", {}).get("sectionListRenderer", {}).get("contents", [])
    if sec_contents:
        shelf = sec_contents[0].get("musicPlaylistShelfRenderer", {})
        items = shelf.get("contents", [])
        for it in items:
            mrir = it.get("musicResponsiveListItemRenderer", {})
            flex_cols = mrir.get("flexColumns", [])
            title = "Unknown"
            if flex_cols:
                runs = flex_cols[0].get("musicResponsiveListItemFlexColumnRenderer", {}).get("text", {}).get("runs", [])
                if runs:
                    title = runs[0].get("text")

            video_id = mrir.get("playlistItemData", {}).get("videoId")
            if not video_id and flex_cols:
                runs = flex_cols[0].get("musicResponsiveListItemFlexColumnRenderer", {}).get("text", {}).get("runs", [{}])
                nav = runs[0].get("navigationEndpoint", {})
                video_id = nav.get("watchEndpoint", {}).get("videoId")

            if video_id:
                tracks.append((title, video_id))
            if len(tracks) >= limit:
                break
    return tracks


def run_spike_for_artist(artist_name_fallback, browse_id, headers):
    print("=" * 60)
    print(f"Testing Artist: {artist_name_fallback} (Browse ID: {browse_id})")
    print("=" * 60)

    start_t = time.time()
    try:
        data = ytm_browse(browse_id, headers)
    except urllib.error.HTTPError as e:
        print(f"HTTP Error {e.code}: {e.reason}")
        return False
    except Exception as e:
        print(f"Error fetching artist: {e}")
        return False

    elapsed = time.time() - start_t
    artist_name = extract_artist_name(data) or artist_name_fallback
    print(f"Artist Name: {artist_name}")
    print(f"Response Time: {elapsed:.2f}s")

    sections = extract_sections(data)
    section_titles = [s["title"] for s in sections]
    print(f"Sections ({len(sections)}): {', '.join(section_titles)}")

    # Find Songs section
    songs_section = None
    for s in sections:
        if "song" in s["title"].lower():
            songs_section = s
            break

    tracks = []
    if songs_section:
        if songs_section.get("browseId"):
            print(f"Fetching songs playlist ({songs_section['browseId']})...")
            tracks = extract_songs_from_playlist(songs_section["browseId"], headers, limit=10)
        elif songs_section.get("raw"):
            tracks = extract_songs_from_shelf(songs_section["raw"], limit=10)

    # Fallback to shelf extraction if playlist was empty
    if len(tracks) < 10 and songs_section and songs_section.get("raw"):
        tracks = extract_songs_from_shelf(songs_section["raw"], limit=10)

    print(f"\n10 Songs with Video IDs (Found {len(tracks)}):")
    for idx, (title, vid) in enumerate(tracks[:10], start=1):
        print(f"  {idx:2d}. {title} [Video ID: {vid}]")

    print()
    return len(tracks) >= 5


def main():
    cookie_path = "youtube_cookies.txt"
    if len(sys.argv) > 1:
        cookie_path = sys.argv[1]

    cookies = parse_netscape_cookies(cookie_path)
    if cookies:
        print(f"Loaded {len(cookies)} cookies from '{cookie_path}'.")
        has_sapisid = "SAPISID" in cookies or "__Secure-3PAPISID" in cookies
        print(f"Auth cookie present (SAPISID): {has_sapisid}")
    else:
        print(f"No cookies found at '{cookie_path}'. Running in guest/unauthenticated mode.")

    headers = build_headers(cookies)

    test_artists = [
        ("Taylor Swift", "UCqECaJ8Gagnn7YCbPEzWH6g"),
        ("The Beatles", "UC2XdaAVUannpujzv32jcouQ"),
        ("Queen", "UCiMhD4jzUqG-IgPzUmmytRQ"),
    ]

    success_count = 0
    for name, browse_id in test_artists:
        ok = run_spike_for_artist(name, browse_id, headers)
        if ok:
            success_count += 1

    print("=" * 60)
    print(f"Spike Results: {success_count}/{len(test_artists)} artists verified successfully.")
    print("=" * 60)

    if success_count == len(test_artists):
        print("DECISION GATE: PASS. YouTube Music browse endpoints work reliably!")
    else:
        print("DECISION GATE: FAIL or FLAKY. Switch to yt-dlp --flat-playlist route.")


if __name__ == "__main__":
    main()
