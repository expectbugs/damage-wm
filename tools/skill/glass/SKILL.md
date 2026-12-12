---
name: glass
description: Show Adam a short card (a deck) on his G2 glasses, or ask him a question there and read his answer back, through the `damage-show` command on his PC. Use when he is away from the terminal and on the glasses, when he asks to see something on glass, or when a result, comparison or decision is best put in front of him there.
---

# Showing Adam something on his glasses

Context for the reader: Damage is Adam's own window manager for his own Even Realities G2 glasses, phone and PC.
`damage-show` (the repository's `tools/damage-show`) hands a deck to the Damage service running on this PC; the
service records it and his phone draws it on the glasses. Everything stays on his own machines.

## When
- A result, a comparison or a short summary he would want to glance at while away from the desk: `damage-show deck`.
- A question with options, when he is on the glasses rather than at the terminal: `damage-show ask` instead of the
  terminal prompt. He answers on the glasses; you read the answer back as JSON.
- Not for long documents, logs or anything that needs a keyboard to read.

## The deck (`deck.v1`, JSON)
```json
{"id": "build-0912", "thread": "builds", "title": "Build 87 · green",
 "blocks": [{"t": "markdown", "md": "## Tests\n2,310 passed, 0 failed\n\nThe gate ran in 41 min."},
            {"t": "kv", "rows": [["Core", "2,296"], ["Desktop", "14"]]}],
 "rows": [{"t": "radio", "id": "ship", "label": "Stage it"}, {"t": "radio", "id": "wait", "label": "Wait"}]}
```
- `id`: 1–64 letters, digits, `-` or `_`. It names the deck for good: the same deck sent again with the same id is
  the same deck (never shown twice); a DIFFERENT deck needs a NEW id (the same id with other content is refused).
- `thread` (optional, default the id): a new deck on a thread replaces the one shown there.
- `title`: one short line. `blocks`: what he reads. `rows`: present makes it an ask.
- What the glasses draw: a deck arrives as a notice — its title and its first heading or paragraph. His tap on it opens
  the card, the whole deck, and ends the deck `OPENED` (his tap opened it on the glasses; it is not an answer). An ask's notice carries its
  choices (and its text row) and he answers there; where the ask has blocks, its first row opens the card over it.
- Blocks the glasses draw: `markdown` with headings, paragraphs, `---` rules, bullets and numbered lists (nested lists
  step in), `>` quotes, code (fenced: drawn in the mono face and wrapped at the card's width, so keep code lines
  short) and tables (each row drawn as a small card, every cell beside its column's name where both fit on the line,
  under it where not — keep a table to a few columns); bold and links show as plain text. And `kv` (`rows: [[name, value], …]`, a figure beside its name).
- `chart`: `{"t": "chart", "kind": "bars", "unit": "min", "rows": [["core", 41.5], ["phone", 3.8]]}` — `kind` is `bars`
  (a bar a line: its label, the bar from zero, its value), `line` (the values in order as a plot, the highest and lowest
  above and below it, the first and last beside their labels; two rows at least) or `gauge` (one row on its scale: add
  `"min"` and `"max"`). `unit` (optional) follows every value. Each number is drawn with your own digits (`2.50` stays
  `2.50`), never rounded: write the figure you read. Refused (exit 2) in words: a value that is not a JSON number, no rows,
  more than 304 rows, a line of one value, a gauge without `min` and `max` or with its value outside them. Its cost
  (measured on the simulator): a card opens with about 0.8 KB for 8 bars, 1.5 KB for a 24-value line, 0.4 KB for a gauge.
- `image`: `{"t": "image", "path": "/home/user/shot.png"}` — a picture file on the PC, named by its absolute path (PNG,
  JPEG, GIF or BMP, at most 32 MiB). The PC reads it once when you send the deck and keeps it for the card fitted inside
  304 x 192 px (never enlarged) in 16 grays; a mostly white picture (a page, a diagram; a transparent ground counts as
  white) is drawn light on dark. At most 3
  in a deck. The card opens on its words at once, the picture's place held at its height, and the picture follows a line
  at a time (measured on the simulator, a made-up 304 x 144 picture: the card's first flush 0.5 KB, then 6 flushes of about
  0.5 KB; a photograph's flushes are larger). Refused (exit 2) in words: not a file, a file the PC's service may not
  read, over 32 MiB, not a picture the PC reads, a fourth picture; a refused deck keeps none of its pictures. The file is
  read once: a deck sent again under its id keeps the picture it was first sent with.
- Bounds: the deck as sent at most 64 KiB, and the notice's words (the title with the first heading or paragraph) at
  most 600 characters — over either it is refused (exit 2) with the limit and the size; put a short heading first.
- Rows: `{"t": "radio", "id", "label"}` (pick one) or `{"t": "check", "id", "label"}` (pick several, then Done); at
  most one `{"t": "text", "id", "label"}` (he types an answer); `{"t": "done"}` last, optional (Done is always there).
- Any other field is refused, never ignored (there is no width or notify field).

## The display
About 54 characters of text a line in a card at his default width (480 px; his `Popover width` row in Settings → Claude
sets 248 to 608), and about 45 of code (both modeled from the box's width and the faces, not measured on the glasses); text wraps and scrolls, nothing is cut. 16 grays, no colour. Keep it to what he needs at a glance: a title, a few lines, a few figures. Every character must be one each of the
glasses' fonts draws (he can change the font later; the deck is kept): a deck holding one a font lacks is refused with
the characters and the fonts named (exit 2) — no emoji; replace what it names and send again. Never invent a number: every figure comes from something you read or ran.

## The command
```
damage-show deck FILE|-              # push; prints the id and what the PC knows
damage-show ask FILE|- [--for S]     # push and wait for his answer; prints it as JSON
damage-show --wait ID [--for S]      # wait again for an ask whose wait ended
damage-show --result ID              # the stored answer, at any later time (no service needed)
damage-show list                     # the decks the PC holds, each with its ending (`standing`: none yet)
```
A wait has no limit of its own. Give it yours with `--for SECONDS`, shorter than the time your own command may run;
when it runs out (exit 3) the ask still stands on the PC: carry on and come back with `--wait ID`, or read a stored
answer later with `--result ID`. Nothing withdraws an ask on a clock, and his answer is kept on the PC whether or not
anything waits for it. An ask sent again with the same id is not shown twice: it answers with its ending.

The answer (stdout, one JSON object): `{"id", "state", "answer": {"choices": [ids], "text"?}, "labels": [..], "by",
"at"}`. `state` is `ANSWERED`, or how it ended without an answer: `DISMISSED` (he dismissed it), `WITHDRAWN`, or
`SUPERSEDED` (a newer deck on its thread replaced it, named in `supersededBy`). A deck with no rows ends `OPENED` when he
opens its card, or `DISMISSED`.

## Exit codes mean what they say
- **0** recorded on the PC and the phone is connected; or (ask, `--wait`, `--result`) the ask has ended — read `state`.
- **3** recorded, not visible now: the phone is not in reach (it arrives when the phone is back) or Quiet hours hold
  it until their end; or a deck sent while his `Notify · deck` is off (accepted, not shown — kept in Files' `Claude`
  location); or a wait ran out with no ending yet.
- **2** refused: the reason is on stderr (the form, a block kind, a character, a bound, an id that holds another
  deck, an id the PC does not hold). Rewrite and send again.
- **1** transport: the service is not running or the connection ended (stderr says whether to send again or
  `--wait`). Sending the same deck again is always safe.

None of these means he has seen it. Say what the code says: "recorded; the phone is connected", never "he saw it".
