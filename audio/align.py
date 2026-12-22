#!/usr/bin/env python3
"""Word times for a song — a sound file and its lyric text in, JSON out.

    cd <repo>/audio
    /home/user/G2CC/audio/venv/bin/python -m align song.flac song.lrc > song.words.json
    /home/user/G2CC/audio/venv/bin/python -m align --trial LIST --report REPORT.md

`MUSIC.md` §14 D: the text is known, so nothing is transcribed. A speech model
gives, for every 80 ms of sound, how likely each piece of a word is; the best
path of the known text through those frames (CTC forced alignment, Viterbi)
says where each word begins.

The lyric text is LRC or plain, read by the rules of `LyricsSync.parse`. With
line stamps, each line is held to within HOLD_S of its own stamps; without
them the whole text is laid over the whole sound.

The output, lines and words in the text's order:

    {"align": 1, "audio_ms": …, "held": true, "words": 312, "placed": 301,
     "lines": [{"ms": 12340, "text": "…",
                "words": [{"text": "Hello", "ms": 12400, "score": -0.03}, …]}]}

`ms` is null for a word that could not be placed: a script the model does not
know, no letters in it, or a score under MIN_SCORE. No time is ever filled in
from its neighbours — an effect must not play on a guess. `words` counts the
words that have letters. A word's end is not given: the model marks where a
word is recognised, not how long it is held.

The trial (`--trial`) reads a list, one JSON object a line, `{"audio": path,
"lyrics": text}`, and writes one Markdown report: how far each line's first
word falls from that line's own stamp, and the share of words placed.

Beside that report, or the file `-o` names, three small tokenizer files stand
in the system's temp folder while the model loads (the library reads them as
files); they are removed once it is loaded. No other file is written.

The model is the word-timing model inside NVIDIA's `canary-1b-v2.nemo` (CTC,
25 European languages), read from the local model cache; nothing is fetched.
It runs on the processor.

Failures are loud: a reason on stderr and a non-zero exit (2 = bad arguments
or a missing file, 1 = the work failed). Nothing is written to stdout then.
A damaged sound file that ffmpeg can still read is aligned, and what ffmpeg
wrote about it goes to stderr with the file's path.
"""

from __future__ import annotations

import argparse
import contextlib
import json
import math
import os
import re
import subprocess
import sys
import tarfile
import tempfile
import time
import unicodedata

MODEL_REPO = "nvidia/canary-1b-v2"
MODEL_FILE = "canary-1b-v2.nemo"
MODEL_PART = "timestamps_asr_model"     # its config and weights inside the archive

SR = 16000                # the model's rate
FRAME = 1280              # samples a model frame: 10 ms hop, subsampled by 8
FRAME_MS = 80

# The model learned on pieces of up to 40 s, so a song goes through it in
# pieces of 32 s; only the middle 24 s of each are kept.
CORE = 300                # frames kept of a piece
CONTEXT = 50              # frames heard on each side of them

THREADS = 8               # leaves the rest of the PC to other work

HOLD_S = 2.0              # how far outside its own stamps a line may be placed
OUTSIDE = -30.0           # added a frame to a word piece outside its line's hold

# The model marks a word once it has heard enough of it, not where it begins.
# Measured on synthesized speech (four voices, words laid at known times): the
# mark is 50-102 ms late at the median at a natural pace, and 90-245 ms late
# where the same words are drawn out to 1.6 and 2.4 times their length. Sung
# words are not measured; the trial's signed median shows what is left on them.
ONSET_LAG_MS = 80

# A word's score is the mean over its pieces of the natural log of the piece's
# best probability in the frames given to it. Measured on the same speech, under
# a backing up to 6 dB louder than the voice: 94 % of the words said score above
# this, and 7 % of the words of another text laid over the same sound.
MIN_SCORE = -4.0


# ------------------------------------------------------------------- lyrics

# The same three forms as `LyricsSync.kt` STAMP, WORD and META.
_STAMP = re.compile(r"\[(\d{1,2}):(\d{2})(?:[.:](\d{1,3}))?]")
_WORD = re.compile(r"<(\d{1,2}):(\d{2})(?:[.:](\d{1,3}))?>")
_META = re.compile(r"^\[[a-zA-Z]+:[^]]*]\s*$")
_LABEL = re.compile(r"^\s*\[[^]]*]\s*$")            # [Chorus] in a plain text


def _ms(m: re.Match) -> int:
    return int(m[1]) * 60_000 + int(m[2]) * 1000 + int((m[3] or "0").ljust(3, "0"))


def parse(text: str) -> tuple[list[dict], bool]:
    """(lines as {ms, text}, stamped). Stamped text gives `LyricsSync.parse`'s
    lines in its order; word stamps already in it are dropped. A line's text
    differs from that parser's in two cases: text before the line's first word
    stamp is kept here and dropped there, and a run of white space inside a
    line is one space here and kept as it is there. Plain text gives every line
    that has something on it, `ms` null."""
    out = []
    for raw in text.split("\n"):
        line = raw.rstrip("\r")
        stamps = list(_STAMP.finditer(line))
        if _META.match(line) or not stamps:
            continue
        rest = " ".join(_WORD.sub(" ", line[stamps[-1].end():]).split())
        out += [{"ms": _ms(s), "text": rest} for s in stamps]
    if out:
        return sorted(out, key=lambda x: x["ms"]), True
    return [{"ms": None, "text": " ".join(x.split())} for x in text.split("\n")
            if x.strip() and not _LABEL.match(x)], False


def _spoken(word: str) -> str:
    """What the model is asked to find for a word: letters, digits and inner
    apostrophes, in lower case; empty when the word has none."""
    w = unicodedata.normalize("NFKC", word).replace("’", "'").lower()
    w = "".join(c if c == "'" or unicodedata.category(c)[0] in "LMN" else " " for c in w)
    return " ".join(p for p in (q.strip("'") for q in w.split()) if p)


# -------------------------------------------------------------------- sound

def decode(path: str):
    """Mono samples at SR, whatever the container, through ffmpeg."""
    import numpy as np

    res = subprocess.run(
        ["ffmpeg", "-v", "error", "-nostdin", "-i", path, "-map", "0:a:0", "-vn",
         "-ac", "1", "-ar", str(SR), "-f", "f32le", "-"], capture_output=True)
    if res.returncode != 0:
        raise RuntimeError(f"ffmpeg rc={res.returncode} on {path}: "
                           f"{res.stderr.decode(errors='replace').strip()[:300]}")
    # ffmpeg passes over damaged sound and still exits 0; the words after the gap are then early.
    if res.stderr:
        print(f"align: ffmpeg on {path}: {res.stderr.decode(errors='replace').strip()}",
              file=sys.stderr, flush=True)
    y = np.frombuffer(res.stdout, dtype=np.float32)
    if y.size == 0:
        raise RuntimeError(f"{path}: decoded 0 samples — the file or its container is unusable")
    return y


class Aligner:
    """The model and its vocabulary. One is made a run; a trial uses it for
    every track."""

    def __init__(self) -> None:
        # Read at import by the libraries below: no network, no graphics card.
        os.environ["HF_HUB_OFFLINE"] = "1"
        os.environ["CUDA_VISIBLE_DEVICES"] = ""
        import torch
        from huggingface_hub import hf_hub_download
        from huggingface_hub.errors import LocalEntryNotFoundError
        from nemo.utils import logging as nemo_logging

        nemo_logging.setLevel(nemo_logging.ERROR)
        torch.set_num_threads(THREADS)
        try:
            path = hf_hub_download(MODEL_REPO, MODEL_FILE, local_files_only=True)
        except LocalEntryNotFoundError as e:
            raise RuntimeError(f"the model {MODEL_REPO} ({MODEL_FILE}, 6.4 GB) is not in the "
                               f"local model cache, and this script fetches nothing") from e
        self.model = self._load(path)
        # The case of a lyric says nothing about how it is sung, so pieces that
        # differ in case alone count as one: every id a lower-case piece stands for.
        self.tokenizer = self.model.tokenizer
        self.blank = self.tokenizer.vocab_size
        self.alike: dict[str, list[int]] = {}
        for i, piece in enumerate(self.tokenizer.ids_to_tokens(list(range(self.blank)))):
            self.alike.setdefault(piece.lower(), []).append(i)

    @staticmethod
    def _load(path: str):
        """The timing model alone, out of an archive that also holds a larger
        transcriber: the weights are read in place, never unpacked to disk."""
        import torch
        from nemo.collections.asr.models import EncDecCTCModelBPE
        from omegaconf import OmegaConf, open_dict

        with tarfile.open(path, "r:") as tar, tempfile.TemporaryDirectory(prefix="damage-align-") as tmp:
            cfg = OmegaConf.load(tar.extractfile(f"./{MODEL_PART}_config.yaml"))
            with open_dict(cfg):
                for key in ("model_path", "vocab_path", "spe_tokenizer_vocab"):
                    name = cfg.tokenizer[key].removeprefix("nemo:")
                    cfg.tokenizer[key] = os.path.join(tmp, name)
                    with open(cfg.tokenizer[key], "wb") as f:
                        f.write(tar.extractfile(f"./{name}").read())
                for key in ("train_ds", "validation_ds", "test_ds", "optim"):
                    cfg.pop(key, None)
            model = EncDecCTCModelBPE(cfg=cfg, trainer=None)
            # The first values are dropped before the real ones are read, so the
            # 2.5 GB of weights are held once and not twice.
            for mod in model.modules():
                for name, p in list(mod.named_parameters(recurse=False)):
                    setattr(mod, name, torch.nn.Parameter(torch.empty_like(p, device="meta"),
                                                          requires_grad=False))
            model.load_state_dict(
                torch.load(tar.extractfile(f"./{MODEL_PART}_weights.ckpt"),
                           map_location="cpu", weights_only=True), strict=True, assign=True)
        model.eval()
        model.preprocessor.featurizer.dither = 0.0      # the same sound, the same times
        return model

    def pieces(self, word: str) -> list[str]:
        """The word's pieces in lower case; empty when the model cannot spell it."""
        said = _spoken(word)
        ids = self.tokenizer.text_to_ids(said) if said else []
        if self.tokenizer.unk_id in ids:
            return []
        return [p.lower() for p in self.tokenizer.ids_to_tokens(ids)]

    def hear(self, y, pieces: list[str]):
        """(frames × pieces, frames): the log-probability of each piece, and of
        the blank, in every frame of the sound."""
        import numpy as np
        import torch

        frames = math.ceil(y.size / FRAME)
        y = np.pad(y, (0, frames * FRAME - y.size))
        said = np.empty((frames, len(pieces)), dtype=np.float32)
        blank = np.empty(frames, dtype=np.float32)
        for a in range(0, frames, CORE):
            b = min(frames, a + CORE)
            lo, hi = max(0, a - CONTEXT), min(frames, b + CONTEXT)
            x = torch.from_numpy(y[lo * FRAME:hi * FRAME].copy())[None]
            with torch.inference_mode():
                lp = self.model(input_signal=x, input_signal_length=torch.tensor([x.shape[1]]))[0][0]
                lp = lp[a - lo:b - lo]
                for i, p in enumerate(pieces):
                    said[a:b, i] = lp[:, self.alike[p]].logsumexp(1).numpy()
                blank[a:b] = lp[:, self.blank].numpy()
        return said, blank


# ---------------------------------------------------------------- alignment

def best_path(said, blank, same):
    """The frame each piece begins in, for the likeliest path that says every
    piece in order. `said` is frames × pieces in the text's order; `same[i]` is
    true where piece i repeats piece i-1, which needs a blank between them.

    States are blank, piece, blank, piece, …, blank; a step stays, moves one
    on, or passes over the blank between two different pieces."""
    import numpy as np

    frames, n = said.shape
    if frames < n + int(same.sum()):
        raise RuntimeError(f"{n} word pieces do not fit in {frames} frames of sound — "
                           f"the text does not belong to this file")
    states = 2 * n + 1
    skip = np.zeros(states, dtype=bool)
    skip[3::2] = ~same[1:]
    v = np.full(states, -np.inf)
    v[0], v[1] = blank[0], said[0, 0]
    back = np.zeros((frames, states), dtype=np.int8)
    heard = np.empty(states)
    for t in range(1, frames):
        heard[0::2], heard[1::2] = blank[t], said[t]
        came = np.full((3, states), -np.inf)
        came[0] = v
        came[1, 1:] = v[:-1]
        came[2, 2:] = np.where(skip[2:], v[:-2], -np.inf)
        back[t] = came.argmax(0)
        v = came.max(0) + heard
    s = states - 1 if v[-1] >= v[-2] else states - 2
    begins = np.zeros(n, dtype=np.int64)
    ends = np.zeros(n, dtype=np.int64)
    for t in range(frames - 1, -1, -1):
        if s % 2:
            begins[s // 2] = t
            ends[s // 2] = max(ends[s // 2], t + 1)
        s -= int(back[t, s])
    return begins, ends


def place(lines: list[dict], heard, held: bool) -> list[list[dict]]:
    """Each line's words with their times. `heard` is `listen`'s."""
    import numpy as np

    spelled, names, said, blank = heard
    col = {p: i for i, p in enumerate(names)}
    seq = [(i, j, p) for i, row in enumerate(spelled) for j, word in enumerate(row) for p in word]
    out = [[{"text": w, "ms": None, "score": None} for w in x["text"].split()] for x in lines]
    if not seq:
        return out
    order = np.array([col[p] for _, _, p in seq])
    e = said[:, order].astype(np.float64)
    if held:
        at = np.arange(e.shape[0]) * FRAME_MS
        stamps = sorted({x["ms"] for x in lines})
        after = dict(zip(stamps, stamps[1:] + [math.inf]))
        for i in {i for i, _, _ in seq}:
            lo = lines[i]["ms"] - HOLD_S * 1000
            hi = after[lines[i]["ms"]] + HOLD_S * 1000
            mine = [k for k, s in enumerate(seq) if s[0] == i]
            e[np.ix_((at < lo) | (at > hi), mine)] += OUTSIDE
    same = np.concatenate(([False], order[1:] == order[:-1]))
    begins, ends = best_path(e, blank, same)
    scores: dict[tuple[int, int], list[float]] = {}
    first: dict[tuple[int, int], int] = {}
    for k, (i, j, _) in enumerate(seq):
        first.setdefault((i, j), int(begins[k]))
        scores.setdefault((i, j), []).append(float(e[begins[k]:ends[k], k].max()))
    for (i, j), s in scores.items():
        score = sum(s) / len(s)
        out[i][j]["score"] = round(score, 2)
        if score >= MIN_SCORE:
            out[i][j]["ms"] = max(0, first[i, j] * FRAME_MS - ONSET_LAG_MS)
    return out


def listen(aligner: Aligner, y, lines: list[dict]):
    """The slow half, done once a track: every word's pieces, and the model's
    figures for each of them over the whole sound."""
    spelled = [[aligner.pieces(w) for w in x["text"].split()] for x in lines]
    names = sorted({p for row in spelled for word in row for p in word})
    return (spelled, names, *aligner.hear(y, names))


def counted(rows: list[list[dict]]) -> tuple[int, int]:
    """(words that have letters, those of them that were placed)."""
    words = [w for row in rows for w in row if _spoken(w["text"])]
    return len(words), sum(w["ms"] is not None for w in words)


def align(audio: str, text: str) -> dict:
    lines, stamped = parse(text)
    if not any(_spoken(x["text"]) for x in lines):
        raise RuntimeError("the lyric text has no words")
    y = decode(audio)
    aligner = Aligner()
    rows = place(lines, listen(aligner, y, lines), stamped)
    words, placed = counted(rows)
    print(f"align: {os.path.basename(audio)} — {y.size / SR:.1f} s, {len(lines)} lines, "
          f"{placed} of {words} words placed", file=sys.stderr, flush=True)
    return {"align": 1, "audio_ms": round(y.size * 1000 / SR), "held": stamped,
            "words": words, "placed": placed,
            "lines": [{**x, "words": row} for x, row in zip(lines, rows)]}


# -------------------------------------------------------------------- trial

MODES = ("free", "held")


def _first_words(lines: list[dict], rows: list[list[dict]]) -> tuple[int, list[int]]:
    """(stamped lines with words, first word minus stamp in ms for each of them
    whose first word was placed)."""
    firsts = [(x["ms"], next(w for w in row if _spoken(w["text"])))
              for x, row in zip(lines, rows) if x["ms"] is not None and _spoken(x["text"])]
    return len(firsts), [w["ms"] - at for at, w in firsts if w["ms"] is not None]


def _table_row(name: str, length: str, words: int, placed: int, firsts: int, off: list[int]) -> str:
    import numpy as np

    share = f"{100 * placed / words:.0f} %" if words else "–"
    if off:
        far = np.abs(off)
        figures = (f"{np.median(far):.0f} | {np.percentile(far, 90):.0f} | "
                   f"{100 * np.mean(far <= 100):.0f} % | {np.median(off):+.0f}")
    else:
        figures = "– | – | – | –"
    return (f"| {name.replace('|', '/')} | {length} | {words} | {share} | "
            f"{len(off)} of {firsts} | {figures} |")


def trial(tracks: list[dict], report: str) -> int:
    """Aligns every track both ways and writes the one report. A track that
    fails is named in it with the reason and the rest go on; the number of
    those is returned."""
    aligner = Aligner()
    table: dict[str, list[str]] = {m: [] for m in MODES}
    total = {m: [0, 0, 0, []] for m in MODES}       # words, placed, first words, offsets
    failed: list[str] = []
    for n, track in enumerate(tracks, 1):
        name = os.path.basename(track["audio"])
        t0 = time.monotonic()
        try:
            lines, stamped = parse(track["lyrics"])
            y = decode(track["audio"])
            heard = listen(aligner, y, lines)
            secs = int(y.size / SR)
            for mode in MODES if stamped else MODES[:1]:
                rows = place(lines, heard, mode == "held")
                firsts, off = _first_words(lines, rows)
                figures = (*counted(rows), firsts, off)
                table[mode].append(_table_row(name, f"{secs // 60}:{secs % 60:02d}", *figures))
                total[mode] = [a + b for a, b in zip(total[mode], figures)]
        except Exception as e:  # noqa: BLE001 — in the report and on stderr; the rest go on
            failed.append(f"- {name}: {type(e).__name__}: {e}")
            print(f"align: FAILED on {track['audio']}: {type(e).__name__}: {e}",
                  file=sys.stderr, flush=True)
            continue
        print(f"align: {n} of {len(tracks)}: {name}, {time.monotonic() - t0:.0f} s",
              file=sys.stderr, flush=True)

    head = ("| track | length | words | placed | first words measured | median ms | p90 ms | "
            "within 100 ms | signed median ms |\n|---|---|---|---|---|---|---|---|---|")
    text = f"""# The word-timing trial

Each line's first word against that line's own stamp, in milliseconds ("signed": + is after the stamp), and the share
of words placed (score {MIN_SCORE:g} or better). The stamps were set by people or by other tools, so a distance holds
their error as well as this one's. {len(tracks)} tracks, {len(failed)} of them not aligned.

## Free: the text alone, the stamps not used

The tool's own accuracy: nothing here follows the stamps.

{head}
{chr(10).join(table["free"] + [_table_row("**all**", "", *total["free"])])}

## Held: each line kept within {HOLD_S:g} s of its own stamps

What `align.py` gives for a stamped text. A first word cannot fall more than about {HOLD_S:g} s before its
stamp here, so the distances are smaller by construction; the share of words placed is what to compare.

{head}
{chr(10).join(table["held"] + [_table_row("**all**", "", *total["held"])])}
"""
    if failed:
        text += "\n## Not aligned\n\n" + "\n".join(failed) + "\n"
    _write(report, text)
    print(f"align: the report is {report}", file=sys.stderr, flush=True)
    return len(failed)


def read_list(path: str) -> list[dict]:
    with open(path, encoding="utf-8") as f:
        rows = [json.loads(x) for x in f if x.strip()]
    for i, r in enumerate(rows, 1):
        if not (isinstance(r, dict) and isinstance(r.get("audio"), str) and isinstance(r.get("lyrics"), str)):
            raise ValueError(f"entry {i} is not {{\"audio\": path, \"lyrics\": text}}")
    if not rows:
        raise ValueError("the list is empty")
    return rows


# --------------------------------------------------------------------- main

def _write(path: str, text: str) -> None:
    tmp = path + ".part"
    with open(tmp, "w", encoding="utf-8") as f:
        f.write(text)
    os.replace(tmp, path)


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(
        prog="align",
        description="Find when each word of a song's lyric is sung (MUSIC.md §14 D). "
                    "The result is JSON on stdout unless -o is given.")
    ap.add_argument("audio", nargs="?", help="path to the audio file")
    ap.add_argument("lyrics", nargs="?", help="path to its lyric text, LRC or plain (UTF-8)")
    ap.add_argument("-o", "--out", default=None, help="write the JSON here instead of stdout")
    ap.add_argument("--trial", metavar="LIST", default=None,
                    help='one JSON object a line, {"audio": path, "lyrics": text}; needs --report')
    ap.add_argument("--report", metavar="FILE", default=None,
                    help="where the trial's report goes")
    args = ap.parse_args(argv)

    one = args.audio is not None and args.lyrics is not None and args.report is None
    if (args.trial is not None and (args.report is None or args.audio or args.out)) \
            or (args.trial is None and not one):
        ap.error("give AUDIO LYRICS [-o OUT], or --trial LIST --report FILE")      # exits 2
    for path in ([args.trial] if args.trial else [args.audio, args.lyrics]):
        if not os.path.isfile(path):
            print(f"align: no such file: {path}", file=sys.stderr, flush=True)
            return 2

    try:
        # The libraries print on stdout; only the JSON may go there.
        with contextlib.redirect_stdout(sys.stderr):
            if args.trial:
                return 1 if trial(read_list(args.trial), args.report) else 0
            with open(args.lyrics, encoding="utf-8") as f:
                result = align(args.audio, f.read())
    except Exception as e:  # noqa: BLE001 — loud, with the reason, then non-zero
        print(f"align: FAILED on {args.trial or args.audio}: {type(e).__name__}: {e}",
              file=sys.stderr, flush=True)
        return 1
    text = json.dumps(result, ensure_ascii=False) + "\n"
    if args.out:
        _write(args.out, text)
    else:
        sys.stdout.write(text)
    return 0


if __name__ == "__main__":
    sys.exit(main())
