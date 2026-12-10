# boids

**Three simple rules per bird. Nobody programs the flock.**

<p align="center">
  <a href="https://dufner.dev/boids/"><img src="docs/media/flock.gif" alt="Hundreds of boids flocking across a dark screen, coloured by how crowded each bird feels" width="600"></a>
</p>

<p align="center">
  <b><a href="https://dufner.dev/boids/">🐦 Fly it now at dufner.dev/boids</a></b><br>
  <sub>Nothing to install, no account, works on phones. Add it to your home screen and it flies offline too.</sub>
</p>

Each bird looks only at its nearest neighbours and follows three rules:
**separation** (don't crowd), **alignment** (head where they're heading) and
**cohesion** (stay with the group). Drag the sliders and watch a swarm become a
school, a murmuration, a crystal. Colour shows how crowded each bird feels,
from lonely blue to packed orange.

## A tribute, not an invention

The name is lowercase on purpose. **boids** is
[Craig Reynolds'](https://www.red3d.com/cwr/) word and his idea: in 1986 he
showed that believable flocking needs no leader and no plan, just a few local
rules per bird, and published it as
["Flocks, Herds, and Schools: A Distributed Behavioral Model"](https://www.red3d.com/cwr/papers/1987/boids.html)
(SIGGRAPH '87). Nearly every flock you have seen in a film or a game since
descends from that paper. This project is one more love letter to it.

It also stands on the shoulders of Ichiro Aoki's fish schools (1982), Vicsek's
self-propelled particles (1995), Couzin's zones and order parameters (2002) and
the STARFLAG starling studies (2008). The
[history and provenance](docs/boids-history-and-provenance.md) doc traces every
control to its source, and says plainly which ones are ours.

## Install it

boids is a Progressive Web App. Open [dufner.dev/boids](https://dufner.dev/boids/)
and choose **Install** (Chrome, Edge) or **Share → Add to Home Screen**
(Safari). It launches full screen and keeps working with no connection.

Also flying at [ohthedufner.github.io/boids](https://ohthedufner.github.io/boids/).

## The lab

Behind the friendly face is a full scientific instrument at
[`/lab`](https://dufner.dev/boids/lab/): a flock you can pause, rewind,
branch and measure, driven from a separate control page.

| Screen | Page | What it becomes |
|---|---|---|
| 📺 TV / big display | `lab/model.html` | The flock and nothing else; boots paused and waits for a controller (`?autorun` for ambient mode) |
| 🎛️ Tablet | `lab/tablet.html` | The full instrument: sliders with numeric entry, clock, capture, setup, lessons, ensembles |
| 📱 Phone | `lab/remote.html` | A pocket remote: presets, sliders, clock |
| 💻 Anything | `lab/toy.html` | Release one, the whole thing in one file |
| 👀 Anyone else's phone | any client + `?observe` | Read-only: follow the driver's moves live |

Open the model in one tab and the tablet in another and they find each other
(same browser, no server). To cross devices, run the relay on any computer
with [Node.js](https://nodejs.org) (nothing to `npm install`):

    node relay.js

It serves everything to your network and prints the addresses. Put
`lab/model.html?room` on the TV; while the flock is paused a **QR code** sits
in the corner, and scanning it with a phone or tablet hands you the controls.

![The model paused mid-flight, QR pairing code in the corner](docs/media/pairing.png)

### On Google TV

`tv_app/` builds two native Google TV apps that carry the relay inside them,
so the TV serves the remote to your phone by itself and the TV remote drives a
pop-up panel. Tested on Google TV Streamer, Chromecast with Google TV 4K and a
Hisense Google TV. See [`tv_app/README.md`](tv_app/README.md).

### Things to try in the lab

- **Ride the presets.** Flock, Swarm, School, Gnats, Crystal — each is a
  different personality from the same three rules.
- **Pause is a time machine.** The buffer is always recording, so pausing lets
  you scrub back through the recent past, then resume — or **branch** from any
  captured frame and try a different future.
- **Break one rule at a time.** Zero out cohesion, then alignment, then
  separation, and watch which ingredient each one was.
- **Achieve a doughnut.** Tune until the flock mills in a ring — the rotation
  readout tells you objectively when you've done it.
- **Export the run.** A whole experiment — start state, every change, every
  branch — saves as one small file that replays **bit-identically** anywhere.

<table>
<tr>
<td width="62%"><img src="docs/media/tablet.png" alt="The tablet instrument: live sliders, clock, capture and scrub, setup form, lesson panel"></td>
<td width="38%"><img src="docs/media/phone.png" alt="The phone remote: presets, live sliders, clock"></td>
</tr>
<tr>
<td align="center"><code>lab/tablet.html</code> — the control room</td>
<td align="center"><code>lab/remote.html</code> — the pocket remote</td>
</tr>
</table>

### For the classroom and the curious

Underneath the fun is a deliberately serious design: the model has **no control
panel at all** and is driven entirely through a small published API
(`docs/instrument-protocol.md`). That buys properties a demo can't offer:

- **Determinism you can bank on.** Setup (seed, flock size, aspect) is the only
  reproducible moment; the same numbers grow the same flock, bit for bit, on
  every machine. Run files re-grow entire experiments exactly.
- **Order parameters, not vibes.** Live polarization and rotation readouts —
  the two numbers Couzin (2002) uses to separate swarm, torus, and polarized
  phases — make challenges objectively checkable (`rot > 0.7` sustained is a
  doughnut, no arguing).
- **The butterfly effect, measured.** Branch from a captured frame, nudge one
  parameter, and the divergence curve plots the mean distance between the two
  timelines' corresponding birds. An unchanged branch reads exactly zero — the
  instrument proves its own honesty.

  <img src="docs/media/divergence.png" alt="Divergence panel: the curve rising as a nudged branch departs from the timeline it abandoned" width="560">

- **Ensembles.** The same setup across many seeds, order parameters tabulated —
  the difference between an anecdote and a distribution.
- **Lessons and observers.** Build an ordered list of starts with talking
  points, advance it from the tablet, and let a roomful of phones follow along
  read-only (`?observe`).
- **Sourced provenance.** The history docs trace every knob to Reynolds, Aoki,
  Vicsek, Couzin, or STARFLAG — and say plainly which knobs have no ancestor.

Clients build their interfaces from the model's published `spec`, so the
protocol is also an invitation: anything that can open a WebSocket can drive
the flock. The tests drive it with no browser at all.

### The original toy

`lab/toy.html` is where it started: one file, one flock, seven sliders, five
presets, a spatial-hash toggle with a live cost counter, and a permalink that
encodes the whole state. It's kept as a conscious fork of the model — frozen,
simple, and ideal for tinkering.

Colours live in one clearly-marked block near the top of its script
(`---- colour ----`):

- **`STOPS`** — the ramp from *alone* to *crowded*, currently blue `#3D63D8` →
  teal `#2FB6A8` → yellow `#EFC94C` → hot orange `#FF5C38`. Edit freely; any
  number of stops works, and the panel's legend strip repaints itself from your
  edits.
- **`CROWD`** — the neighbour count where the ramp saturates. Set to **7**,
  which is a citation, not a taste: real starlings attend to their 6–7 nearest
  neighbours (Ballerini et al., PNAS 2008 — the STARFLAG project). A fully hot
  bird is seeing a real starling's neighbourhood.

## Running it locally

Everything is plain HTML with zero dependencies and no build step. Double-click
`index.html`, or serve the folder (`node relay.js`, or
`python -m http.server`) to get the service worker and the lab's cross-device
pairing.

## Tests

    node test/protocol-test.js     # 40 checks: contract, determinism, capture, run files, divergence
    node test/ws-test.js           # 12 checks: real relay, real WebSockets, room isolation
    node test/tv-relay-test.js     # the TV apps' embedded Java relay passes the same suite (needs a JDK)
    cd test && npm install && node qr-test.js    # QR decode round-trip (skips without jsqr)

See `test/README.md` for what each covers and hard-won notes for future test
authors.

## Reading

- `docs/driving-the-instrument.md` — **start here to use the tablet**: the
  field guide for whoever is holding it, including living-room setup and five
  things to try tonight.
- `docs/instrument-protocol.md` — the contract between every page; build your
  own client from this.
- `docs/instrumenting-the-flock.md` — why the model publishes an API instead of
  owning a control panel.
- `docs/boids-panel-stories.md` — the museum-placard prose for every control.
- `docs/boids-history-and-provenance.md` — the sourced history of every knob.
- [Reynolds' boids page](https://www.red3d.com/cwr/boids/) ·
  [the 1987 paper](https://www.cs.toronto.edu/~dt/siggraph97-course/cwr87/)

---

MIT licensed. boids the idea belongs to Craig Reynolds; this code is Eric
Johnson's, made with gratitude.
