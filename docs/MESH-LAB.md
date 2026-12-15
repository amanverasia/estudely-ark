# Mesh lab: can two nearby groups exchange a useful hint?

**Android 3.0 decision (15 Dec 2026): go for the offline experiment; no-go for shipping
discovery, relaying or a radio transport.** A book reference fits in 49 application bytes.
Even with contacts already established, only 7,214 of 10,000 simulated three-hop references
arrived on time at 10% independent loss per hop. The lab establishes neither private messaging
nor dependable delivery. Use [local sharing](PHONE-TO-PHONE.md) or a drive for library files.

## Reproduce

From the repository root, using only the Python standard library:

```sh
python3 -I -B scripts/mesh_lab.py --seed 199 --trials 10000
python3 -I -B -m unittest discover -s scripts/ci -p 'test_mesh_lab.py' -v
```

[The script](../scripts/mesh_lab.py) reads one row from the checked-in
[manifest fixture](../android/app/src/test/resources/MANIFEST.tsv) and uses synthetic encounters
in memory. No pack, radio, network traffic, device access, app permissions, cloud service or new
hardware. Incremental lab spend: ₹0. The CLI is the entire integration surface. Results below
are from Python 3.15.2. The [eight tests](../scripts/ci/test_mesh_lab.py) also run under the
existing pack-test discovery command.

## What could people actually do?

| Situation | Smallest useful exchange | What a recipient still needs |
|---|---|---|
| A tutor and a class have different copies of the library | Point to *Elementary Algebra 2e*, PDF page 12 | The exact verified file. An older edition or missing book means “not available here”; never substitute by title or start a download. |
| A library opens a supervised study room during a connectivity outage | A volunteer offers study space to a group already familiar with the venue | Ask the organiser in person. The code promises no seat, opening hours or directions. |
| A community hall has a shared charging table | Someone asks whether charging is available; a volunteer could offer it separately | Reconfirm availability locally. No personal address, individual distress signal, live queue, or claim that anyone received the request. |

These are short, non-urgent exchanges between people with shared context. A request and reply
would each have to arrive. A lost message, an unavailable relay and “no resources nearby” must
never be presented as equivalent. No emergency dispatch, medical advice, open chat or file relay.

## Measured locally: encoded bytes

The script measures `len()` of the actual big-endian encodings, before any transport, framing,
pairing or authentication. These are lab records, not an interoperable protocol.

| Fixture | Fields | Bytes |
|---|---|---:|
| Discovery only | Version (1), encounter nonce (8) | 9 |
| Book reference | Header (15), full SHA-256 (32), one-based page or zero for the whole book (2) | 49 |
| Need charging / offer study space | Header (15), one enumerated resource code (1) | 16 each |

The note header contains version (1), kind (1), message nonce (8), deadline in virtual ms (4)
and remaining hops (1). The decoder caps a note at 64 bytes and rejects unknown kinds, invalid
lengths, invalid budgets and unknown resource codes. The PDF digest comes from the v1 fixture;
page 12 is synthetic. No PDF is opened or verified here. A real reader would need a matching
file verified against the pinned signed manifest, page validation and an explicit tap to open.
The digest identifies content; it does not authenticate a sender or a resource claim.

## Simulated: discovery, delivery and delay

Each case starts a fresh random stream with seed 199 and runs 10,000 independent encounters.
The clock is virtual. Discovery assumes a nearby willing advertiser, one beacon every 2,000 ms,
a uniformly random initial phase and 10% independent loss. With scanning off there were **0**
sightings; a 500 ms window saw **2,247**, a 3,000 ms window **9,452**. Advertising off produces
no beacon. Discovery is one hop only and grants no consent to exchange or forward a note.

The next experiment **starts after** discovery and consent. Its times exclude waiting to meet,
scan, pair or approve. Every enabled directed link tries once, with independent loss and a
uniform integer delay of 1,000–1,999 ms on success (slow case: 1,500–2,499 ms). The first
arrival wins. A node discards repeats of the same nonce, including loops. Each relay consumes
one of the three allowed hops; the original deadline never moves. At or after 6,000 ms the
note expires. No retries, acknowledgement, persistent queue or automatic route finding.

| Reference path | Loss/hop | Delivered / 10,000 | Link attempts | Duplicates dropped | p50 / p95 ms, delivered only |
|---|---:|---:|---:|---:|---:|
| Direct | 10% | 8,974 | 10,000 | 0 | 1,494 / 1,957 |
| One relay | 10% | 8,069 | 19,000 | 0 | 2,997 / 3,687 |
| Two relays in series | 10% | 7,214 | 27,031 | 0 | 4,500 / 5,346 |
| Two in series, heavy loss | 30% | 3,444 | 21,934 | 0 | 4,487 / 5,323 |
| Two in series, slow | 10% | 3,602 | 27,031 | 0 | 5,644 / 5,969 |
| Two parallel one-relay paths | 10% | 9,628 | 37,921 | 6,435 | 2,836 / 3,511 |
| Only relay opted out | 10% | 0 | 0 | 0 | — |

For a three-hop chain without expiry losses, the analytic check is `0.9³ = 72.9%`. Two
independent two-hop paths give `1 − (1 − 0.9²)² = 96.39%`, but used almost twice the attempts
of one two-hop path here. Real neighbours can fail together. Parallel sends here do not compete
for airtime. Congestion, interference, clock skew, discovery failures, mobility and Android
suspension could all worsen the outcome. These numbers are not device or field measurements.

## Separate planning estimates — not inputs to the simulation

- **Airtime:** using the [scope's rough 1,000 bit/s](SCOPE.md#mesh-and-radio-research), assume 32
  added bytes per attempt and a planning allowance of 36 transmit seconds/hour per sender.
  `(49 + 32) × 8 / 1000` gives 648 ms for a reference, at most 55 attempts/hour; a resource
  note gives 384 ms and 93 attempts/hour. This ideal arithmetic excludes contention, listening
  and retries. Neither the overhead nor the allowance is a radio specification or regulatory rule.
- **Power:** assuming an extra 100–500 mW for a 120 s foreground session gives **3.33–16.67 mWh**
  (`mW × seconds / 3600`). Continuous operation at those assumptions would cost 2.4–12 Wh/day.
  No phone current, display cost or external radio battery was measured.
- **Range:** for a hypothetical 60 m courtyard, 10 m per contact requires at least six hops
  even with perfectly spaced volunteers (over budget); 30 m requires at least two. These are
  sensitivity examples, not BLE or LoRa range claims. Walls or an absent volunteer can break both.

## Android constraints and privacy

- **BLE:** a legacy 31-byte advertisement with assumed 3-byte flags and 18-byte service-data
  overhead for a 128-bit UUID leaves 10 bytes. Only the 9-byte presence hint fits. Advertising
  support varies; a connected exchange would have its own setup and size constraints. Android
  8–11 scanning can require location permission and enabled location services; Android 12+
  separates Nearby devices scan, advertise and connect permissions. A `neverForLocation`
  assertion must be truthful and can filter results. No permission is requested by this lab.
- **Wi-Fi:** same-LAN discovery and explicitly paired sharing are the practical baseline. Client
  isolation and blocked multicast can hide peers. Wi-Fi Aware (API 26+) is optional; Aware
  and Wi-Fi Direct availability, location requirements on older versions and Nearby Wi-Fi
  permissions on Android 13+ depend on the operation. Neither implies multi-hop forwarding.
- **External radio:** Meshtastic/LoRa needs compatible hardware. Reticulum/LXMF or NomadNet
  would add their own framing, identity and transport costs. No hardware purchase, dependency,
  compatibility, permitted frequency, duty cycle or operating range was established.
- **Consent:** the model defaults to silent discovery and no sender, reader or relay. A future
  design should require distinct, visible, time-limited choices for each role. Stop, screen
  exit, permission denial/revocation, Bluetooth off or process death must end participation
  and clear transient state. Never rely on background scans, wakeups or continuous forwarding.
- **Exposure:** even an opaque beacon reveals Ark presence. The lab uses fixed example nonces;
  real sessions would need fresh, rotating, unlinkable values. A public hash can reveal a title
  by comparison, and timing, radio identifiers and resource codes can expose interests. Never
  broadcast the catalogue, reading history, notes, names, location, pairing codes or addresses.
  Relays here can read, forge or replay records. The in-memory duplicate filter lasts one
  exchange; it provides no identity, encryption or protection across restarts.

**Revisit only after** a consent and abuse review, authenticated private exchange design,
bounded replay/rate controls and separate approved device trials. Measure discovery-to-delivery
including missed contacts, failures under lock/Doze and crowded or partitioned rooms, battery
against an idle baseline, and Stop/revocation on old and current Android devices. Until then,
keep community notices untrusted and experimental and keep large transfers on verified local
sharing or physical media.
