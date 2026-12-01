/* =========================================================================
   Spotify-kit UI glue for the music panel
   -------------------------------------------------------------------------
   audio-player.js owns ALL playback state and keeps updating its original
   elements (#audio-np-title, #audio-artwork, #audio-play-btn, ...).

   This file only:
     1. switches between the three views (library / album / track),
     2. mirrors the player's state into the mini player, album header and
        the "..." sheet,
     3. forwards taps on the kit's extra buttons to the original buttons,
     4. tints the panel from the current cover art,
     5. builds 2x2 cover mosaics for the playlist rows.

   It never touches playback itself, and the panel keeps working if this
   file fails to load (the views just stay on their defaults).
   ========================================================================= */
(function () {
  'use strict';

  /* =======================================================================
     Home screen model: pure functions, tested in tests/spotify-home.test.js
     ======================================================================= */

  const QUICK_TILE_COUNT = 6;
  // The player's built-in lists get their own shelf; everything else (folders, your own playlists) is "Constellations".
  const MADE_FOR_YOU = ['all', '@recent', '@liked'];
  const MADE_FOR_YOU_NOTES = { all: 'Your whole sky', '@recent': 'What you played lately', '@liked': 'Songs you hearted' };

  function greetingForHour(hour) {
    if (hour >= 5 && hour < 12) return 'Good morning';
    if (hour >= 12 && hour < 18) return 'Good afternoon';
    if (hour >= 18 && hour < 22) return 'Good evening';
    return 'Good night';
  }

  // rows: [{ name, title, count }] in the order the player lists them.
  // With more than this many playlists of your own, Home leaves out "All songs" (it stays on the Songs tab).
  const HIDE_ALL_ABOVE = 8;

  function planHome(allRows) {
    const own = allRows.filter((row) => MADE_FOR_YOU.indexOf(row.name) === -1).length;
    const rows = own > HIDE_ALL_ABOVE ? allRows.filter((row) => row.name !== 'all') : allRows;
    return {
      tiles: rows.slice(0, QUICK_TILE_COUNT),
      made: MADE_FOR_YOU.map((name) => rows.find((row) => row.name === name)).filter(Boolean),
      lists: rows.filter((row) => MADE_FOR_YOU.indexOf(row.name) === -1),
    };
  }

  // The small line under a card's name.
  function captionFor(row) {
    if (MADE_FOR_YOU_NOTES[row.name]) return MADE_FOR_YOU_NOTES[row.name];
    const songs = parseInt(row.count, 10);
    if (!songs) return 'No songs yet';
    return songs + (songs === 1 ? ' song' : ' songs');
  }

  function clamp(value, min, max) {
    return Math.max(min, Math.min(max, value));
  }

  /* ---------- colour maths ---------- */

  /** Relative luminance (WCAG) of an sRGB colour, 0..1. */
  function luminance(r, g, b) {
    const linear = (channel) => {
      const c = channel / 255;
      return c <= 0.03928 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    };
    return 0.2126 * linear(r) + 0.7152 * linear(g) + 0.0722 * linear(b);
  }

  /** RGB (0..255) -> [h, s, l], each 0..1. */
  function rgbToHsl(r, g, b) {
    r /= 255; g /= 255; b /= 255;

    const max = Math.max(r, g, b);
    const min = Math.min(r, g, b);
    const delta = max - min;
    const l = (max + min) / 2;

    let h = 0;
    let s = 0;

    if (delta) {
      s = l > 0.5 ? delta / (2 - max - min) : delta / (max + min);

      if (max === r) h = (g - b) / delta + (g < b ? 6 : 0);
      else if (max === g) h = (b - r) / delta + 2;
      else h = (r - g) / delta + 4;

      h /= 6;
    }
    return [h, s, l];
  }

  /** [h, s, l] (each 0..1) -> [r, g, b] (0..255, rounded). */
  function hslToRgb(h, s, l) {
    const channel = (p, q, t) => {
      if (t < 0) t += 1;
      if (t > 1) t -= 1;
      if (t < 1 / 6) return p + (q - p) * 6 * t;
      if (t < 1 / 2) return q;
      if (t < 2 / 3) return p + (q - p) * (2 / 3 - t) * 6;
      return p;
    };

    const q = l < 0.5 ? l * (1 + s) : l + s - l * s;
    const p = 2 * l - q;

    return [
      Math.round(channel(p, q, h + 1 / 3) * 255),
      Math.round(channel(p, q, h) * 255),
      Math.round(channel(p, q, h - 1 / 3) * 255),
    ];
  }

  const toCssRgb = (c) => 'rgb(' + c[0] + ',' + c[1] + ',' + c[2] + ')';
  const toCssRgba = (c, alpha) => 'rgba(' + c[0] + ',' + c[1] + ',' + c[2] + ',' + alpha + ')';

  /* ---------- reading the cover ---------- */

  /**
   * Weighted extraction of the dominant colour from a tiny copy of the cover art.
   * Prioritises chromatic tones when available, but properly handles light colours,
   * pastels, and grey / monochrome shades rather than discarding them.
   */
  function dominantRgb(image, customDocument) {
    const SIZE = 32;
    const doc = customDocument || (typeof document !== 'undefined' ? document : null);
    if (!doc || !doc.createElement) return null;

    const canvas = doc.createElement('canvas');
    canvas.width = SIZE;
    canvas.height = SIZE;
    const ctx = canvas.getContext ? canvas.getContext('2d', { willReadFrequently: true }) : null;
    if (!ctx || !ctx.getImageData) return null;
    try {
      ctx.drawImage(image, 0, 0, SIZE, SIZE);
    } catch (e) {
      return null;
    }

    const imgData = ctx.getImageData(0, 0, SIZE, SIZE);
    if (!imgData || !imgData.data) return null;
    const pixels = imgData.data;

    let chromSumR = 0, chromSumG = 0, chromSumB = 0, chromWeight = 0;
    let chromCount = 0, chromSatSum = 0;
    let neutSumR = 0, neutSumG = 0, neutSumB = 0, neutCount = 0;
    let genSumR = 0, genSumG = 0, genSumB = 0, genCount = 0;

    for (let i = 0; i < pixels.length; i += 4) {
      const alpha = pixels[i + 3];
      if (alpha < 128) continue; // skip transparent pixels

      const r = pixels[i], g = pixels[i + 1], b = pixels[i + 2];
      const [, saturation, lightness] = rgbToHsl(r, g, b);

      genSumR += r;
      genSumG += g;
      genSumB += b;
      genCount++;

      // Chromatic candidate: visible colour (not extreme pitch black, not blown-out white)
      if (saturation >= 0.10 && lightness >= 0.05 && lightness <= 0.98) {
        chromCount++;
        chromSatSum += saturation;
        // Taper gently at extreme borders so light colours & pastels keep strong presence
        const lightFactor = Math.max(0, 1 - Math.pow(Math.abs(lightness - 0.5) * 1.85, 4));
        const satFactor = Math.sqrt(saturation);
        const weight = lightFactor * satFactor;
        if (weight > 0) {
          chromSumR += r * weight;
          chromSumG += g * weight;
          chromSumB += b * weight;
          chromWeight += weight;
        }
      } else {
        // Neutral pixel: black, white or grey (the "background" of many covers)
        neutSumR += r;
        neutSumG += g;
        neutSumB += b;
        neutCount++;
      }
    }

    if (genCount === 0) return null; // completely transparent

    // Does colour really dominate the cover? Judged by AREA, so a black cover with a thin
    // coloured border (e.g. black square + maroon side bars) is treated as black, not as that
    // colour. A smaller coloured area still wins when it is vivid (a bright subject on black).
    const chromFraction = chromCount / genCount;
    const chromAvgSat = chromCount ? chromSatSum / chromCount : 0;
    const colourDominates = chromFraction >= 0.5 || (chromFraction >= 0.2 && chromAvgSat >= 0.5);

    if (chromWeight >= 0.4 && (colourDominates || neutCount === 0)) {
      return [chromSumR / chromWeight, chromSumG / chromWeight, chromSumB / chromWeight];
    }

    // Otherwise the cover is mostly black / white / grey: use the average of those pixels only,
    // so the small coloured part does not tint it.
    if (neutCount > 0) {
      return [neutSumR / neutCount, neutSumG / neutCount, neutSumB / neutCount];
    }
    return [genSumR / genCount, genSumG / genCount, genSumB / genCount];
  }

  /**
   * Generates a complete, balanced theme palette from the dominant RGB colour.
   * Converts overly bright colours into darker, usable shades in dark theme,
   * handles neutral / grey shades with a refined slate/silver palette, and
   * maintains strict WCAG contrast and visual consistency across all UI variables.
   */
  function computeTintVars(rgb, isDark) {
    if (!rgb || rgb.length < 3) return null;
    const [hue, rawSaturation, lightness] = rgbToHsl(rgb[0], rgb[1], rgb[2]);
    const dark = isDark !== undefined ? isDark : true;

    let background, text, muted, accent, accentStrong, accentInk;

    // Check if the colour is a neutral / grey / monochrome shade:
    const isGrey = rawSaturation < 0.12;

    if (isGrey) {
      // Greyscale / monochrome: create a sleek slate / silver / platinum theme
      if (dark) {
        // Deep slate/charcoal background
        background = hslToRgb(215 / 360, 0.06, 0.085);
        // Clean high-contrast off-white text (13:1 contrast)
        text = hslToRgb(215 / 360, 0.03, 0.94);
        muted = hslToRgb(215 / 360, 0.05, 0.68);

        // Elegant platinum/silver accent
        const accLight = lightness < 0.35 ? 0.76 : 0.82;
        accent = hslToRgb(215 / 360, 0.06, accLight);
        accentStrong = hslToRgb(215 / 360, 0.06, clamp(accLight + 0.08, 0.1, 0.95));
        accentInk = hslToRgb(215 / 360, 0.06, 0.085);
      } else {
        // Light theme: crisp light surface with charcoal accent
        background = hslToRgb(215 / 360, 0.04, 0.95);
        text = hslToRgb(215 / 360, 0.06, 0.12);
        muted = hslToRgb(215 / 360, 0.06, 0.40);
        accent = hslToRgb(215 / 360, 0.10, 0.32);
        accentStrong = hslToRgb(215 / 360, 0.10, 0.22);
        accentInk = [255, 255, 255];
      }
    } else {
      // Chromatic colour:
      if (dark) {
        // Convert overly bright colours into darker, usable shades when generating a dark theme.
        // Hues around yellow/green (40deg to 150deg) have high perceived luminance.
        const isWarmHighLum = hue >= 0.10 && hue <= 0.42;

        let accentLight;
        if (lightness > 0.60) {
          // Overly bright / pastel / light colour: tone down into a rich, darker usable shade
          const excess = lightness - 0.60;
          accentLight = 0.54 + excess * 0.14; // maps 0.60..1.0 -> 0.54..0.596
          if (isWarmHighLum) accentLight -= 0.05; // deeper amber/gold or rich forest/jade
        } else {
          accentLight = clamp(lightness, 0.50, 0.65);
          if (isWarmHighLum && accentLight > 0.56) accentLight = 0.54;
        }

        // Boost saturation so the toned-down darker shade is rich and vivid rather than muddy
        const accentSat = clamp(rawSaturation * 1.35, 0.55, 0.92);
        accent = hslToRgb(hue, accentSat, accentLight);
        accentStrong = hslToRgb(hue, accentSat, clamp(accentLight + 0.08, 0.1, 0.78));

        // Background: deep atmospheric shade derived from the hue
        const bgSat = clamp(rawSaturation * 0.45, 0.12, 0.40);
        background = hslToRgb(hue, bgSat, 0.085);

        // Text & muted: legible with high contrast on the dark background
        text = hslToRgb(hue, clamp(rawSaturation * 0.15, 0.03, 0.12), 0.94);
        muted = hslToRgb(hue, clamp(rawSaturation * 0.15, 0.03, 0.12), 0.68);

        // Accent ink: contrast check against accent luminance
        const accLum = luminance(accent[0], accent[1], accent[2]);
        accentInk = accLum >= 0.28 ? background : [255, 255, 255];
      } else {
        // Light theme:
        const accentSat = clamp(rawSaturation, 0.45, 0.85);
        const accentLight = clamp(lightness, 0.30, 0.44);
        accent = hslToRgb(hue, accentSat, accentLight);
        accentStrong = hslToRgb(hue, accentSat, clamp(accentLight - 0.08, 0.18, 0.40));

        background = hslToRgb(hue, clamp(rawSaturation * 0.2, 0.04, 0.22), 0.95);
        text = hslToRgb(hue, clamp(rawSaturation * 0.25, 0.08, 0.28), 0.12);
        muted = hslToRgb(hue, clamp(rawSaturation * 0.20, 0.06, 0.22), 0.38);
        accentInk = [255, 255, 255];
      }
    }

    return {
      '--bg': toCssRgb(background),
      '--text': toCssRgb(text),
      '--muted': toCssRgb(muted),
      '--accent': toCssRgb(accent),
      '--accent-strong': toCssRgb(accentStrong),
      '--accent-ink': toCssRgb(accentInk),
      '--accent-soft': toCssRgba(accent, 0.13),
      '--accent-line': toCssRgba(accent, 0.42),
    };
  }

  if (typeof module !== 'undefined' && module.exports) {
    module.exports = {
      greetingForHour, planHome, captionFor, clamp, luminance, rgbToHsl, hslToRgb,
      toCssRgb, toCssRgba, dominantRgb, computeTintVars
    };
  }

  const $ = (id) => (typeof document !== 'undefined' && document.getElementById ? document.getElementById(id) : null);

  const panel = $('audio-panel');
  if (!panel) return;

  /* =======================================================================
     Constants & element references
     ======================================================================= */

  const VIEWS = ['library', 'album', 'search', 'track', 'download'];   // the order of the bottom bar, and of swiping
  const DEFAULT_VIEWS = VIEWS.slice();
  const ENTER_ANIMATION_MS = 900;
  const PROGRESS_INTERVAL_MS = 400;

  // Elements created by this kit (sp-*) and the player's own elements (audio-*).
  const el = {
    // kit: layout
    views: $('sp-views'),
    viewsTrack: $('sp-views-track'),
    sheet: $('sp-sheet'),
    sleepOptions: $('sp-sleep-opts'),

    // kit: mini player
    mini: $('sp-mini'),
    miniArt: $('sp-mini-art'),
    miniTitle: $('sp-mini-title'),
    miniArtist: $('sp-mini-artist'),
    miniSub: $('sp-mini-sub'),
    miniFill: $('sp-mini-fill'),

    // kit: album header
    albumCover: $('sp-album-cover'),
    albumTitle: $('sp-album-title'),
    albumMeta: $('sp-album-meta'),
    albumDesc: $('sp-album-desc'),
    albumChips: $('sp-album-chips'),
    albumFind: $('sp-album-find-input'),
    albumFindEmpty: $('sp-album-find-empty'),
    albumPlay: $('sp-album-play'),
    albumShuffle: $('sp-album-shuffle'),

    // kit: track view / library stats
    trackContext: $('sp-track-context'),
    statPlaylists: $('sp-stat-playlists'),
    statSongs: $('sp-stat-songs'),

    // kit: "..." sheet
    sheetArt: $('sp-sheet-art'),
    sheetTitle: $('sp-sheet-title'),
    sheetArtist: $('sp-sheet-artist'),
    likeLabel: $('sp-act-like-label'),
    sleepValue: $('sp-act-sleep-value'),

    // original player elements (owned by audio-player.js)
    title: $('audio-np-title'),
    artist: $('audio-np-artist'),
    artwork: $('audio-artwork'),
    play: $('audio-play-btn'),
    seek: $('audio-seek'),
    like: $('audio-like-btn'),
    addTo: $('audio-addto-btn'),
    shuffle: $('audio-shuffle-btn'),
    scan: $('audio-scan-btn'),
    sleep: $('audio-sleep'),
    playlistLabel: $('audio-playlist-btn-label'),
    playlistCount: $('audio-playlist-btn-count'),
    playlistList: $('audio-playlist-list'),
  };

  /* =======================================================================
     Small helpers
     ======================================================================= */

  /** Restart the one-shot CSS animation (.sp-swap) on an element. */
  function restartSwapAnimation(node) {
    if (!node) return;
    node.classList.remove('sp-swap');
    void node.offsetWidth; // force reflow so the animation restarts
    node.classList.add('sp-swap');
  }

  function textOf(node) {
    return ((node && node.textContent) || '').trim();
  }

  function isEnabled(button) {
    return !!(button && !button.disabled);
  }

  function clickIfPresent(button) {
    if (button) button.click();
  }

  /** The big Play button of a playlist. If the song that is loaded belongs to another playlist,
   *  start this playlist from its top song; otherwise it is the normal play / pause. */
  function playPlaylist() {
    const audio = window.NovelAudio;
    if (audio && typeof audio.playSelectionFromTop === 'function' && audio.playSelectionFromTop()) return;
    clickIfPresent(el.play);
  }

  /* =======================================================================
     Views (library / album / track)
     ======================================================================= */

  let enterTimer = 0;

  function setNavHighlight(viewName) {
    const buttons = document.querySelectorAll('#sp-nav [data-sp-view]');
    if (buttons && buttons.forEach) {
      buttons.forEach((button) => {
        if (button && button.classList && button.getAttribute) {
          button.classList.toggle('active', button.getAttribute('data-sp-view') === viewName);
        }
      });
    }
  }

  function setView(name, opts) {
    if (VIEWS.indexOf(name) < 0) return;

    const prev = panel.getAttribute('data-view');
    const prevIdx = VIEWS.indexOf(prev);
    const nextIdx = VIEWS.indexOf(name);

    if (prev === name) return;

    // Immediate attribute update so state readers and synchronous tests remain accurate
    panel.setAttribute('data-view', name);
    setNavHighlight(name, !!(opts && opts.immediate));

    const track = el.viewsTrack || document.getElementById('sp-views-track');
    const transformVal = 'translate3d(-' + (nextIdx * 100) + '%, 0, 0)';
    if (panel.style && panel.style.setProperty) {
      panel.style.setProperty('--sp-active-index', nextIdx);
    }
    if (track && track.style) {
      if (opts && opts.immediate) {
        track.style.transition = 'none';
        track.style.transform = transformVal;
        if (track.style.setProperty) {
          track.style.setProperty('transition', 'none');
          track.style.setProperty('transform', transformVal);
        }
        void track.offsetWidth;
        track.style.transition = '';
        if (track.style.removeProperty) track.style.removeProperty('transition');
      } else {
        track.style.transform = transformVal;
        if (track.style.setProperty) track.style.setProperty('transform', transformVal);
      }
    }

    // Active tab management: the target tab gets .is-active immediately so it is interactive and visible
    const allViews = document.querySelectorAll('.sp-view');
    if (allViews && allViews.forEach) {
      allViews.forEach((v) => {
        if (v && v.classList) {
          if (v.id === 'sp-view-' + name) {
            v.classList.add('is-active');
          } else {
            v.classList.remove('is-active');
          }
        }
      });
    }

    clearTimeout(enterTimer);
    if (opts && opts.immediate) {
      if (el.views) el.views.scrollTop = 0;
    }

    closeSheet();
    sync();
  }

  /** Swipe between tabs: +1 = the next tab to the right in the bottom bar, -1 = the one to the left.
   *  Does nothing past either end. Returns true when the tab changed. */
  function stepView(delta) {
    const next = VIEWS.indexOf(panel.getAttribute('data-view')) + (delta < 0 ? -1 : 1);
    if (next < 0 || next >= VIEWS.length) return false;
    setView(VIEWS[next]);
    return true;
  }

  let peekingView = '';

  function clearDragVisuals() {
    peekingView = '';
    if (panel && panel.classList) panel.classList.remove('sp-dragging');
    const allViews = document.querySelectorAll ? document.querySelectorAll('.sp-view.sp-peeking') : null;
    if (allViews && allViews.forEach) {
      allViews.forEach((v) => { if (v && v.classList) v.classList.remove('sp-peeking'); });
    }
  }

  /** Following the finger while the page is dragged sideways: the pages move with it. dx > 0 = finger moved right (the page
   *  to the left comes in). Returns false (and moves nothing) when there is no page that way, e.g. Home dragged right. */
  function dragView(dx) {
    const idx = VIEWS.indexOf(panel.getAttribute('data-view'));
    const target = idx + (dx < 0 ? 1 : -1);
    const hasTarget = target >= 0 && target < VIEWS.length;
    const track = el.viewsTrack || document.getElementById('sp-views-track');
    if (!track || !track.style || (!hasTarget && dx !== 0)) return false;
    if (panel && panel.classList) panel.classList.add('sp-dragging');
    if (hasTarget) {
      const targetName = VIEWS[target];
      if (peekingView !== targetName) {
        peekingView = targetName;
        const allViews = document.querySelectorAll ? document.querySelectorAll('.sp-view') : null;
        if (allViews && allViews.forEach) {
          allViews.forEach((v) => {
            if (v && v.classList) v.classList.toggle('sp-peeking', v.id === 'sp-view-' + targetName);
          });
        }
        if (typeof CustomEvent === 'function' && panel.dispatchEvent) {
          panel.dispatchEvent(new CustomEvent('sp-view-peek', { detail: { view: targetName } }));
        }
      }
    }
    track.style.transition = 'none';                 // no animation while the finger is down: the page is under it
    track.style.transform = 'translate3d(calc(-' + (idx * 100) + '% + ' + Math.round(dx) + 'px), 0, 0)';
    return true;
  }

  /** The finger lifted. A drag of about a third of the width, or a quick flick, slides on to the next page; anything less
   *  slides back to the page it started on. vx = finger speed in px per ms (negative = leftwards). Returns true if the page changed. */
  function releaseView(dx, vx) {
    const idx = VIEWS.indexOf(panel.getAttribute('data-view'));
    const track = el.viewsTrack || document.getElementById('sp-views-track');
    const width = (panel && panel.clientWidth) || 360;
    const target = idx + (dx < 0 ? 1 : -1);
    const far = Math.abs(dx) > width * 0.33;
    const fast = Math.abs(vx || 0) > 0.5 && Math.abs(dx) > 30 && (vx < 0) === (dx < 0);
    if (track && track.style) {
      track.style.transition = '';                   // the sliding animation is back on...
      if (track.style.removeProperty) track.style.removeProperty('transition');
      void track.offsetWidth;                        // ...and starts from where the finger left the page
    }
    if (target >= 0 && target < VIEWS.length && (far || fast)) {
      setView(VIEWS[target]);
      clearDragVisuals();
      return true;
    }
    if (track && track.style) track.style.transform = 'translate3d(-' + (idx * 100) + '%, 0, 0)';
    clearDragVisuals();
    return false;
  }

  /** The cover picture (a data: URL) the Home screen shows for a playlist folder, or '' when it has none yet. */
  function getCover(name) {
    return coverFor(name);
  }

  /** Opens a playlist's song list (what tapping it on Home does). Used by the Search tab. */
  function openPlaylist(name) {
    const row = findRow(name);
    if (row) row.click();
  }

  /* The user's dock order (Settings > Change dock order). VIEWS is changed in place, because swiping, the
     bottom bar and the slide position all go by its order; the buttons and the screens are moved to match, and the
     slide position is set again for the screen that is showing. Unknown names are dropped and missing ones are
     added at the end, so a damaged saved order can never lose a tab. */
  function normalizeDockOrder(list) {
    const out = [];
    (Array.isArray(list) ? list : []).forEach((n) => { if (DEFAULT_VIEWS.indexOf(n) >= 0 && out.indexOf(n) < 0) out.push(n); });
    DEFAULT_VIEWS.forEach((n) => { if (out.indexOf(n) < 0) out.push(n); });
    return out;
  }

  function setDockOrder(list) {
    const next = normalizeDockOrder(list);
    VIEWS.splice(0, VIEWS.length);
    next.forEach((n) => VIEWS.push(n));
    const nav = document.getElementById('sp-nav');
    const track = el.viewsTrack || document.getElementById('sp-views-track');
    next.forEach((name) => {
      const btn = nav && nav.querySelector ? nav.querySelector('[data-sp-view="' + name + '"]') : null;
      if (btn && nav.appendChild) nav.appendChild(btn);
      const view = document.getElementById('sp-view-' + name);
      if (view && track && track.appendChild) track.appendChild(view);
    });
    const idx = Math.max(0, VIEWS.indexOf(panel.getAttribute('data-view')));
    if (panel.style && panel.style.setProperty) panel.style.setProperty('--sp-active-index', idx);
    if (track && track.style) {
      track.style.transition = 'none';
      track.style.transform = 'translate3d(-' + (idx * 100) + '%, 0, 0)';
      void track.offsetWidth;
      track.style.transition = '';
    }
    return next;
  }

  window.SpotifyUI = {
    setView, stepView, dragView, releaseView, getCover,
    setDockOrder, getDockOrder: () => VIEWS.slice(), getDefaultDockOrder: () => DEFAULT_VIEWS.slice(),
    refreshTint: () => { updateTint(); syncNotificationAccent(); },
    getPlaylistRows: () => readPlaylistRows(), openPlaylist, coverChanged, syncTint: () => pushTint(),
    refreshPlaylists: () => { syncHome(); scheduleMosaics(); sync(); },
    dominantRgb, applyTint, computeTintVars, getTintVars: () => tintVars,
    getActivePlaylistKey: () => (window.NovelAudio && window.NovelAudio.getActivePlaylistKey ? window.NovelAudio.getActivePlaylistKey() : ''),
    getPlaylistTitle: () => getPlaylistTitle(),
    shareLinks: () => shareLinks(),
  };

  /* =======================================================================
     "..." sheet
     ======================================================================= */

  function openSheet() {
    if (!el.sheet) return;
    // On the Songs tab the ... menu is about the PLAYLIST (add songs, edit, cover, delete); anywhere else it is
    // about the song that is playing. Playlist actions that need a record show only for a playlist that has one.
    const a = window.NovelAudio;
    const playlistMode = panel.getAttribute('data-view') === 'album';
    const key = a && a.getActivePlaylistKey ? a.getActivePlaylistKey() : '';
    const info = playlistMode && key && a.getPlaylistInfo ? a.getPlaylistInfo(key) : null;
    el.sheet.setAttribute('data-sheet-mode', playlistMode ? 'playlist' : 'song');
    el.sheet.setAttribute('aria-label', playlistMode ? 'Playlist options' : 'Track options');
    if (el.sheetArt) el.sheetArt.removeAttribute('data-sheet-sig');      // the picture is redrawn for the mode just chosen
    const show = (act, on) => { const b = el.sheet.querySelector('[data-sp-act="' + act + '"]'); if (b) b.classList.toggle('hidden', !on); };
    show('addsongs', !!(info && info.canEdit));
    show('editpl', !!(info && info.canEdit));
    show('editsongs', !!(info && info.canEdit));
    show('deletepl', !!(info && info.canDelete));
    el.sheet.classList.remove('hidden');
    sync();
  }

  function closeSheet() {
    if (!el.sheet) return;
    el.sheet.classList.add('hidden');
    if (el.sleepOptions) el.sleepOptions.classList.add('hidden');
  }

  function isSheetOpen() {
    return !!(el.sheet && !el.sheet.classList.contains('hidden'));
  }

  function runSheetAction(action) {
    switch (action) {
      case 'like':
        if (isEnabled(el.like)) el.like.click();
        closeSheet();
        break;

      case 'addto':
        if (isEnabled(el.addTo)) {
          closeSheet();
          setView('track');
          el.addTo.click();
        }
        break;

      case 'sharelinks': {
        closeSheet();
        shareLinks();
        break;
      }


      case 'addsongs': {
        const a = window.NovelAudio;
        const key = a && a.getActivePlaylistKey ? a.getActivePlaylistKey() : '';
        closeSheet();
        if (key && window.PlaylistPicker && window.PlaylistPicker.open) window.PlaylistPicker.open(key, getPlaylistTitle());
        break;
      }

      case 'cover': {
        const name = (el.albumCover && el.albumCover.getAttribute('data-pl-key')) || 'all';
        closeSheet();
        if (window.SongMenu && window.SongMenu.openCover) window.SongMenu.openCover(name, getPlaylistTitle());
        break;
      }

      case 'deletepl': {
        const a = window.NovelAudio;
        const key = a && a.getActivePlaylistKey ? a.getActivePlaylistKey() : '';
        closeSheet();
        if (key && window.SongMenu && window.SongMenu.openDelete) window.SongMenu.openDelete(key, getPlaylistTitle());
        break;
      }

      case 'editsongs': {
        const a = window.NovelAudio;
        const key = a && a.getActivePlaylistKey ? a.getActivePlaylistKey() : '';
        closeSheet();
        if (key && window.PlaylistEditor && window.PlaylistEditor.open) window.PlaylistEditor.open(key, getPlaylistTitle());
        break;
      }

      case 'editpl': {
        const a = window.NovelAudio;
        const key = a && a.getActivePlaylistKey ? a.getActivePlaylistKey() : '';
        closeSheet();
        if (key && window.SongMenu && window.SongMenu.openEdit) window.SongMenu.openEdit(key, getPlaylistTitle());
        break;
      }

      case 'songmenu': {
        const a = window.NovelAudio;
        const id = a && a.getCurrentTrackId ? a.getCurrentTrackId() : null;
        closeSheet();
        if (id && window.SongMenu) window.SongMenu.open(id, '');
        break;
      }

      case 'sleep':
        if (el.sleepOptions) el.sleepOptions.classList.toggle('hidden');
        break;

      case 'playorder':
        closeSheet();
        if (!(window.NovelAudio && window.NovelAudio.openPlayingOrder && window.NovelAudio.openPlayingOrder())) {
          if (window.SongMenu && window.SongMenu.toast) window.SongMenu.toast('Nothing is playing yet');
        }
        break;

      case 'sharesong': {
        // Shares the song playing now: the audio file itself (not its link, not a playlist file).
        const a = window.NovelAudio;
        const id = a && a.getCurrentTrackId ? a.getCurrentTrackId() : null;
        closeSheet();
        let ok = false;
        try { ok = !!(id && a.shareSong && a.shareSong(id)); } catch (e) { ok = false; }
        if (!ok && window.SongMenu && window.SongMenu.toast) window.SongMenu.toast('Could not share this song');
        break;
      }

      case 'rescan':
        clickIfPresent(el.scan);
        closeSheet();
        break;
    }
  }

  function chooseSleepTimer(minutes) {
    // Drive the player's own <select>/input so audio-player.js reacts.
    el.sleep.value = minutes;
    el.sleep.dispatchEvent(new Event('change', { bubbles: true }));
    closeSheet();
  }

  /* =======================================================================
     Event handling
     ======================================================================= */

  document.addEventListener('click', (event) => {
    const target = event.target.closest ? event.target : null;
    if (!target || !panel.contains(target)) return;

    // Navigation
    const navButton = target.closest('[data-sp-view]');
    if (navButton) return setView(navButton.getAttribute('data-sp-view'));
    if (target.closest('#sp-back-library')) return setView('library');
    if (target.closest('#sp-track-down')) return setView('album');

    // Picking a playlist row (audio-player.js has already applied the
    // selection in the row's own handler) opens its song list. The delete
    // button stops propagation, so it never reaches here.
    if (target.closest('#audio-playlist-list li')) return setView('album');

    // The Songs tab's big cover: change the playlist's cover.
    if (target.closest('#sp-album-cover')) {
      const key = el.albumCover.getAttribute('data-pl-key') || 'all';
      if (window.SongMenu && window.SongMenu.openCover) window.SongMenu.openCover(key, getPlaylistTitle());
      return;
    }

    // The + on a playlist: the add-songs picker (every song on the phone).
    if (target.closest('#sp-album-add')) {
      const audio = window.NovelAudio;
      const key = audio && audio.getActivePlaylistKey ? audio.getActivePlaylistKey() : '';
      if (key && window.PlaylistPicker && window.PlaylistPicker.open) window.PlaylistPicker.open(key, getPlaylistTitle());
      return;
    }

    // The share icon on the playlist header: shares the playlist source links file.
    if (target.closest('#sp-album-share')) {
      shareLinks();
      return;
    }

    // "Edit" chip: the drag-to-reorder screen.
    if (target.closest('#sp-album-reorder')) {
      const audio = window.NovelAudio;
      const key = audio && audio.getActivePlaylistKey ? audio.getActivePlaylistKey() : '';
      if (key && window.PlaylistEditor && window.PlaylistEditor.open) window.PlaylistEditor.open(key, getPlaylistTitle());
      return;
    }

    // "Name and details" chip.
    if (target.closest('#sp-album-edit')) {
      const audio = window.NovelAudio;
      const key = audio && audio.getActivePlaylistKey ? audio.getActivePlaylistKey() : '';
      if (key && window.SongMenu && window.SongMenu.openEdit) window.SongMenu.openEdit(key, getPlaylistTitle());
      return;
    }

    // Forwarded playback buttons
    if (target.closest('#sp-album-play')) return playPlaylist();
    // sp-album-shuffle has its own click handler (see audio-player.js) — no forwarding needed.

    // The mini player's play button must be checked BEFORE the mini player
    // itself, otherwise tapping play would also open the track view.
    if (target.closest('#sp-mini-play')) {
      event.stopPropagation();
      return clickIfPresent(el.play);
    }
    if (target.closest('#sp-mini')) return setView('track');

    // "..." sheet
    if (target.closest('[data-sp-more]')) return openSheet();
    if (target.closest('[data-sp-sheet-close]')) return closeSheet();

    const actionButton = target.closest('[data-sp-act]');
    if (actionButton) return runSheetAction(actionButton.getAttribute('data-sp-act'));

    const sleepOption = target.closest('[data-sp-sleep]');
    if (sleepOption && el.sleep) return chooseSleepTimer(sleepOption.getAttribute('data-sp-sleep'));
  });

  document.addEventListener('keydown', (event) => {
    // Keyboard activation of the (non-button) mini player
    if (event.target === el.mini && (event.key === 'Enter' || event.key === ' ')) {
      event.preventDefault();
      setView('track');
    }
    if (event.key === 'Escape' && isSheetOpen()) closeSheet();
  });

  /* =======================================================================
     Colours: current song, else the app theme
     -----------------------------------------------------------------------
     While a track with cover art is loaded, the panel's accent colours
     (--accent, --accent-strong, --accent-ink, --accent-soft, --accent-line)
     are taken from that cover and set on #audio-panel only, together with
     --bg, --text and --muted (same hue) so the text follows too.
     index.html derives the rest (header gradient, buttons, active states,
     progress) from those, so the whole panel follows.

     With no track, a track without art, or a grey cover, the inline values
     are removed and the panel falls straight back to the app's own theme
     variables, live. The accent is nudged to a readable lightness for the
     current theme background.
     ======================================================================= */

  const TINT_VARS = [
    '--accent', '--accent-strong', '--accent-ink', '--accent-soft', '--accent-line',
    '--bg', '--text', '--muted', '--sp-tint',
  ];

  let tintKey = null; // src of the cover the tint was computed from ('' = none)
  let tintRgb = null; // the dominant colour of that cover, or null

  /* ---------- applying / clearing ---------- */

  /**
   * Is the APP theme dark? Read from <html>, not from the panel, because the
   * panel's own --bg is overridden while a song colour is active.
   */
  function isThemeDark() {
    const value = (getComputedStyle(document.documentElement).getPropertyValue('--bg') || '').trim();
    let rgb = null;

    const hexMatch = value.match(/^#([0-9a-f]{3}|[0-9a-f]{6})$/i);
    if (hexMatch) {
      const hex = hexMatch[1].length === 3 ? hexMatch[1].replace(/./g, '$&$&') : hexMatch[1];
      rgb = [
        parseInt(hex.slice(0, 2), 16),
        parseInt(hex.slice(2, 4), 16),
        parseInt(hex.slice(4, 6), 16),
      ];
    } else {
      const numbers = value.match(/[\d.]+/g);
      if (numbers && numbers.length >= 3) rgb = [+numbers[0], +numbers[1], +numbers[2]];
    }

    return rgb ? luminance(rgb[0], rgb[1], rgb[2]) < 0.4 : true;
  }

  // The song colours live on the music panel AND on every other screen that carries the class `dyn-colours` (the
  // song / playlist sheets, the add-songs picker, the edit screen, settings), so nothing in the app falls back to
  // the plain theme while a song with cover art is loaded. `tintVars` is what was last applied (null = plain theme).
  let tintVars = null;
  let lastNotifAccentKey = '';

  function toHexColor(value) {
    const s = String(value || '').trim();
    if (!s) return '';
    const hexMatch = s.match(/^#([0-9a-f]{3}|[0-9a-f]{6})$/i);
    if (hexMatch) {
      const hex = hexMatch[1].length === 3 ? hexMatch[1].replace(/./g, '$&$&') : hexMatch[1];
      return '#' + hex.toLowerCase();
    }
    const rgbMatch = s.match(/^rgba?\(\s*([\d.]+)(?:\s*,\s*|\s+)([\d.]+)(?:\s*,\s*|\s+)([\d.]+)/i);
    if (rgbMatch) {
      const toByte = (n) => clamp(Math.round(Number(n) || 0), 0, 255).toString(16).padStart(2, '0');
      return '#' + toByte(rgbMatch[1]) + toByte(rgbMatch[2]) + toByte(rgbMatch[3]);
    }
    return '';
  }

  function syncNotificationAccent() {
    const bridge = typeof window !== 'undefined' ? window.AndroidBridge : null;
    if (!bridge || typeof bridge.setNotificationAccent !== 'function') return;

    let rawAccent = tintVars && tintVars['--accent'];
    let rawStrong = tintVars && tintVars['--accent-strong'];
    if ((!rawAccent || !rawStrong) && typeof getComputedStyle === 'function' && document.documentElement) {
      const cs = getComputedStyle(document.documentElement);
      if (!rawAccent) rawAccent = cs.getPropertyValue('--accent');
      if (!rawStrong) rawStrong = cs.getPropertyValue('--accent-strong');
    }

    const accentHex = toHexColor(rawAccent);
    if (!accentHex) return;
    const accentStrongHex = toHexColor(rawStrong) || accentHex;
    const key = accentHex + '|' + accentStrongHex;
    if (key === lastNotifAccentKey) return;
    try {
      bridge.setNotificationAccent(accentHex, accentStrongHex);
      lastNotifAccentKey = key;
    } catch (error) { /* bridge not ready */ }
  }

  function tintTargets() {
    return [panel].concat(Array.prototype.slice.call(document.querySelectorAll('.dyn-colours')));
  }

  /** Copies the current song colours (or their absence) onto every screen that wants them; screens call it when they open. */
  function pushTint() {
    tintTargets().forEach((node) => {
      TINT_VARS.forEach((name) => {
        if (tintVars && tintVars[name] !== undefined) node.style.setProperty(name, tintVars[name]);
        else node.style.removeProperty(name);
      });
    });
    syncNotificationAccent();
  }

  function clearTint() {
    tintVars = null;
    pushTint();
  }

  function applyTint(rgb) {
    tintVars = computeTintVars(rgb, isThemeDark());
    pushTint();
  }

  function resetTint() {
    clearTint();
    tintKey = '';
    tintRgb = null;
  }

  function updateTint() {
    // Switched off in Settings: keep the plain app theme.
    if (window.NovelAudio && window.NovelAudio.getSetting && window.NovelAudio.getSetting('coverTint') === false) {
      if (tintKey !== '') resetTint();
      return;
    }
    const hasTrack = isEnabled(el.seek);
    const image = hasTrack && el.artwork ? el.artwork.querySelector('img') : null;

    // No track, or a track without cover art: fall back to the app theme.
    if (!image) {
      if (tintKey !== '') resetTint();
      return;
    }

    const src = image.src;
    if (src === tintKey) return; // already tinted from this cover
    tintKey = src;

    const probe = new Image();
    probe.onload = () => {
      if (tintKey !== src) return; // track changed while decoding

      try {
        tintRgb = dominantRgb(probe);
      } catch (error) {
        tintRgb = null;
      }

      if (tintRgb) applyTint(tintRgb);
      else clearTint();
    };
    probe.onerror = () => {
      if (tintKey !== src) return;
      tintRgb = null;
      clearTint();
    };
    probe.src = src;
  }

  // Theme switched (preset / colour pickers): re-fit the song colour to the
  // new background.
  try {
    new MutationObserver(() => {
      if (tintRgb) applyTint(tintRgb);
      else syncNotificationAccent();
    }).observe(document.documentElement, {
      attributes: true,
      attributeFilter: ['style', 'class', 'data-theme'],
    });
  } catch (error) {
    /* the tint just won't re-fit live */
  }

  /* =======================================================================
     Playlist covers
     -----------------------------------------------------------------------
     Each playlist row's thumbnail is a 2x2 mosaic of the cover art of its
     first four songs in alphabetical order (by title). Rules:
       - songs without art are skipped
       - fewer than four covers: they repeat to fill the grid
       - exactly one cover: it fills the whole tile
       - no art at all: the row keeps the theme-coloured mosaic from
         index.html

     Mosaics are drawn once on a small canvas and cached by the list of
     songs they were made from (successes only: a look-up that failed is
     tried again after a rescan, and by itself a few seconds later). Nothing is added to the list's DOM (only a
     CSS variable + attribute on each row), so the list observer below is
     not re-triggered.
     ======================================================================= */

  // Big enough to stay sharp on the Home screen's 138 px cards at 3x pixel density.
  const COVER_SIZE_PX = 384;
  const COVER_MAX_SONGS_SCANNED = 12;
  const COVER_ROW_DELAY_MS = 16;     // one playlist per tick keeps the UI smooth
  const COVER_DEBOUNCE_MS = 150;

  // Only successes are remembered. A failed look-up ("no art", or a mosaic that could not be drawn)
  // may be a passing problem (storage not ready yet, a file still being written, a busy moment during
  // the first scan), and remembering it made the covers stay missing until the app was restarted.
  const mosaicCache = {};  // "id|id|id|id" -> data: URL
  const artworkCache = {}; // track path    -> art data: URL (only songs that have art)

  let mosaicPassRunning = false;
  let mosaicPassRequested = false;
  let mosaicTimer = 0;
  let lastLibrarySignature = null;
  let passMisses = null;     // paths asked about during the running pass that had no art (asked once per pass)
  let passSuspicious = 0;    // rows of the running pass that ended without a cover though they have songs
  let retriesUsed = 0;       // retries made since the library last changed
  let retryTimer = 0;
  const COVER_RETRY_MS = [4000, 15000];   // when a pass left rows without a cover, look again, twice at most

  /* ---------- finding the songs of a playlist ---------- */

  function getPlaylistTracks(playlistName) {
    const audio = window.NovelAudio;
    if (!audio || !audio._state || !audio._state.tracks) return [];

    const allTracks = audio._state.tracks;
    if (playlistName === 'all') return allTracks.slice();

    // Smart playlists ("@...") are a list of track ids.
    if (playlistName.charAt(0) === '@' && audio.features && audio.features.selectionFor) {
      const ids = audio.features.selectionFor(playlistName);
      if (ids) {
        const byId = {};
        allTracks.forEach((track) => { byId[track.id] = track; });
        return ids.map((id) => byId[id]).filter(Boolean);
      }
    }

    // A song can be in several playlists now (`playlists`); older scan results only have `playlist`.
    return allTracks.filter((track) => (Array.isArray(track.playlists) ? track.playlists.indexOf(playlistName) !== -1 : track.playlist === playlistName));
  }

  function getArtworkFor(track) {
    const bridge = window.AndroidBridge;

    if (artworkCache[track.path]) return artworkCache[track.path];
    if (passMisses && passMisses[track.path]) return '';     // a song in several playlists: ask once per pass

    let uri = '';
    try { uri = bridge.getArtwork(track.path) || ''; } catch (error) { uri = ''; }
    if (uri) artworkCache[track.path] = uri;
    else if (passMisses) passMisses[track.path] = true;
    return uri;
  }

  /** The first (up to) four songs, alphabetically, that have cover art. */
  function getFirstFourWithArt(playlistName) {
    const bridge = window.AndroidBridge;
    if (!bridge || !bridge.getArtwork) return [];

    const byTitle = (a, b) =>
      String(a.title || '').localeCompare(String(b.title || ''), undefined, {
        sensitivity: 'base',
        numeric: true,
      });

    const tracks = getPlaylistTracks(playlistName).sort(byTitle);
    const withArt = [];

    for (let i = 0; i < tracks.length && i < COVER_MAX_SONGS_SCANNED && withArt.length < 4; i++) {
      const uri = getArtworkFor(tracks[i]);
      if (uri) withArt.push({ id: tracks[i].id, uri });
    }
    return withArt;
  }

  /* ---------- drawing the mosaic ---------- */

  function loadImage(uri) {
    return new Promise((resolve) => {
      const image = new Image();
      image.onload = () => resolve(image);
      image.onerror = () => resolve(null);
      image.src = uri;
    });
  }

  /** Draw an image into a rectangle, cropping like CSS object-fit: cover. */
  function drawImageCover(image, ctx, x, y, width, height) {
    const scale = Math.max(width / image.naturalWidth, height / image.naturalHeight);
    // Crop in the SOURCE picture, so nothing spills over the rectangle: a wide picture drawn larger than its
    // tile would paint over the tile next to it.
    const cropWidth = width / scale;
    const cropHeight = height / scale;
    ctx.drawImage(image, (image.naturalWidth - cropWidth) / 2, (image.naturalHeight - cropHeight) / 2, cropWidth, cropHeight,
      x, y, width, height);
  }

  /** Resolves to a JPEG data: URL, or '' if no image could be loaded. */
  function makeMosaic(items) {
    return Promise.all(items.map((item) => loadImage(item.uri))).then((loaded) => {
      const images = loaded.filter(Boolean);
      if (!images.length) return '';

      const canvas = document.createElement('canvas');
      canvas.width = COVER_SIZE_PX;
      canvas.height = COVER_SIZE_PX;
      const ctx = canvas.getContext('2d');
      ctx.imageSmoothingQuality = 'high';
      const half = COVER_SIZE_PX / 2;

      if (images.length === 1) {
        drawImageCover(images[0], ctx, 0, 0, COVER_SIZE_PX, COVER_SIZE_PX);
      } else {
        for (let i = 0; i < 4; i++) {
          const column = i % 2;
          const row = Math.floor(i / 2);
          drawImageCover(images[i % images.length], ctx, column * half, row * half, half, half);
        }
        // thin divider lines between the four tiles
        ctx.fillStyle = 'rgba(0,0,0,.35)';
        ctx.fillRect(half - 0.5, 0, 1, COVER_SIZE_PX);
        ctx.fillRect(0, half - 0.5, COVER_SIZE_PX, 1);
      }

      return canvas.toDataURL('image/jpeg', 0.85);
    });
  }

  /* ---------- applying covers to rows ---------- */

  function setRowCover(row, url) {
    const name = row.getAttribute('data-playlist-name');
    updateHomeCover(name, url);
    url = customCover(name) || url;              // a chosen cover is never replaced by the mosaic
    if (url) {
      row.style.setProperty('--sp-cover', 'url("' + url + '")');
      row.setAttribute('data-sp-cover', '1');
    } else {
      row.style.removeProperty('--sp-cover');
      row.removeAttribute('data-sp-cover');
    }
  }

  /** Process every playlist row, one per tick, then re-run if asked to. */
  function runMosaicPass() {
    if (mosaicPassRunning) {
      mosaicPassRequested = true;
      return;
    }
    if (!el.playlistList) return;

    mosaicPassRunning = true;
    mosaicPassRequested = false;
    passMisses = {};
    passSuspicious = 0;

    const rows = Array.from(el.playlistList.querySelectorAll('li[data-playlist-name]'));
    let index = 0;

    function finish() {
      mosaicPassRunning = false;
      passMisses = null;
      if (mosaicPassRequested) scheduleMosaics();
      else planRetry();
    }

    function processNextRow() {
      if (index >= rows.length) return finish();

      const row = rows[index++];
      if (!row.isConnected) {
        // The player rebuilt its rows while this pass was running: the new rows have not been seen yet.
        mosaicPassRequested = true;
        return setTimeout(processNextRow, 0);
      }

      const name = row.getAttribute('data-playlist-name');
      const items = getFirstFourWithArt(name);
      const cacheKey = items.map((item) => item.id).join('|');
      row.setAttribute('data-sp-pass', '1');      // seen by a pass (an attribute: the list observer ignores it)

      // No art at all: keep the theme-coloured mosaic from index.html.
      if (!cacheKey) {
        if (getPlaylistTracks(name).length) passSuspicious++;   // songs but no art: maybe only for now
        setRowCover(row, '');
        return setTimeout(processNextRow, 0);
      }

      // Already drawn for exactly these songs.
      if (mosaicCache[cacheKey]) {
        setRowCover(row, mosaicCache[cacheKey]);
        return setTimeout(processNextRow, 0);
      }

      makeMosaic(items).then(
        (url) => {
          if (url) mosaicCache[cacheKey] = url; else passSuspicious++;
          if (row.isConnected) setRowCover(row, url);
          setTimeout(processNextRow, COVER_ROW_DELAY_MS);
        },
        () => {
          passSuspicious++;
          setTimeout(processNextRow, COVER_ROW_DELAY_MS);
        }
      );
    }

    processNextRow();
  }

  /** A string that changes whenever the library or the rows' contents do. */
  function getLibrarySignature() {
    const audio = window.NovelAudio;
    let signature = (audio && audio._state && audio._state.tracks ? audio._state.tracks.length : 0) + '#';

    if (el.playlistList) {
      el.playlistList.querySelectorAll('li[data-playlist-name]').forEach((row) => {
        const count = row.querySelector('.pl-count');
        signature += row.getAttribute('data-playlist-name') + ':' + (count ? count.textContent : '') + ';';
      });
    }
    return signature;
  }

  /**
   * A rescan makes audio-player.js rebuild every playlist row from scratch, and the new rows
   * have no cover. The library usually hasn't changed, so the check below would see nothing to
   * do and the covers would stay gone: put back the last cover made for each playlist right away.
   */
  function restoreRowCovers() {
    if (!el.playlistList) return;
    el.playlistList.querySelectorAll('li[data-playlist-name]').forEach((row) => {
      const url = coverFor(row.getAttribute('data-playlist-name'));
      if (url && !row.hasAttribute('data-sp-cover')) {
        row.style.setProperty('--sp-cover', 'url("' + url + '")');
        row.setAttribute('data-sp-cover', '1');
      }
    });
  }

  /** Rows no pass has looked at yet and that still have no cover: a rescan just rebuilt them. */
  function hasUnseenRows() {
    if (!el.playlistList) return false;
    return Array.from(el.playlistList.querySelectorAll('li[data-playlist-name]'))
      .some((row) => !row.hasAttribute('data-sp-cover') && !row.hasAttribute('data-sp-pass'));
  }

  /** A pass left rows without a cover although they have songs: look again shortly, a couple of times. */
  function planRetry() {
    clearTimeout(retryTimer);
    if (!passSuspicious || retriesUsed >= COVER_RETRY_MS.length) return;
    retryTimer = setTimeout(() => {
      retryTimer = 0;
      mosaicPassRequested = true;
      scheduleMosaics();
    }, COVER_RETRY_MS[retriesUsed++]);
  }

  function scheduleMosaics() {
    restoreRowCovers();

    // Only redo the work when the library or the rows' contents changed, or when there are fresh
    // rows (a rescan) that have not been looked at, or a retry was asked for.
    const signature = getLibrarySignature();
    if (signature === lastLibrarySignature && !mosaicPassRequested && !hasUnseenRows()) return;

    if (signature !== lastLibrarySignature) retriesUsed = 0;
    lastLibrarySignature = signature;
    clearTimeout(mosaicTimer);
    mosaicTimer = setTimeout(runMosaicPass, COVER_DEBOUNCE_MS);
  }


  /* =======================================================================
     Home: quick-access tiles and shelves
     -----------------------------------------------------------------------
     Built from the player's own playlist rows. Those rows stay in the page
     (hidden) because audio-player.js drives the selection through them, so a
     tap on a tile or card is simply forwarded to its row.
     ======================================================================= */

  const home = {
    root: $('sp-view-library'),
    greeting: $('sp-greeting'),
    grid: $('sp-home-grid'),
    made: $('sp-shelf-made'),
    madeRow: $('sp-shelf-made-row'),
    lists: $('sp-shelf-lists'),
    listsRow: $('sp-shelf-lists-row'),
    recent: $('sp-shelf-recent'),
    recentList: $('sp-recent-list'),
    recentMore: $('sp-recent-more'),
  };

  let homeSignature = '';
  const coverUrlByName = {};   // playlist name -> mosaic data: URL, kept across row rebuilds

  /* Covers you chose for playlists (a gallery picture, or the cover of one of the playlist's songs). They are kept
     natively in Moonlight/playlist-covers, win over the generated mosaic everywhere, and the mosaic pass never
     replaces them: the icon stays as chosen whatever songs play. A playlist is addressed by the name used in
     this file ('all', '@list:3', 'Lo-fi'). They have nothing to do with the colour theme, which follows only the
     song that is playing (updateTint reads the player's artwork). */
  const customCoverCache = {};
  function customCover(name) {
    if (Object.prototype.hasOwnProperty.call(customCoverCache, name)) return customCoverCache[name];
    let uri = '';
    try {
      const bridge = window.AndroidBridge;
      uri = bridge && typeof bridge.playlistCoverGet === 'function' ? (bridge.playlistCoverGet(name) || '') : '';
    } catch (error) { uri = ''; }
    customCoverCache[name] = uri;
    return uri;
  }

  /** What a playlist shows: the cover you chose, else its mosaic, else ''. */
  function coverFor(name) {
    return customCover(name) || coverUrlByName[name] || '';
  }

  /** A playlist's cover was chosen or cleared: redraw it wherever it appears. */
  function coverChanged(name) {
    delete customCoverCache[name];
    const row = findRow(name);
    if (row) setRowCover(row, coverUrlByName[name] || '');
    else updateHomeCover(name, coverUrlByName[name] || '');
    if (el.albumCover) el.albumCover.removeAttribute('data-pl-sig');
    scheduleSync();
  }

  window.onPlaylistCoverPicked = function (name, ok) {
    // The New playlist sheet picks its cover before the playlist exists, under a temporary key.
    if (name === '@draft:new') { if (window.SongMenu && window.SongMenu.draftCoverPicked) window.SongMenu.draftCoverPicked(!!ok); return; }
    if (ok) coverChanged(name);
    if (window.SongMenu && window.SongMenu.toast) window.SongMenu.toast(ok ? 'Playlist cover changed' : 'Could not use that picture');
  };

  function readPlaylistRows() {
    if (!el.playlistList) return [];
    return Array.from(el.playlistList.querySelectorAll('li[data-playlist-name]')).map((row, index) => {
      const name = row.getAttribute('data-playlist-name');
      return {
        name,
        title: textOf(row.querySelector('.pl-name')),
        count: textOf(row.querySelector('.pl-count')),
        custom: name.indexOf('@list:') === 0,
        tone: index % 4,
      };
    });
  }

  function findRow(name) {
    if (!el.playlistList) return null;
    return Array.from(el.playlistList.querySelectorAll('li[data-playlist-name]'))
      .find((row) => row.getAttribute('data-playlist-name') === name) || null;
  }

  function setCoverUrl(node, url) {
    if (url) {
      node.style.setProperty('--sp-cover', 'url("' + url + '")');
      node.setAttribute('data-sp-cover', '1');
    } else {
      node.style.removeProperty('--sp-cover');
      node.removeAttribute('data-sp-cover');
    }
  }

  /** The mosaic pass finished a row: show its new cover wherever that playlist appears. */
  function updateHomeCover(name, url) {
    coverUrlByName[name] = url || '';
    if (!home.root) return;
    home.root.querySelectorAll('[data-sp-playlist]').forEach((node) => {
      if (node.getAttribute('data-sp-playlist') !== name) return;
      const cover = node.querySelector('.sp-cover');
      if (cover) setCoverUrl(cover, coverFor(name));
    });
  }

  function makeElement(tag, className, text) {
    const node = document.createElement(tag);
    node.className = className;
    if (text !== undefined) node.textContent = text;
    return node;
  }

  function makeIcon(iconId) {
    const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
    svg.setAttribute('class', 'ico');
    const use = document.createElementNS('http://www.w3.org/2000/svg', 'use');
    use.setAttribute('href', '#' + iconId);
    svg.appendChild(use);
    return svg;
  }

  function makeCover(tone, iconId, url) {
    const cover = makeElement('span', 'sp-cover');
    cover.setAttribute('data-tone', String(tone));
    cover.appendChild(makeIcon(iconId));
    setCoverUrl(cover, url);
    return cover;
  }

  function makeButton(className, label) {
    const button = makeElement('button', className);
    button.type = 'button';
    if (label) button.setAttribute('aria-label', label);
    return button;
  }

  function makeTile(item) {
    const tile = makeButton('sp-tile', item.title);
    tile.setAttribute('data-sp-playlist', item.name);
    tile.appendChild(makeCover(item.tone, 'i-moon-music', coverFor(item.name)));
    tile.appendChild(makeElement('span', 'sp-tile-name', item.title));
    return tile;
  }

  function makeCard(item) {
    const card = makeElement('div', 'sp-card');
    card.setAttribute('data-sp-playlist', item.name);
    const main = makeButton('sp-card-main', item.title);
    main.appendChild(makeCover(item.tone, 'i-moon-music', coverFor(item.name)));
    main.appendChild(makeElement('span', 'sp-card-name', item.title));
    main.appendChild(makeElement('span', 'sp-card-sub', captionFor(item)));
    card.appendChild(main);
    if (item.custom) {
      const remove = makeButton('sp-card-del', 'Delete playlist');
      remove.appendChild(makeIcon('i-trash'));
      card.appendChild(remove);
    }
    return card;
  }

  function makeNewPlaylistCard() {
    const card = makeElement('div', 'sp-card sp-card-new');
    card.setAttribute('data-sp-new', '1');
    const main = makeButton('sp-card-main', 'New playlist');
    main.appendChild(makeCover(0, 'i-plus'));
    main.appendChild(makeElement('span', 'sp-card-name', 'New playlist'));
    card.appendChild(main);
    return card;
  }

  function fill(container, children) {
    container.textContent = '';
    children.forEach((child) => container.appendChild(child));
  }

  function rebuildHome(items) {
    const plan = planHome(items);
    fill(home.grid, plan.tiles.map(makeTile));
    fill(home.madeRow, plan.made.map(makeCard));
    home.made.hidden = plan.made.length === 0;
    fill(home.listsRow, plan.lists.map(makeCard).concat(makeNewPlaylistCard()));
    home.lists.hidden = false;
  }

  /* ---- Recently played: one row per song, from the player's playback history ---------------------------
     The history (audio-player.js, "history") is newest first and holds every song that started, wherever it
     was played from (a playlist, Search, the queue), so a song played inside a playlist is its own row. The
     first RECENT_FIRST rows show, "Show more" opens up to RECENT_MAX. Tapping a row plays that song through
     the same flow as a Search result (NovelAudio.playTrack), which also moves it to the top of the history. */
  const RECENT_FIRST = 3;
  const RECENT_MAX = 30;
  let recentExpanded = false;
  let recentSignature = '';

  function stemOfPath(path) { return String(path || '').split(/[\\/]/).pop().replace(/\.[^.]*$/, ''); }

  function makeRecentRow(entry, isCurrent) {
    const track = entry.track;
    // The tag title, else the file name; a missing artist stays empty (nothing is made up).
    const title = (track && track.title) || entry.title || stemOfPath(entry.id);
    const artist = (track && track.artist) || entry.artist || '';
    const sub = entry.available ? artist : 'File not available' + (artist ? ' \u2022 ' + artist : '');

    const item = makeElement('li', 'sp-recent-item');
    const row = makeButton('sp-recent-row' + (isCurrent ? ' active' : '') + (entry.available ? '' : ' gone'),
      title + (artist ? ', ' + artist : '') + (isCurrent ? ', now playing' : '') + (entry.available ? '' : ', file not available'));
    row.setAttribute('data-sp-track', entry.id);
    if (isCurrent) row.setAttribute('aria-current', 'true');
    if (!entry.available) row.setAttribute('aria-disabled', 'true');
    row.appendChild(makeCover(0, 'i-moon-music', track ? getArtworkFor(track) : ''));
    const text = makeElement('span', 'sp-recent-text');
    text.appendChild(makeElement('span', 'sp-recent-title', title));
    if (sub) text.appendChild(makeElement('span', 'sp-recent-sub', sub));
    row.appendChild(text);
    if (isCurrent) {
      const now = makeElement('span', 'sp-recent-now');
      now.appendChild(makeIcon('i-headphones'));
      now.appendChild(makeElement('span', '', 'Now playing'));
      row.appendChild(now);
    }
    item.appendChild(row);
    if (entry.available) {
      // The "..." button: song options (song-menu.js).
      const more = makeButton('sp-recent-more-btn', 'Song options for ' + title);
      more.setAttribute('data-song-more', entry.id);
      more.appendChild(makeIcon('sp-more'));
      item.appendChild(more);
    }
    return item;
  }

  function syncRecent() {
    if (!home.recent || !home.recentList) return;
    const audio = window.NovelAudio;
    const entries = audio && audio.getHistoryEntries ? audio.getHistoryEntries(RECENT_MAX) : [];
    const currentId = audio && audio.getCurrentTrackId ? audio.getCurrentTrackId() : null;
    const shown = entries.slice(0, recentExpanded ? RECENT_MAX : RECENT_FIRST);

    const signature = shown.map((e) => e.id + '\u0001' + (e.available ? 1 : 0) + (e.id === currentId ? 'p' : '') + '\u0001' +
      (e.track ? e.track.title + '\u0001' + e.track.artist + '\u0001' + (getArtworkFor(e.track) ? 1 : 0) : e.title)).join('\u0002') +
      '\u0003' + entries.length + (recentExpanded ? 'x' : '');
    if (signature === recentSignature) return;
    recentSignature = signature;

    home.recent.hidden = entries.length === 0;
    fill(home.recentList, shown.map((e) => makeRecentRow(e, e.id === currentId)));
    if (home.recentMore) {
      home.recentMore.hidden = entries.length <= RECENT_FIRST;
      home.recentMore.textContent = recentExpanded ? 'Show less' : 'Show more';
      home.recentMore.setAttribute('aria-expanded', recentExpanded ? 'true' : 'false');
    }
  }

  function syncHome() {
    if (!home.grid || !home.madeRow || !home.listsRow) return;

    const baseGreeting = greetingForHour(new Date().getHours());
    const userName = (window.NovelAudio && window.NovelAudio.getSetting && window.NovelAudio.getSetting('userName')) || '';
    const greeting = userName ? (baseGreeting + '! ' + userName) : baseGreeting;
    if (home.greeting && home.greeting.textContent !== greeting) home.greeting.textContent = greeting;

    try { syncRecent(); } catch (error) { /* the rest of Home must still build */ }

    const items = readPlaylistRows();
    const signature = items.map((item) => item.name + '\u0001' + item.title + '\u0001' + item.count).join('\u0002');
    if (signature !== homeSignature) {
      homeSignature = signature;
      rebuildHome(items);
    }

    // Which playlist is selected: follows the player's row, so it stays right when the selection changes elsewhere.
    const selected = el.playlistList && el.playlistList.querySelector('li.active');
    const selectedName = selected ? selected.getAttribute('data-playlist-name') : '';
    home.root.querySelectorAll('[data-sp-playlist]').forEach((node) => {
      node.classList.toggle('active', node.getAttribute('data-sp-playlist') === selectedName);
    });
  }

  if (home.root) home.root.addEventListener('click', (event) => {
    const target = event.target.closest ? event.target : null;
    if (!target) return;

    // Recently played: "Show more / less", or a song row (a file that is gone is listed but cannot start).
    if (target.closest('[data-sp-recent-more]')) {
      recentExpanded = !recentExpanded;
      syncRecent();
      return;
    }
    const recentRow = target.closest('[data-sp-track]');
    if (recentRow) {
      if (recentRow.classList.contains('gone')) return;
      const audio = window.NovelAudio;
      if (audio && audio.playTrack) audio.playTrack(recentRow.getAttribute('data-sp-track'));
      scheduleSync();
      return;
    }

    // "New playlist": a sheet with a name and an optional description (the old name box in Now playing is the fallback).
    if (target.closest('[data-sp-new]')) {
      if (window.SongMenu && window.SongMenu.openCreate && window.SongMenu.openCreate()) return;
      const newRow = el.playlistList && el.playlistList.querySelector('li.pl-new');
      if (newRow) { newRow.click(); setView('track'); }
      return;
    }

    const holder = target.closest('[data-sp-playlist]');
    const row = holder ? findRow(holder.getAttribute('data-sp-playlist')) : null;
    if (!row) return;

    // Delete: the player's own two-tap confirm (first tap arms it, the second deletes).
    const remove = target.closest('.sp-card-del');
    if (remove) {
      const rowDelete = row.querySelector('.pl-del');
      if (rowDelete) {
        rowDelete.click();
        remove.classList.toggle('confirm', rowDelete.classList.contains('confirm'));
        setTimeout(() => remove.classList.remove('confirm'), 2500);
      }
      return;
    }

    // Choosing a playlist: the row applies the selection, and the document-level handler
    // below then opens its song list.
    row.click();
  });

  /* =======================================================================
     Mirroring the player's state into the kit's UI
     ======================================================================= */

  let lastSongKey = null;

  /** Copy the player's cover (or a music-note placeholder) into `target`. */
  function mirrorArtwork(target) {
    if (!target || !el.artwork) return;

    const sourceImage = el.artwork.querySelector('img');
    if (sourceImage) {
      const currentImage = target.querySelector('img');
      if (!currentImage || currentImage.src !== sourceImage.src) {
        target.innerHTML = '<img alt="" src="' + sourceImage.src + '">';
      }
    } else if (!target.querySelector('svg')) {
      target.innerHTML = '<svg class="ico"><use href="#i-moon-music"/></svg>';
    }
  }

  /** Opens the phone's share sheet with a text file of the source links of this list's songs. */
  function shareLinks() {
    const a = window.NovelAudio;
    const toast = (m) => { if (window.SongMenu && window.SongMenu.toast) window.SongMenu.toast(m); };
    if (!a || !a.sharePlaylistLinks) return;
    const name = (a._state && a._state.activePlaylist) || (el.albumCover && el.albumCover.getAttribute('data-pl-key')) || (a.getActivePlaylistKey ? a.getActivePlaylistKey() : 'all') || 'all';
    const r = a.sharePlaylistLinks(name, getPlaylistTitle());
    if (r.ok) return;
    toast(r.error === 'none' ? (r.total ? 'None of these songs has a source link yet' : 'There are no songs here yet') : 'Could not open the share sheet');
  }

  /* ---- Find in playlist: hides the rows of the Songs list that do not match what was typed ---- */
  let lastFindPlaylist = null;
  let findFrame = 0;

  function findNorm(s) {
    return String(s || '').normalize('NFKD').replace(/[\u0300-\u036f]/g, '').toLowerCase().replace(/\s+/g, ' ').trim();
  }

  /**
   * Read the searchable text for a queue row directly from its DOM every time.
   * We intentionally do NOT cache per-li node: the queue is rebuilt on every playlist
   * switch / add / remove, so a stale WeakMap entry on an old node is harmless, but
   * a stale entry on a *reused* node (which never happens here — innerHTML='' discards
   * all children) would silently return wrong results. Reading live is fast enough for
   * lists up to a few thousand rows and is always correct.
   */
  function rowText(li) {
    const t = li.querySelector('.sp-t');
    const a = li.querySelector('.sp-a');
    return findNorm((t ? t.textContent : '') + ' ' + (a ? a.textContent : ''));
  }

  function applyFind() {
    findFrame = 0;                           // frame consumed — allow next scheduleFind
    const queue = $('audio-queue');
    if (!queue || !el.albumFind) return;
    const raw = el.albumFind.value;
    const words = findNorm(raw).split(' ').filter(Boolean);
    let shown = 0;
    let total = 0;
    Array.prototype.forEach.call(queue.children, (li) => {
      total++;
      if (!words.length) {
        // No query — show everything and exit early per row.
        li.classList.remove('sp-find-miss');
        shown++;
        return;
      }
      const text = rowText(li);
      const hit = words.every((w) => text.indexOf(w) !== -1);
      li.classList.toggle('sp-find-miss', !hit);
      if (hit) shown++;
    });
    // "No results" banner: only when a query is typed AND every row is hidden.
    if (el.albumFindEmpty) {
      el.albumFindEmpty.classList.toggle('hidden', !(words.length && shown === 0 && total > 0));
    }
    // Show/hide the clear ✕ button that sits inside the find bar.
    const clearBtn = $('sp-album-find-clear');
    if (clearBtn) clearBtn.classList.toggle('hidden', !raw);
  }

  function scheduleFind() {
    // Cancel any pending frame before requesting a new one so rapid typing
    // never queues more than one pending applyFind call.
    if (findFrame) {
      if (window.cancelAnimationFrame) window.cancelAnimationFrame(findFrame);
      else window.clearTimeout(findFrame);
    }
    findFrame = window.requestAnimationFrame
      ? window.requestAnimationFrame(applyFind)
      : window.setTimeout(applyFind, 16);
  }

  /** Clears the find input and re-shows all rows. */
  function clearFind() {
    if (!el.albumFind) return;
    el.albumFind.value = '';
    applyFind();
    el.albumFind.focus();
  }

  function initFind() {
    if (!el.albumFind) return;
    el.albumFind.addEventListener('input', scheduleFind);
    el.albumFind.addEventListener('keydown', (e) => {
      if (e.key === 'Escape') { clearFind(); return; }
      if (e.key === 'Enter' && el.albumFind.blur) el.albumFind.blur();
    });
    // Clear button inside the find bar (injected here so the HTML stays simple).
    let clearBtn = $('sp-album-find-clear');
    if (!clearBtn) {
      const findBar = $('sp-album-find');
      if (findBar) {
        clearBtn = document.createElement('button');
        clearBtn.id = 'sp-album-find-clear';
        clearBtn.type = 'button';
        clearBtn.setAttribute('aria-label', 'Clear search');
        clearBtn.className = 'sp-icon-btn hidden';
        clearBtn.innerHTML = '<svg class="ico"><use href="#i-close"/></svg>';
        clearBtn.addEventListener('click', clearFind);
        findBar.appendChild(clearBtn);
      }
    }
    const queue = $('audio-queue');
    if (queue && typeof window.MutationObserver === 'function') {
      // childList: true  — catches rows being added / removed (playlist switch, add, remove).
      // subtree: false   — we only care about the li children, not what's inside them.
      // We always re-read row text live (rowText()), so subtree changes (title edits)
      // are picked up automatically on the next keystroke — no subtree observer needed.
      new window.MutationObserver(() => {
        if (el.albumFind && el.albumFind.value) scheduleFind();
      }).observe(queue, { childList: true });
    }
  }

  /** In the Songs tab's ... menu the picture is the playlist's cover, like the big cover behind it, never the song playing. */
  function syncSheetCover() {
    const target = el.sheetArt;
    if (!target) return;
    const url = coverFor((el.albumCover && el.albumCover.getAttribute('data-pl-key')) || 'all');
    const signature = 'pl|' + url.length + url.slice(-16);
    if (target.getAttribute('data-sheet-sig') === signature) return;
    target.setAttribute('data-sheet-sig', signature);
    target.innerHTML = url ? '<img alt="" src="' + url + '">' : '<svg class="ico"><use href="#i-moon-music"/></svg>';
  }

  /** The Songs tab's big cover is the PLAYLIST's cover (the one you chose, else its mosaic, else a placeholder),
   *  never the song that is playing: the icon stays as it is while songs change. Tapping it changes the cover. */
  function syncAlbumCover() {
    const target = el.albumCover;
    if (!target) return;
    const audio = window.NovelAudio;
    const key = (audio && audio._state && audio._state.activePlaylist) || 'all';
    const url = coverFor(key);
    const signature = key + '|' + url.length + url.slice(-16);
    if (target.getAttribute('data-pl-sig') === signature) return;
    target.setAttribute('data-pl-sig', signature);
    target.setAttribute('data-pl-key', key);
    target.innerHTML = url ? '<img alt="" src="' + url + '">' : '<svg class="ico"><use href="#i-moon-music"/></svg>';
  }

  function getPlaylistTitle() {
    return textOf(el.playlistLabel) || 'All songs';
  }

  /** Snapshot of everything the sync functions below need. */
  function readPlayerState() {
    return {
      title: textOf(el.title),
      artist: textOf(el.artist),
      hasTrack: isEnabled(el.seek),
      isPlaying: !!(el.play && el.play.classList.contains('is-playing')),
      playlist: getPlaylistTitle(),
      songCount: textOf(el.playlistCount),
    };
  }

  /** Song changed: slide the title/artist (full player + mini player) into place. */
  function animateIfSongChanged(state) {
    const songKey = state.hasTrack ? state.title + '\u0001' + state.artist : '';

    if (lastSongKey !== null && songKey && songKey !== lastSongKey) {
      restartSwapAnimation(el.title);
      restartSwapAnimation(el.artist);
      restartSwapAnimation($('sp-mini-text'));
    }
    lastSongKey = songKey;
  }

  function syncMiniPlayer(state) {
    if (el.mini) el.mini.classList.toggle('hidden', !state.hasTrack);
    if (el.miniTitle) el.miniTitle.textContent = state.hasTrack ? state.title : '';
    if (el.miniArtist) el.miniArtist.textContent = state.hasTrack ? state.artist : '';
    if (el.miniSub) el.miniSub.textContent = state.playlist;
  }

  function syncAlbumHeader(state) {
    const { songCount, playlist } = state;

    if (el.albumTitle) el.albumTitle.textContent = playlist;
    if (el.albumMeta) {
      el.albumMeta.textContent = songCount
        ? songCount + (songCount === '1' ? ' song' : ' songs')
        : 'No songs';
    }
    if (el.trackContext) el.trackContext.textContent = playlist;
    // The pencil and the description show for a playlist that has an editable record (not All songs / Liked / Recent).
    const audio = window.NovelAudio;
    const key = audio && audio.getActivePlaylistKey ? audio.getActivePlaylistKey() : '';
    const sum = key && audio.getPlaylistSummary ? audio.getPlaylistSummary(key) : { canEdit: false, description: '' };
    if (el.albumChips) el.albumChips.classList.toggle('hidden', !sum.canEdit);
    // Use the internal key (not the display label) so playlists with identical display
    // names still trigger a clear, and so programmatic switches (openPlaylist()) always clear.
    const findKey = key || playlist;
    if (el.albumFind && lastFindPlaylist !== findKey) {
      lastFindPlaylist = findKey;
      if (el.albumFind.value) { el.albumFind.value = ''; applyFind(); }
      else { applyFind(); }  // ensure no rows are stuck hidden from a prior playlist
    }
    if (el.albumDesc) {
      el.albumDesc.textContent = sum.description || '';
      el.albumDesc.classList.toggle('hidden', !sum.description);
    }

    if (el.albumPlay) {
      el.albumPlay.disabled = !!(el.play && el.play.disabled);
      // A song from another playlist is playing: this button would start THIS playlist, so it
      // shows Play, not Pause.
      const audio = window.NovelAudio;
      const outside = !!(audio && typeof audio.currentSongInSelection === 'function' && !audio.currentSongInSelection());
      el.albumPlay.classList.toggle('sp-outside', outside);
    }
    if (el.albumShuffle && el.shuffle) {
      el.albumShuffle.classList.toggle('active', el.shuffle.classList.contains('active'));
    }
  }

  function syncLibraryStats() {
    if (!el.playlistList) return;

    const rows = el.playlistList.querySelectorAll('li');
    const allSongsCount = el.playlistList.querySelector('li[data-playlist-name="all"] .pl-count');

    if (el.statPlaylists) el.statPlaylists.textContent = String(rows.length);
    if (el.statSongs) el.statSongs.textContent = allSongsCount ? allSongsCount.textContent : '0';
  }

  function describeSleepTimer(value) {
    if (value === '0') return 'Off';
    if (value === '-1') return 'End of track';
    return value + ' min';
  }

  function syncSheet(state) {
    if (!isSheetOpen()) return;

    const forPlaylist = el.sheet.getAttribute('data-sheet-mode') === 'playlist';
    if (el.sheetTitle) el.sheetTitle.textContent = forPlaylist ? getPlaylistTitle() : (state.hasTrack ? state.title : state.playlist);
    if (el.sheetArtist) el.sheetArtist.textContent = forPlaylist ? textOf(el.albumMeta) : (state.hasTrack ? state.artist : '');

    const isLiked = !!(el.like && el.like.classList.contains('liked'));
    if (el.likeLabel) el.likeLabel.textContent = isLiked ? 'Remove from Liked' : 'Like';

    const likeButton = el.sheet.querySelector('[data-sp-act="like"]');
    const addToButton = el.sheet.querySelector('[data-sp-act="addto"]');
    if (likeButton) likeButton.disabled = !isEnabled(el.like);
    if (addToButton) addToButton.disabled = !isEnabled(el.addTo);

    const sleepMinutes = el.sleep ? el.sleep.value : '0';
    if (el.sleepValue) el.sleepValue.textContent = describeSleepTimer(sleepMinutes);
    el.sheet.querySelectorAll('[data-sp-sleep]').forEach((option) => {
      option.classList.toggle('on', option.getAttribute('data-sp-sleep') === sleepMinutes);
    });
  }

  let syncFrame = 0;

  function sync() {
    syncFrame = 0;
    const state = readPlayerState();

    animateIfSongChanged(state);
    panel.classList.toggle('sp-playing', state.isPlaying);

    syncMiniPlayer(state);
    syncAlbumHeader(state);

    mirrorArtwork(el.miniArt);
    syncAlbumCover();
    if (isSheetOpen() && el.sheet.getAttribute('data-sheet-mode') === 'playlist') syncSheetCover();
    else mirrorArtwork(el.sheetArt);

    updateTint();
    scheduleMosaics();
    syncLibraryStats();
    syncHome();
    syncSheet(state);
  }

  /** Coalesce bursts of DOM mutations into a single sync per frame. */
  function scheduleSync() {
    if (!syncFrame) syncFrame = requestAnimationFrame(sync);
  }

  /** Keep the mini player's progress bar in step with the player's seek bar. */
  function updateMiniProgress() {
    if (document.hidden || !el.seek || !el.miniFill || panel.classList.contains('hidden')) return;

    const max = parseFloat(el.seek.max) || 1;
    const value = parseFloat(el.seek.value) || 0;
    el.miniFill.style.transform = 'scaleX(' + clamp(value / max, 0, 1) + ')';
  }

  /* =======================================================================
     Wiring: watch the player's elements and start up
     ======================================================================= */

  const observer = new MutationObserver(scheduleSync);

  // Elements whose content changes (text, children, artwork, playlist list).
  [el.title, el.artist, el.artwork, el.playlistLabel, el.playlistCount, el.playlistList].forEach((node) => {
    if (node) observer.observe(node, { childList: true, subtree: true, characterData: true });
  });

  // Elements whose state changes through attributes.
  [el.play, el.seek, el.like, el.addTo, el.shuffle, el.sleep, panel].forEach((node) => {
    if (node) observer.observe(node, { attributes: true, attributeFilter: ['class', 'disabled', 'value'] });
  });

  setInterval(updateMiniProgress, PROGRESS_INTERVAL_MS);

  initFind();
  setView('library', { immediate: true });
  scheduleSync();
  syncNotificationAccent();

  // Startup transition cleanup: remove .no-transition after initial layout settles
  const appWrapper = $('app') || panel;
  if (typeof window !== 'undefined' && typeof window.requestAnimationFrame === 'function') {
    requestAnimationFrame(() => {
      requestAnimationFrame(() => {
        if (appWrapper && appWrapper.classList) appWrapper.classList.remove('no-transition');
        if (panel && panel.classList) panel.classList.remove('no-transition');
      });
    });
  } else {
    if (appWrapper && appWrapper.classList) appWrapper.classList.remove('no-transition');
    if (panel && panel.classList) panel.classList.remove('no-transition');
  }
})();
