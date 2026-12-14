# Sickcamera hardware · Rev A

A printable housing and a two-layer control board for the Orange Pi Zero 2 version of Sickcamera. The rear cover carries the 3.5-inch viewfinder and four menu buttons. A top-mounted MX switch operates the shutter. The USB camera and USB-C supply plug into the Pi. This revision uses an external, enclosed 5 V supply or USB power bank.

![Rear view and open chassis of the Sickcamera enclosure](assembly.png)

## Files

| For | Open |
| --- | --- |
| Editing the enclosure or adjusting the camera mount | [CadQuery source](enclosure/model.py) or [STEP assembly](enclosure/exports/Sickcamera-Rev-A.step) |
| Printing | [Body](enclosure/exports/body.stl), [rear cover](enclosure/exports/rear-cover.stl), [Pi tray](enclosure/exports/pi-tray.stl), [camera plate](enclosure/exports/camera-plate.stl) |
| Editing the circuit or layout | [KiCad 9 project](pcb/Sickcamera.kicad_pro), [schematic](pcb/Sickcamera.kicad_sch), [PCB](pcb/Sickcamera.kicad_pcb) |
| Ordering the bare PCB | [Gerbers and separate plated/unplated drill files](fabrication/carrier-gerbers.zip) |
| Assembly and purchasing | [1:1 placement template](fabrication/placement.pdf), [schematic PDF](fabrication/schematic.pdf), [drilled PCB STEP](fabrication/carrier.step), [parts list](BOM.csv) |

## Mechanical fit

The assembled shell measures **174 × 96 × 63 mm**, excluding the keycap. All four STLs use millimetres and sit on the intended print face. A starting print profile is PETG, 0.2 mm layers and four walls. Inspect the slicer preview for support at the side openings. The STEP groups the four printed parts and the purchased-part envelopes. Items named `REF-` are for checking fit.

- **Display.** The LCDwiki MSP3526 uses a 92 × 49.5 mm hole pattern and a 73.44 × 48.96 mm active area. The rear cover adds 0.5 mm viewing clearance on each edge and a 0.3 mm nominal gap over the glass. The 14-pin header faces the controls. Check the model identifier before printing. [Manufacturer's dimensioned drawing](https://www.lcdwiki.com/res/MSP3525_MSP3526/3.5inch_SPI_Module_MSP3526_Size.pdf)
- **Carrier.** The 48 × 76 mm board has four Ø3.2 mm holes on a 40 × 68 mm pattern. Its switch side sits 5.2 mm behind the inside of the lid. A 9.5 mm switch projects 1.3 mm above the outer surface at rest.
- **Pi and camera.** The Pi tray has a nominal 54 × 47 mm mounting pattern with diagonal slots. The removable camera plate accepts a square M2 pattern from 18 to 30 mm, with a 20 mm lens opening through the plate and a 28 mm port through the body. Measure the actual Pi holes, camera hole pitch, lens offset, lens reach and connector overhang before printing. The generic 32 mm camera board in the STEP is an example. For an offset lens, set `LENS_OFFSET` to the lens centre minus the hole-pattern centre, as seen from the rear. Adjust `PI_PITCH` or `CAM_PITCH_RANGE` for other mounting patterns. For a fixed 24 mm square pattern, set `CAM_PITCH_RANGE = (24, 24)` to make round holes. The generator checks for 0.8 mm of surrounding material by default (`CAM_SLOT_CLEARANCE`).
- **Power and cable access.** The side opening is 38 × 17 mm and accepts a USB-C lead to the Pi. The front shell has two slots for a strain-relief tie. Use low-profile right-angle USB plugs where space is tight. The Pi tray comes out for microSD or connector access.

To rebuild the enclosure, install CadQuery 2.7 and the DejaVu Sans font, then run `python enclosure/model.py` from this directory. The script exports the files, validates each printed solid and checks for overlaps with the other printed parts and the modelled component envelopes.

## Board and harnesses

Order a **two-layer, 1.6 mm FR-4 board with 1 oz copper**. All components are through-hole. J1, J2, J3 and C1 face the inside of the camera on the front copper side. SW1–SW4 face the rear cover on the back copper side. J1 is a straight 26-way ribbon to the Orange Pi. Align pin 1 at both ends, including the unkeyed Pi header. J2 is a one-to-one harness to **display pins 1–8**. Pin 1 carries 5 V, so mark both ends before assembly. Display pins 9–14 are unused.

| Signal | J2 / LCD pin | J1 / Pi physical pin |
| --- | ---: | ---: |
| VCC, regulated 5 V from Pi | 1 | 2 |
| Ground | 2 | 6, 9, 14, 20, 25 |
| Chip select | 3 | 24 |
| Reset | 4 | 22 |
| Data/command | 5 | 26 |
| MOSI | 6 | 19 |
| SPI clock | 7 | 23 |
| Backlight control | 8 | 16 |

| Control | Board connection | J1 / Pi physical pin |
| --- | --- | ---: |
| Shutter | J3-1, with J3-2 as ground | 7 |
| Down | SW1 | 11 |
| Up | SW2 | 13 |
| Album | SW3 | 15 |
| Prompt | SW4 | 18 |

Each control closes to ground and uses the software's input pull-up. The panel receives 5 V on VCC and 3.3 V logic on its control pins. The power source connects only to the Pi's USB-C input. The Pi supplies display power through J1. Camera data and camera power use the native USB host. The [project wiring guide](https://github.com/Jerome-kai/sickcamera/blob/main/HARDWARE.md) lists the software pin assignments. Use the USB-C power arrangement above for this carrier.

## Assembly and first power-up

1. Print the camera plate and Pi tray first. Check the actual boards and connector clearance, then print the shell and cover. Attach the Pi to its tray with 4 mm spacers. Mount the camera behind its plate with the lens pointing through the centre. Start with 2.5 mm spacers, then check focus and image corners for vignetting. Fasten each plate to the body with four M3 × 8 mm screws.
2. Fit the MX switch in the top wall and attach its two contacts to J3. Populate the carrier on the sides listed above. With everything unplugged, check that J2-1 connects to J1-2, J2-2 connects to ground, and 5 V and ground have no sustained short. Check each tactile input opens at rest and connects to ground only while pressed.
3. Seat the display on the four narrow rear-cover bosses with its glass facing out. Mount the carrier on the other four bosses with switch stems through the labelled holes. Use insulating washers and M3 × 6 mm screws. Check that all four buttons travel freely and that the glass floats clear of the cover.
4. Route the camera USB plug to the Pi, connect the IDC and LCD harnesses, and feed the USB-C power lead through the side opening. With the LCD unplugged, apply regulated 5 V to the Pi and measure J2 pin 1 relative to J2 pin 2. Power down before plugging in the display. Keep the SPI harness short and give the shutter wires and ribbon enough slack to open the lid.
5. Power up and check preview, all five controls and a saved capture. With the video firmware installed, test recording and the 20 fps display target with the actual camera and harness. Check for display corruption, thermal shutdown, frame drops and button binding before closing the case with four M3 × 10 mm screws. A slower SPI clock may be needed with longer cables.

**Prototype status.** The schematic passed KiCad ERC. The routed board passed KiCad DRC and schematic parity with zero unconnected pads. The enclosure exports passed solid and interference checks against the included reference geometry. Physical printing, board assembly, switch feel, cable routing, thermal behaviour and sustained frame rate still require a first article.
