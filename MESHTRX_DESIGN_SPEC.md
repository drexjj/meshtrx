# MeshTRX — UI/UX Design Specification
> This document is intended for the Android app developer.
> Domain: meshtrx.com · Package: com.meshtrx.app

---

## 1. Overall concept

**Style:** Dark theme, military-tactical minimalism.
The app is used in the field — outdoors, with gloves on,
in bright sun or in the dark. Every element must be readable
at a glance and pressable with a thumb.

**Principles:**
- Flat design without shadows or gradients
- Color carries meaning, not decoration
- Minimum text — maximum icons and color states
- Large touch areas (at least 44dp)
- All interactive states are animated (120 ms transition)

---

## 2. Color palette

### Base background colors
```
bg-primary:    #141414   — main screen background
bg-surface:    #1a1a1a   — surfaces (header, cards)
bg-elevated:   #222222   — raised elements (inputs, tags)
bg-border:     #2a2a2a   — dividers
border-subtle: #333333   — element borders
border-muted:  #252525   — faint borders (history)
```

### Accent colors (semantics)
```
green-accent:  #4ade80   — voice / PTT active / private call / good signal
green-bg:      #1a3a1a   — background of green elements
green-border:  #2a5a2a   — border of green elements
green-dim:     #2d5a2d   — muted green (hints)

blue-accent:   #5ba3e8   — common channel / incoming / information
blue-bg:       #1e3a5f   — background of blue elements
blue-border:   #2a5a8f   — border of blue elements

red-accent:    #f87171   — SOS / danger / error
red-tx:        #ff6b6b   — active PTT transmission
red-bg:        #3a0e0e   — SOS button background
red-border:    #6b1a1a   — SOS button border
red-tx-bg:     #4a0a0a   — PTT background in TX mode
red-tx-border: #aa2a2a   — PTT border in TX mode

amber-accent:  #f59e0b   — medium signal (-60 to -90 dBm)
amber-bg:      #2a1f0a   — amber badge background
```

### Text
```
text-primary:   #e8e8e8  — main text
text-secondary: #cccccc  — secondary text
text-muted:     #888888  — hints, labels
text-dim:       #555555  — very muted (time, meta)
text-label:     #444444  — inactive navbar icons
```

### RSSI badge color (by signal level)
```
≥ -60 dBm  → green-accent  #4ade80  bg: green-bg   #1a3a1a   excellent
-60..-90   → amber-accent  #f59e0b  bg: amber-bg   #2a1f0a   normal
< -90 dBm  → red-accent    #f87171  bg: red-bg     #3a0e0e   weak
```

---

## 3. Typography

```
Font:        system (Roboto on Android)
Sizes:
  xs:   10px — hints inside buttons, navbar labels
  sm:   11px — meta information (time, dBm in history), section LABELs
  md:   12px — secondary text, badges, toggles
  base: 13px — main list text, buttons
  lg:   15px — PTT label, call sign on the button
  xl:   16px — call sign in the header

Weight:
  normal: 400 — all regular text
  medium: 500 — names, buttons, accents (not 600/700 — too bold)

Special cases:
  Section LABEL: 11px, uppercase, letter-spacing: 0.06em, color: text-dim
  Call sign in header: 16px, weight 500, letter-spacing: 0.5px
  PTT label: 15px, weight 500, letter-spacing: 1px
```

---

## 4. Components

### 4.1 Action button (ALL / CALL / SOS)
```
height:        44dp
border-radius: 10dp
border:        1px solid [border-color]
background:    [background-color]
font-size:     13sp
font-weight:   500
padding:       10dp 6dp
cursor:        pointer

Variants:
  Blue   bg:#1e3a5f  border:#2a5a8f  text:#5ba3e8   → ALL
  Green  bg:#1e3a1e  border:#2a5a2a  text:#4ade80   → CALL
  Red    bg:#3a0e0e  border:#6b1a1a  text:#f87171   → SOS

  SOS is separated from CALL by a thin 1px #2a2a2a divider (not a gap)
  SOS has a fixed width of 68dp, the others flex:1
```

### 4.2 PTT button (main)
```
shape:         circle, 180dp × 180dp
Outer ring:
  inset:       0
  border:      3px solid #2a2a2a
  border-radius: 50%
  background:  #1e1e1e

Inner button:
  inset:       6dp from the ring
  border:      2px solid [color by state]
  border-radius: 50%
  background:  [color by state]

PTT button states:
  IDLE (standby):
    background:   #1a3a1a
    border:       #2d5a2d
    ring-border:  #2a2a2a
    icon-color:   #4ade80
    label:        "TALK"     color:#4ade80
    sublabel:     "hold"     color:#2d5a2d

  TX (transmitting — button pressed):
    background:   #4a0a0a
    border:       #aa2a2a
    ring-border:  #6b1a1a
    icon-color:   #ff6b6b
    label:        "TRANSMIT" color:#ff6b6b
    sublabel:     "release"  color:#6b1a1a

  RX (receiving — someone is talking):
    background:   #0a2a4a
    border:       #2a6aaa
    ring-border:  #1a3a6b
    icon-color:   #5ba3e8
    label:        "RECEIVE"  color:#5ba3e8
    sublabel:     [speaker's call sign]  color:#1a3a6b

Transition animation: 120 ms transition on background, border-color, color
Icon: microphone SVG 32×32dp, fill/stroke changes together with the state
```

### 4.3 Call history row
```
padding:     9dp 12dp
gap:         10dp
border-bottom: 1px solid #222 (except the last one)

Left stripe (call type):
  width:  2dp
  height: 32dp
  border-radius: 1dp
  Private call → #4ade80
  All call     → #5ba3e8
  Group        → #f59e0b
  SOS          → #f87171

Main text:
  Name/call sign:  13sp, weight 500, #dddddd
  Meta line:       11sp, #555555
    Format: "HH:MM · [type] · " + RSSI badge

RSSI badge:
  font-size:     10sp
  padding:       1dp 5dp
  border-radius: 3dp
  Color by signal level (see section 2)

Call back button (right):
  size:          28×28dp
  border-radius: 50%
  background/border: by call type (green/blue)
  icon:          phone SVG 14×14dp
```

### 4.4 Channel selector row
```
background:    #222222
border:        1px solid #333333
border-radius: 8dp
padding:       7dp 10dp
font-size:     13sp
color:         #cccccc
Arrow ▼:       12sp, #666666
height:        36dp
```

### 4.5 PTT/VOX toggle
```
Container:
  background:    #222222
  border:        1px solid #333333
  border-radius: 8dp
  padding:       6dp 10dp

Track:
  width:  32dp, height: 17dp
  background: #333333
  border-radius: 9dp
  border: 1px solid #444444

Thumb:
  width: 13dp, height: 13dp
  border-radius: 50%
  background: #666666 (PTT) / #4ade80 (VOX active)
  position: left:2dp (PTT) / left:17dp (VOX)
  transition: left 150 ms

Labels: 12sp, #888888
```

### 4.6 "Listen to all / Mine only" radio buttons
```
Circle:     14×14dp, border-radius: 50%
Active:     border: 2px solid #4ade80, inner dot 6×6dp #4ade80
Inactive:   border: 2px solid #444444, no inner dot
Text:       12sp, active #aaaaaa, inactive #555555
```

### 4.7 Status line (below the PTT button)
```
font-size:  12sp, font-weight: 500, letter-spacing: 0.5px
padding:    4dp 12dp
border-radius: 5dp

States:
  Standby: "● standby"         color:#2d5a2d  background:transparent
  TX:      "● transmitting..." color:#ff6b6b  background:#2a0a0a
  RX:      "● receiving..."    color:#5ba3e8  background:#0a1a2a
```

---

## 5. Navigation (Bottom Navigation Bar)

```
background:    #111111
border-top:    1px solid #222222
padding:       10dp 0 14dp
layout:        4 icons, evenly spaced

Tabs:
  1. PTT      — microphone icon,  active: #4ade80
  2. Chat     — message icon,     badge: red circle with a number
  3. Files    — folder/table icon, badge on receipt
  4. Network  — person/group icon

Icons: SVG 20×20dp
Label:  10sp
Active tab:    icon + text color #4ade80
Inactive:      icon + text color #444444
```

---

## 6. Header

```
background:    #1a1a1a
border-bottom: 1px solid #2a2a2a
padding:       12dp 16dp

Left side:
  Call sign:  16sp, weight 500, letter-spacing 0.5px, #e8e8e8
              If not set in settings — show the device ID
  Device ID:  11sp, #555555, margin-top: 1dp (under the call sign)

Right side:
  "● Connected":   12sp, weight 500, #4ade80
  "● Connecting":  12sp, weight 500, #f59e0b (pulse animation)
  "● Disconnected": 12sp, weight 500, #555555
```

---

## 7. PTT screen — full layout

```
┌─────────────────────────────────────┐
│ HEADER                              │
│  Call sign / ID         ● Status    │
├─────────────────────────────────────┤
│ CONTROL STRIP                       │
│  [CH 60 — 917.125 MHz ▼] [PTT○VOX]  │
├─────────────────────────────────────┤
│                                     │
│          ╔═══════════╗              │
│          ║   TALK    ║  PTT button  │
│          ║ (circle)  ║  180×180dp   │
│          ╚═══════════╝              │
│                                     │
│    ● standby  ← status line         │
│                                     │
│  ○ Listen to all   ○ Mine only      │
│                                     │
│  [ALL]  [CALL]  | [  SOS  ]         │
│                                     │
│  RECENT                             │
│  ┌─────────────────────────────┐   │
│  │ ▌ TX-6770  17:01·Prv·-24dBm │   │
│  │ ▌ ALPHA-12 16:44·All·-67dBm │   │
│  └─────────────────────────────┘   │
│                                     │
├─────────────────────────────────────┤
│ NAVBAR: PTT  Chat  Files  Network   │
└─────────────────────────────────────┘

Spacing:
  Sides: 16dp
  Between sections: 16dp gap (flex column)
  Action buttons: gap 8dp
  The PTT button is centered horizontally
```

---

## 8. Whole-screen states

### 8.1 IDLE — standby
```
PTT button:     green (#1a3a1a)
Status:         "● standby" dark green
Screen bg:      #141414 (standard)
```

### 8.2 TX — we are transmitting
```
PTT button:     red (#4a0a0a), label "TRANSMIT"
Status:         "● transmitting..." red on a dark red background
PTT ring:       red border #6b1a1a
```

### 8.3 RX — someone is talking
```
PTT button:     blue (#0a2a4a), label "RECEIVE"
Status:         "● receiving..." blue + [speaker's call sign]
PTT ring:       blue border #1a3a6b
```

### 8.4 Incoming call
```
IncomingCallOverlay appears over the screen (a separate screen)
Vibration: long-short-long pattern
```

### 8.5 SOS active (we sent it)
```
Whole screen: background #1a0000
PTT button: pulsing red
Status: "!! SOS ACTIVE !!" blinking
```

---

## 9. Animations

```
All color transitions:   transition: 120 ms ease
PTT press/release:       120 ms (feels instant)
VOX/PTT toggle:          150 ms (the thumb moves smoothly)
Pulse on receive (RX):   @keyframes pulse, 1.5 s infinite
  0%   border-color: #2a6aaa
  50%  border-color: #5ba3e8
  100% border-color: #2a6aaa
SOS pulse:               @keyframes pulse-sos, 0.8 s infinite
Incoming call overlay:   slideUp 200 ms
```

---

## 10. Adaptation rules

```
Minimum screen height: 640dp
When height < 700dp:
  Call history: show only 1 row (not 2)
  PTT button: shrink to 160dp

Orientation: portrait only (lock landscape)

System bars:
  Status bar:     transparent, light icons
  Navigation bar: #111111 (navbar color)
```

---

## 11. Implementation notes

```
When implementing:
  1. All colors — hardcode as constants in Colors.kt
  2. PTT animations — via AnimatedVectorDrawable or Compose animateColorAsState
  3. PTT button — a custom View or a Compose PttButton component
     with a PttState parameter: IDLE | TX | RX
  4. Call history — RecyclerView, at most the 10 latest entries
  5. PTT/VOX toggle — a custom Switch, not the standard Android one
  6. SOS — double confirmation is mandatory (AlertDialog before sending)
  7. Font — Roboto (system), do not bundle an external one
```

---

*MeshTRX design specification v1.0 · PTT screen · Dark theme*
