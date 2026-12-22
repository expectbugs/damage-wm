#!/usr/bin/env python3
"""End-to-end check for audio/align.py — no pytest, no network, no database.

    cd <repo>/audio
    /home/user/G2CC/audio/venv/bin/python tests/test_align.py

It makes up its own songs in a temp directory: `flite` speaks each word into a
file of its own (nothing is ever played), the words are laid at times the test
chooses, and a made-up backing goes under them. So the true start of every
word is known. align.py is run the way a caller runs it (`-m align`).

What this can show: that the known text is found, in order, near its true
times, and that what is not said gets no time. What it cannot show: how the
model does on SINGING — held notes, slurred words, harmonies, real mixes. The
trial over real tracks is for that.

About two minutes; it needs `flite`, `ffmpeg` and the model in the local cache.
"""

from __future__ import annotations

import contextlib
import io
import itertools
import json
import os
import shutil
import subprocess
import sys
import tempfile

import numpy as np

HERE = os.path.dirname(os.path.abspath(__file__))
AUDIO_DIR = os.path.dirname(HERE)
sys.path.insert(0, AUDIO_DIR)

import align  # noqa: E402

SR = 16000

_failures: list[str] = []


def check(cond: bool, what: str) -> None:
    if cond:
        print(f"  ok   {what}")
    else:
        print(f"  FAIL {what}")
        _failures.append(what)


# ------------------------------------------------------------------ fixtures

def command(args: list[str], stdin: bytes | None = None) -> bytes:
    res = subprocess.run(args, input=stdin, capture_output=True)
    if res.returncode != 0:
        raise RuntimeError(f"{args[0]} rc={res.returncode}: {res.stderr.decode(errors='replace')[:300]}")
    return res.stdout


def say(word: str, voice: str, work: str):
    """One spoken word, cut to where it is audible."""
    path = os.path.join(work, "word.wav")
    command(["flite", "-voice", voice, "-t", word.lower(), "-o", path])
    x = np.frombuffer(command(["ffmpeg", "-v", "error", "-i", path, "-ac", "1", "-ar", str(SR),
                               "-f", "f32le", "-"]), dtype=np.float32)
    loud = np.sqrt(np.convolve(x * x, np.ones(80) / 80, "same"))
    on = np.nonzero(loud > 0.02 * loud.max())[0]
    return x[on[0]:on[-1] + 1]


def backing(n: int):
    """Chords that change every two seconds and a noise hit every half second."""
    rnd, t, y = np.random.default_rng(1), np.arange(n) / SR, np.zeros(n)
    chords = [(220, 277, 330), (196, 247, 294), (175, 220, 262), (165, 208, 247)]
    for k, i in enumerate(range(0, n, 2 * SR)):
        s = slice(i, min(n, i + 2 * SR))
        for f, h in itertools.product(chords[k % 4], (1, 2, 3)):
            y[s] += np.sin(2 * np.pi * f * h * t[s]) / h * np.exp(-0.8 * (t[s] - t[i]))
    for i in range(0, n, SR // 2):
        m = min(n, i + 1600) - i
        y[i:i + m] += 2 * rnd.standard_normal(m) * np.exp(-np.arange(m) / 400)
    return y / np.sqrt(np.mean(y * y))


def make_song(path: str, lines: list[str], voice: str, work: str) -> list[list[int]]:
    """Writes the song; returns the ms each word begins at, line by line. The
    backing is as loud as the voice."""
    at, laid, truth = 3.0, [], []
    for line in lines:
        truth.append([])
        for word in line.split():
            x = say(word, voice, work)
            truth[-1].append(round(at * 1000))
            laid.append((round(at * SR), x))
            at += len(x) / SR + 0.08
        at += 1.0
    y = np.zeros(round((at + 2) * SR))
    for i, x in laid:
        y[i:i + len(x)] += x
    y += backing(y.size) * np.sqrt(np.mean(y[np.abs(y) > 0.01] ** 2))
    pcm = (y / np.abs(y).max() * 0.7).astype("<f4").tobytes()
    command(["ffmpeg", "-v", "error", "-y", "-f", "f32le", "-ar", str(SR), "-ac", "1", "-i", "-", path], pcm)
    return truth


def stamp(ms: int, marks: str = "[]") -> str:
    return f"{marks[0]}{ms // 60000:02d}:{ms % 60000 // 1000:02d}.{ms % 1000 // 10:02d}{marks[1]}"


def run_align(*args: str) -> subprocess.CompletedProcess:
    return subprocess.run([sys.executable, "-m", "align", *args], cwd=AUDIO_DIR, capture_output=True)


def result(proc: subprocess.CompletedProcess) -> dict | None:
    check(proc.returncode == 0, f"exit 0 (got {proc.returncode}: {proc.stderr.decode(errors='replace')[-300:]})")
    return json.loads(proc.stdout) if proc.returncode == 0 else None


def off_by(lines: list[dict], truth: list[list[int]]):
    """Found minus true, for every word that was placed."""
    return np.array([w["ms"] - t for x, row in zip(lines, truth) for w, t in zip(x["words"], row)
                     if w["ms"] is not None])


# --------------------------------------------------------------------- tests

SONG = ["There is a river running through the valley", "I was waiting for the morning light",
        "Don't let the summer slip away", "Every little window has a story to tell",
        "We go round and round again", "There is a river running through the valley",
        "Seven silver horses on the mountain", "Carry me home before the winter"]
OTHER = ["Tell me when thunder starts to fade", "Nobody knows my reason why",
         "Put your hands inside mine tonight", "Broken glass with paper flowers",
         "Higher higher lift us up", "Down below that city sleeps"]


def path_cases() -> None:
    print("[case] the best path is the best of all paths, counted one by one")
    rnd = np.random.default_rng(7)
    good = 0
    for _ in range(60):
        n, frames = int(rnd.integers(1, 4)), int(rnd.integers(6, 9))
        ids = rnd.integers(0, 2, n)                       # two pieces only, so repeats are common
        by_id = np.log(rnd.random((frames, 2)))
        said, blank = by_id[:, ids], np.log(rnd.random(frames))
        same = np.concatenate(([False], ids[1:] == ids[:-1]))
        best = (-np.inf, None)
        # A path is where each piece begins and ends; every other frame is blank.
        for cut in itertools.combinations_with_replacement(range(frames + 1), 2 * n):
            b, e = cut[0::2], cut[1::2]
            if any(x >= z for x, z in zip(b, e)) or any(same[i] and b[i] == e[i - 1] for i in range(1, n)):
                continue
            total = blank.sum() + sum((said[b[i]:e[i], i] - blank[b[i]:e[i]]).sum() for i in range(n))
            best = max(best, (total, (b, e)))
        begins, ends = align.best_path(said, blank, same)
        good += (tuple(begins), tuple(ends)) == best[1]
    check(good == 60, f"{good} of 60 made-up tables agree")


def text_cases() -> None:
    print("[case] the lyric text is read as LyricsSync reads it")
    lines, stamped = align.parse("[ar:Nobody]\n[00:20.5]<00:20.50>two <00:21.00> words\r\n\n"
                                 "[00:10.00][01:02.345]twice\nno stamp\n[00:15]\n")
    check(stamped and lines == [{"ms": 10000, "text": "twice"}, {"ms": 15000, "text": ""},
                                {"ms": 20500, "text": "two words"}, {"ms": 62345, "text": "twice"}],
          f"stamps, word stamps, repeats, gaps and labels ({lines})")
    lines, stamped = align.parse("[Chorus]\nfirst  line\n\nsecond\n")
    check(not stamped and lines == [{"ms": None, "text": "first line"}, {"ms": None, "text": "second"}],
          f"plain text ({lines})")

    print("[case] the report's distances: the median, the 90th percentile, the share within 100 ms, the signed median")
    row = align._table_row("a", "1:00", 4, 3, 3, [0, 100, 50])
    check(row.endswith("| 50 | 90 | 100 % | +50 |"), f"0, 100 and 50 ms after the stamps ({row})")


def damaged_case(song: str, work: str) -> None:
    print("[case] a damaged sound file is said on stderr, though ffmpeg exits 0")
    with open(song, "rb") as f:
        data = bytearray(f.read())
    third = len(data) // 3
    data[third:2 * third] = b"\x55" * third
    damaged = os.path.join(work, "damaged.flac")
    with open(damaged, "wb") as f:
        f.write(data)
    got = []
    for path in (song, damaged):
        err = io.StringIO()
        with contextlib.redirect_stderr(err):
            got.append((align.decode(path).size / SR, err.getvalue()))
    (whole, quiet), (short, said) = got
    check(quiet == "", f"the whole file: {whole:.1f} s, nothing said")
    head = f"align: ffmpeg on {damaged}: "
    check(short < whole and said.startswith(head) and len(said.strip()) > len(head),
          f"its middle overwritten: {short:.1f} s, said with the path ({said.strip()!r})")


def main() -> int:
    work = tempfile.mkdtemp(prefix="damage-align-test-")
    try:
        path_cases()
        text_cases()

        song = os.path.join(work, "song.flac")
        print(f"[fixture] {len(SONG)} spoken lines over a made-up backing → {song}")
        truth = make_song(song, SONG, "slt", work)
        damaged_case(song, work)

        print("[case] a stamped text: every word near its true start")
        # One line in capitals, one with word stamps, a gap line, a line nobody
        # says, and words with no letters or in a script the model does not know.
        said = [*SONG[:1], SONG[1].upper(), *SONG[2:]]
        said[3] = " ".join(f"{stamp(t, '<>')}{w}" for w, t in zip(SONG[3].split(), truth[3]))
        said[4] += " ♪ 日本"
        rows = [f"{stamp(row[0])}{line}" for row, line in zip(truth, said)]
        unsaid = truth[-1][-1] + 1500
        lrc = os.path.join(work, "song.lrc")
        with open(lrc, "w", encoding="utf-8") as f:
            f.write("\n".join(["[ti:Made up]", *rows, f"{stamp(unsaid - 200)}",
                               f"{stamp(unsaid)}umbrellas quietly multiply"]) + "\n")
        proc = run_align(song, lrc)
        got = result(proc)
        if got is None:
            return 1
        check(got["align"] == 1 and got["held"] is True, "version 1, held to its stamps")
        check(len(got["lines"]) == len(SONG) + 2, f"{len(got['lines'])} lines, the gap line among them")
        check([w["text"] for w in got["lines"][4]["words"]] == [*SONG[4].split(), "♪", "日本"],
              "a line's words are its text's words, none left out")
        check(all(" ".join(w["text"] for w in x["words"]) == x["text"] for x in got["lines"]),
              "the words of every line join to its text")
        sung = got["lines"][:len(SONG)]
        d = off_by(sung, truth)
        count = sum(map(len, truth))
        check(d.size >= 0.9 * count, f"{d.size} of {count} said words placed")
        check(abs(np.median(d)) <= 40 and np.percentile(np.abs(d), 90) <= 200,
              f"off by {np.median(d):+.0f} ms at the median, 90 % within {np.percentile(np.abs(d), 90):.0f} ms")
        check(all(w["ms"] is not None for w in sung[1]["words"]), "the line in capitals is placed whole")
        times = [w["ms"] for x in got["lines"] for w in x["words"] if w["ms"] is not None]
        check(times == sorted(times), "times never go back")
        check(all(w["ms"] is None for w in got["lines"][4]["words"][-2:]),
              "no time for a sign or for a script the model does not know")
        check(all(w["ms"] is None for w in got["lines"][-1]["words"]),
              f"no time for words nobody says ({got['lines'][-1]['words']})")
        words = count + 1 + 3              # 日本 and the unsaid line count, the sign does not
        check(got["words"] == words and got["placed"] == len(times),
              f"{got['placed']} of {got['words']} words counted as placed (expected of {words})")

        print("[case] -o writes the same bytes, and a second run gives the same times")
        out = os.path.join(work, "song.words.json")
        proc = run_align(song, lrc, "-o", out)
        check(proc.returncode == 0 and proc.stdout == b"", "exit 0, stdout empty")
        with open(out, "rb") as f:
            check(json.loads(f.read()) == got, "the file holds the same result")

        print("[case] a plain text: the chorus said twice is found twice")
        plain = os.path.join(work, "song.txt")
        with open(plain, "w", encoding="utf-8") as f:
            f.write("[Verse]\n" + "\n".join(SONG) + "\n")
        got = result(run_align(song, plain))
        if got is not None:
            d = off_by(got["lines"], truth)
            check(got["held"] is False and all(x["ms"] is None for x in got["lines"]), "not held, no line stamps")
            check(d.size >= 0.9 * count and np.percentile(np.abs(d), 90) <= 200,
                  f"{d.size} of {count} words, 90 % within {np.percentile(np.abs(d), 90):.0f} ms")

        print("[case] the trial: one report, its figures against stamps known to be late")
        second = os.path.join(work, "second.flac")
        truth2 = make_song(second, OTHER, "rms", work)
        late = 5000

        def lrc_of(lines, starts, by=0):
            return "\n".join(f"{stamp(s[0] + by)}{x}" for x, s in zip(lines, starts))

        listed = os.path.join(work, "list.jsonl")
        tracks = [(song, lrc_of(SONG, truth, late)), (second, lrc_of(OTHER, truth2)),
                  (second, "\n".join(SONG[:5])), (os.path.join(work, "gone.flac"), "[00:01.00]a")]
        with open(listed, "w", encoding="utf-8") as f:
            f.write("\n".join(json.dumps({"audio": a, "lyrics": t}) for a, t in tracks) + "\n")
        before = {n: os.stat(os.path.join(work, n)).st_mtime_ns for n in os.listdir(work)}
        report = os.path.join(work, "report.md")
        proc = run_align("--trial", listed, "--report", report)
        check(proc.returncode == 1 and proc.stdout == b"", f"exit 1 for the track that is gone (got {proc.returncode})")
        after = {n: os.stat(os.path.join(work, n)).st_mtime_ns for n in os.listdir(work)}
        check(after.pop("report.md", None) is not None and after == before,
              "the report is the only file written in the songs' folder")
        with open(report, encoding="utf-8") as f:
            text = f.read()
        free, held = (([c.strip() for c in r.strip("|").split("|")] for r in part.splitlines() if r.startswith("| "))
                      for part in text.split("## Not aligned")[0].split("## Held"))
        free, held = list(free)[1:], list(held)[1:]
        check([r[0] for r in free] == ["song.flac", "second.flac", "second.flac", "**all**"]
              and [r[0] for r in held] == ["song.flac", "second.flac", "**all**"],
              "a row a track and one for all; the unstamped text only under Free")
        check(abs(int(free[0][8]) + late) <= 200 and free[0][7] == "0 %",
              f"Free does not follow the stamps: {free[0][8]} ms against stamps {late} ms late")
        check(abs(int(free[1][8])) <= 150 and int(free[1][7].split()[0]) >= 50,
              f"true stamps: {free[1][8]} ms, {free[1][7]} within 100 ms")
        check(int(held[0][3].split()[0]) < 50 <= int(held[1][3].split()[0]),
              f"Held: {held[0][3]} placed with the late stamps, {held[1][3]} with the true ones")
        check(int(free[2][3].split()[0]) <= 25 and free[2][4] == "0 of 0",
              f"another song's text: {free[2][3]} of its words placed")
        n = [int(free[i][4].split()[0]) for i in (0, 1)]
        check(free[3][4] == f"{sum(n)} of {len(SONG) + len(OTHER)}" and free[3][2] == str(sum(int(r[2]) for r in free[:3])),
              f"the last row is all of them ({free[3][2]} words, {free[3][4]})")
        check("gone.flac: RuntimeError" in text and "4 tracks, 1 of them not aligned" in text,
              "the track that is gone is named with its reason")

        print("[case] failures are loud, and leave stdout empty")
        junk = os.path.join(work, "junk.mp3")
        with open(junk, "wb") as f:
            f.write(b"this is not audio\n" * 100)
        empty = os.path.join(work, "empty.txt")
        with open(empty, "w", encoding="utf-8") as f:
            f.write("♪\n")
        for what, code, args in (("a missing file", 2, (os.path.join(work, "nope.flac"), plain)),
                                 ("a trial with no report named", 2, ("--trial", listed)),
                                 ("a file that is not audio", 1, (junk, plain)),
                                 ("a text with no words", 1, (song, empty)),
                                 ("a list that is not one", 1, ("--trial", plain, "--report", report + "2"))):
            proc = run_align(*args)
            check(proc.returncode == code and proc.stdout == b"" and b"align:" in proc.stderr,
                  f"{what}: exit {code} (got {proc.returncode}), a reason on stderr")
    finally:
        shutil.rmtree(work, ignore_errors=True)

    print()
    if _failures:
        print(f"FAILED: {len(_failures)} check(s)")
        for f in _failures:
            print(f"  - {f}")
        return 1
    print("all checks passed")
    return 0


if __name__ == "__main__":
    sys.exit(main())
