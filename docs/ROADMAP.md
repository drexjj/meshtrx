# MeshTRX — where the project is heading

> Updated: 2026-09-10

This file answers three questions: what already works, what we're doing next and what
we deliberately gave up on. The last one matters most — without it, discarded
ideas come back every six months.

---

## Where we are now

| Part | State |
|-------|-----------|
| Firmware | works on Heltec V3 and V4 (both revisions, 4.2 and 4.3) |
| Android | 4.4.5, firmware 4.4.7, being tested by outside people on V3 and both V4s |
| Desktop client | Linux — working; Windows and macOS — from source only |
| Repeater | text and beacons go through reliably, voice — about half |
| Test bench | 62 of 62 checks on a pair of devices |
| Feedback | a Telegram group, questions reach the bot with the `/ask` command; Telegram is blocked from the server, the bridge goes through a proxy (paid until 02.12.2026) |

The main thing in recent months is two findings, both of which came from complaints by real people, not
from our own measurements.

The first: the cause of "the phone doesn't see the node" — the device went on the air without a name,
because the name didn't fit in the main advertising packet next to the 128-bit
service UUID. The name moved to the scan response, and the problem disappeared for
everyone who updated both sides.

The second, in 4.4.7: on the Heltec V4 revision 4.3, transmission bypassed the amplifier. The line
that switches the amplifier to transmit was never raised — in the code it was
called the "receive mode". Measured on a pair of boards: it was −78 dBm, it became −20.
Fifty-eight decibels. Owners of this revision had believed that's just how the radio
is, and had been measuring the range of a transmitter that was effectively off.

---

## Near term: weeks

- **Redundancy for voice, so as not to depend on the return channel.** The idea
  came from the group, from a person who was measuring range: "there are many packets,
  lose one — lose everything".

  We do have resending of lost pieces, and it works: the receiver replies with a list of
  missing numbers, and the sender sends only those — on the bench this assembles
  a voice message even with half the packets thrown away. But at the edge of range the
  mechanism runs into a loop: the list of missing pieces has to make it back, and
  the return channel there is just as weak. The worse the link, the smaller the chance that
  the resend request arrives at all.

  LoRa's own error-correcting coding (ours is 4/7) fixes bits inside a
  packet, but does not restore a packet lost entirely. So a redundant code on top is
  needed: a couple of computed pieces are added to every ten pieces, and any
  lost one is restored from them — silently, without a single request back.
  The cost is about twenty percent of airtime; the gain is resilience where there is
  effectively no feedback. For voice, which gives up first, this
  looks more appropriate than increasing the number of retries.

- **Long-range mode for text.** The same person noticed that Meshtastic on the same
  hardware reaches noticeably farther with text. The reason is known and lies in the radio
  settings: we use a fast profile (SF7), because otherwise live voice won't fit
  in the throughput, while theirs defaults to a slow long-range one
  (SF11) — roughly an order of magnitude more link budget at the cost of a speed
  at which voice is impossible in principle. In other words, we traded range for
  the ability to talk.

  Hence the task: a separate mode where voice is turned off and the radio profile
  becomes slow. Text, beacons and coordinates in it should reach several times
  farther. The main difficulty is not the switching itself, but that the whole group
  must be in the same mode: a device can't listen to another profile, and
  a node forgotten in fast mode will simply disappear from the network.

- **Air encryption.** Packets go in the clear — voice, messages and
  files alike; the Bluetooth link between the phone and the radio isn't encrypted either; the PIN there
  protects against an accidental stranger's connection, not against eavesdropping. This was
  a deliberate ordering, not a forgotten task: first we had to understand
  whether live voice gets through LoRa over a reasonable distance and whether anyone
  besides us needs it. There was no point encrypting a link that didn't exist. The condition
  has been met — the link works, outside people run it in the field — so
  the task is back in the queue. Minimal working option: a shared key per channel.
  It covers accidental eavesdropping by a neighbor with the same radio and doesn't cover
  targeted eavesdropping; this must be said plainly so no one relies on it
  as real protection.
- **Packaging the desktop client.** Right now it's installed from source, and that
  cuts off almost everyone who needs it. We need builds for Windows and macOS with
  Codec2 inside, so nobody has to hunt for a system library.
- **Voice through the repeater.** About half the packets get through: the repeater
  repeats them immediately, landing on the tail of someone else's transmission. Fixed by shifting
  the repeat and a queue on the repeater side.

## Medium term: months

- **Power.** The controller holds 240 MHz and draws about 45 mA at rest — that's
  the main consumer. Light sleep isn't available yet (see below), so the
  nearest sensible step is lowering the frequency when idle and polling the
  radio less often.
- **Routing beyond one hop.** Right now the repeater repeats everything it
  hears, and the network doesn't live beyond the second hop. We need a hop counter
  and suppression of repeats by neighbors.
- **iOS client.** The most requested after Windows. The BLE protocol is already described in
  one place in three languages, so only the interface will need rewriting.

## Zones and a backbone between repeaters

The idea came from the group together with a plan: one repeater at home on a homemade
antenna, a second on a high-rise in the city center, three kilometers of line
of sight between them. Each one's nodes work with "their own" repeater, and the repeaters
talk to each other. Three or four such points already cover a decent
area.

The scheme is well known — zones plus a backbone — and we already have part of the foundation: the hop
counter keeps a packet from wandering forever, and repeat protection keeps it from
multiplying.

What's missing and where the pitfalls are:

- **There is no notion of "ours".** A repeater repeats everything it hears. Two
  repeaters, hearing each other, will start passing others' packets around in a circle and
  eating up the air — in a half-duplex channel that's expensive. We need a group marker in
  the packet and a rule "repeat only our own".
- **The backbone is a separate matter.** It makes sense to separate the exchange between repeaters
  from local traffic: a different channel, a different tag or a different time.
  Otherwise a backbone packet is indistinguishable from a regular one and falls under the same repeat
  rule.
- **Keys aren't needed at the first step.** In Meshtastic keys solve two
  problems at once — encryption and "friend or foe". For zones a group
  identifier is enough; a signature will be needed only if someone starts deliberately
  impersonating a foreign node. This sits next to the air encryption task.

What it'll be tested on: a person from the group is waiting for antennas and plans to
put a point on the tenth floor of a high-rise three kilometers away. If line
of sight confirms the calculation, it'll become clear that we're limited not by radio
range but by urban buildings — and then zones matter more than the long-range mode.

---

## Further out: directions, not tasks

- Group calls with participant confirmation.
- A quick "hear — don't hear" link check without going to voice.
- Over-the-air firmware update from the phone: right now updating requires a cable, and that's
  the main reason people stay on old versions.

---

## What we gave up on and why

**LoRa duplex and simultaneous operation on different channels.** Impossible on this
hardware: the device has one SX1262 with one frequency synthesizer — it either
receives or transmits, and always on a single frequency. Two-way simultaneous communication
is possible only with a second radio module, i.e. a different board. This isn't "not done
yet", it's a physical limitation, and there's no need to return to it.

**Light sleep.** `esp_pm_configure` returns error 0x106 on the current platform
build. This task has a long history of rollbacks, so it's postponed until
pioarduino is updated rather than being rewritten as a workaround.

**SOS mode.** Removed from the app and the firmware. A separate alarm button
next to the normal transmit button got pressed by accident, and in a network where everyone already hears
each other, a separate alarm channel isn't needed — it's enough to say
it by voice. The call type code stays in the protocol table for devices with
old firmware, but new ones don't send it.

**Speech longer than 10 seconds.** The limit is intentional: the channel is half-duplex,
and one long transmission jams everyone else. The limit is duplicated in the
firmware so that a hung phone doesn't hold the air.

---

## What to check before growing

- **Airtime regulations.** In the 863–870 MHz band there are limits on the
  share of occupied time, and they differ by sub-band. Ten-second
  transmissions don't fit everywhere. Before any public deployment
  you need to check the rules of the specific country — right now this is an unaccounted risk, not
  a settled question.
- **Range.** The first real measurements appeared on 09.09.2026: they were made by a person from
  the group with three devices, one of them as a repeater. In a city with dense
  buildings, voice stops getting through at about 960 meters, text reaches
  almost 2 km. In open country voice holds steady up to 2 km, beyond that only
  text. These are the first honest numbers in the whole project — before them, talk about
  repeaters was based on gut feeling.

  Voice gives up before text not by chance and not because of a defect: text is one
  short packet, while a voice message is cut into a dozen or more, and losing one
  is enough for the phrase not to assemble; in addition, a file needs a return channel for
  acknowledgements.
- **Battery life.** Measurements were made before the V4 with the amplifier appeared,
  which draws noticeably more when transmitting.

---

## How tasks get here

From the Telegram group: a complaint or question from a person with a device in hand
weighs more than an idea out of one's head. Questions the bot couldn't answer from the
documentation pile up in a queue — and they're the best list of what the
documentation is missing.
