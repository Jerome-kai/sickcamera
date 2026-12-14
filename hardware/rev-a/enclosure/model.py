"""Parametric Sickcamera Rev A enclosure. Dimensions in mm, rear view, lens toward -Z.

Run with CadQuery 2.7: python model.py [output-directory].
STEP uses installed coordinates. STLs have the intended print face at Z=0.
"""
from pathlib import Path
import math
import sys
from tempfile import TemporaryDirectory

import cadquery as cq

WIDTH, HEIGHT, DEPTH = 174, 96, 60
WALL, LID = 2.8, 3
LCD_X, LCD_Y = 10, 26  # PCB lower-left, landscape, header to the right
CARRIER_X, CARRIER_Y = 114, 10
CAM_X, CAM_Y = 114, 45
PI_X, PI_Y = 46, 45
PI_PITCH = (54, 47)  # nominal centre spacing, diagonally slotted for adjustment
LENS_OFFSET = (0, 0)  # optical axis relative to camera mounting pattern
CAM_PITCH_RANGE = (18, 30)  # use equal values for a fixed square M2 pattern
CAM_SLOT_CLEARANCE = 0.8  # minimum material around each slot in mm
CORNERS = [(x, y) for x in (7, WIDTH - 7) for y in (7, HEIGHT - 7)]
LCD_HOLES = [(LCD_X + x, LCD_Y + y) for x in (3, 95) for y in (3, 52.5)]
CARRIER_HOLES = [(CARRIER_X + x, CARRIER_Y + y) for x in (4, 44) for y in (4, 72)]
KEYS = [(12, 51, 'DOWN'), (12, 64, 'UP'), (35, 51, 'ALBUM'), (35, 64, 'PROMPT')]
PI_FEET = [(PI_X + x, PI_Y + y) for x in (-33, 33) for y in (-30, 30)]
CAM_FEET = [(CAM_X + x, CAM_Y + y) for x in (-20, 20) for y in (-20, 20)]


def block(x, y, z, w, h, d, radius=0):
    solid = cq.Workplane('XY').box(w, h, d, centered=(False, False, False))
    if radius:
        solid = solid.edges('|Z').fillet(radius)
    return solid.translate((x, y, z))


def cylinder(x, y, z, diameter, length):
    return cq.Workplane('XY', origin=(x, y, z)).circle(diameter / 2).extrude(length)


def slot(x, y, z, dx, dy, diameter, thickness):
    if dx == 0 and dy == 0:
        return cylinder(x, y, z, diameter, thickness)
    length = math.hypot(dx, dy) + diameter
    angle = math.degrees(math.atan2(dy, dx))
    return (cq.Workplane('XY', origin=(x, y, z)).slot2D(length, diameter, angle)
            .extrude(thickness))


def holes(part, coords, z, diameter, length):
    for x, y in coords:
        part = part.cut(cylinder(x, y, z, diameter, length))
    return part


def bosses(part, coords, start, end, diameter, pilot_z, pilot_depth):
    for x, y in coords:
        part = part.union(cylinder(x, y, start, diameter, end - start))
    return holes(part, coords, pilot_z, 2.5, pilot_depth)


def build_body():
    shell = block(0, 0, 0, WIDTH, HEIGHT, DEPTH, 7)
    shell = shell.cut(block(WALL, WALL, WALL, WIDTH - 2*WALL, HEIGHT - 2*WALL, DEPTH, 4.2))
    # Screw columns merge into both adjacent walls at each rounded corner.
    shell = bosses(shell, CORNERS, 0, DEPTH, 10, DEPTH - 9, 10)
    shell = bosses(shell, PI_FEET + CAM_FEET, 0, 7.5, 6.8, 1.5, 6.5)
    shell = shell.cut(cylinder(CAM_X, CAM_Y, -1, 28, 6))
    for outer in (38, 45):
        ring = cylinder(CAM_X, CAM_Y, -1, outer, 1.55)
        ring = ring.cut(cylinder(CAM_X, CAM_Y, -2, outer - 1.5, 4))
        shell = shell.cut(ring)
    # Plug and cable pass-through. The USB-C lead plugs directly into the Pi.
    shell = shell.cut(block(-1, 25, 10, WALL+2, 38, 17))
    # Two holes for a strain-relief tie through the base, inside the Pi-side service bay.
    for y in (22, 31):
        shell = shell.cut(slot(9, y, -1, 2, 0, 2.5, 5))
    # Keyboard switch plate is 1.5 mm thick at its retaining clips.
    shell = shell.cut(block(141, HEIGHT-5, 19, 14, 6, 14))
    shell = shell.cut(block(139, HEIGHT-5, 17, 18, 3.5, 18))
    for x in (25, 32, 39, 46, 53, 60):
        shell = shell.cut(slot(x, 80, -1, 0, 8, 2.6, 5))
    return shell


def build_lid():
    lid = block(0, 0, DEPTH, WIDTH, HEIGHT, LID, 7)
    lid = holes(lid, CORNERS, DEPTH-1, 3.4, LID+2)
    lid = lid.cut(block(LCD_X+9.65-.5, LCD_Y+3.27-.5, DEPTH-1, 74.44, 49.96, LID+2, .45))
    # The panel's glass rises 4.3 mm above its PCB mounting face.
    lid = bosses(lid, LCD_HOLES, DEPTH-4.6, DEPTH, 5.4, DEPTH-4.7, 6.1)
    # The 9.5 mm switch rests on the outward PCB face. Stem projects 1.3 mm.
    lid = bosses(lid, CARRIER_HOLES, DEPTH-5.2, DEPTH, 7, DEPTH-5.3, 6.8)
    for dx, dy, label in KEYS:
        x, y = CARRIER_X+dx, CARRIER_Y+dy
        lid = lid.cut(cylinder(x, y, DEPTH-1, 4.8, LID+2))
        lettering = cq.Workplane('XY').text(label, 2.8, 1, font='DejaVu Sans', combine=True)
        lid = lid.cut(lettering.translate((x, y-5.2, DEPTH+LID-.45)))
    for x in (22, 30, 38, 46, 54, 62, 70):
        lid = lid.cut(slot(x, 14, DEPTH-1, 0, 8, 2.6, LID+2))
    return lid


def build_pi_tray():
    tray = block(PI_X-37, PI_Y-34, 7.5, 74, 68, 3, 4)
    tray = holes(tray, PI_FEET, 6, 3.4, 6)
    tray = tray.cut(block(PI_X-20, PI_Y-17, 6, 40, 34, 6, 4))
    for sign_x in (-1, 1):
        for sign_y in (-1, 1):
            x = PI_X + sign_x * PI_PITCH[0]/2
            y = PI_Y + sign_y * PI_PITCH[1]/2
            tray = tray.cut(slot(x, y, 6, 3*sign_x, 3*sign_y, 3.1, 6))
    return tray


def build_camera_plate():
    plate = block(CAM_X-24, CAM_Y-24, 7.5, 48, 48, 3, 4)
    plate = holes(plate, CAM_FEET, 6, 3.4, 6)
    plate = plate.cut(cylinder(CAM_X, CAM_Y, 6, 20, 6))
    lo, hi = (distance/2 for distance in CAM_PITCH_RANGE)
    if not 0 < lo <= hi:
        raise ValueError("Camera pitch range must be positive and ordered")
    clearance_diameter = 2.6 + 2 * CAM_SLOT_CLEARANCE
    for sign_x in (-1, 1):
        for sign_y in (-1, 1):
            x = CAM_X - LENS_OFFSET[0] + sign_x*(lo+hi)/2
            y = CAM_Y - LENS_OFFSET[1] + sign_y*(lo+hi)/2
            cut = slot(x, y, 6, sign_x*(hi-lo), sign_y*(hi-lo), 2.6, 6)
            # Leave material around the slot, including the lens and screw holes.
            clearance = slot(x, y, 8, sign_x*(hi-lo), sign_y*(hi-lo), clearance_diameter, 1)
            if clearance.val().cut(plate.val()).Volume() > .001:
                raise ValueError(f"Camera slot needs {CAM_SLOT_CLEARANCE} mm clearance. Check lens offset and pitch range.")
            plate = plate.cut(cut)
    return plate


def build_parts():
    return {'body': build_body(), 'rear-cover': build_lid(), 'pi-tray': build_pi_tray(),
            'camera-plate': build_camera_plate()}


def reference_parts():
    """Mating geometry for fit checks. Generic purchased modules are nominal envelopes."""
    lcd = block(LCD_X, LCD_Y, 53.8, 98, 55.5, 1.6)
    lcd = holes(lcd, LCD_HOLES, 53, 3.2, 4)
    carrier = block(CARRIER_X, CARRIER_Y, 53.2, 48, 76, 1.6)
    carrier = holes(carrier, CARRIER_HOLES, 52, 3.2, 4)
    refs = {
        'REF-LCD-PCB': (lcd, '#205D57'),
        'REF-LCD-glass': (block(LCD_X+6.54, LCD_Y, 55.4, 84.96, 55.5, 4.3), '#28343D'),
        'REF-LCD-active-area': (block(LCD_X+9.65, LCD_Y+3.27, 59.70, 73.44, 48.96, .01), '#628B92'),
        'REF-LCD-header-envelope': (block(LCD_X+94.7, LCD_Y+9.9, 45.42, 2.6, 35.6, 8.38), '#44464B'),
        'REF-carrier-outline': (carrier, '#2F6B57'),
        'REF-J1-ribbon-socket': (block(CARRIER_X+8.1, CARRIER_Y+6.7, 44.4, 9.3, 41.1, 8.8), '#404650'),
        'REF-Pi-board-envelope': (block(PI_X-30, PI_Y-26.5, 14.5, 60, 53, 1.6), '#35726B'),
        'REF-UVC-board-example': (block(CAM_X-LENS_OFFSET[0]-16, CAM_Y-LENS_OFFSET[1]-16, 13, 32, 32, 1.6), '#426C52'),
        'REF-UVC-lens-example': (cylinder(CAM_X, CAM_Y, 2, 14, 11), '#353B43'),
    }
    shutter = block(141.1, HEIGHT-9, 19.1, 13.8, 9, 13.8)
    shutter = shutter.union(block(140.2, HEIGHT, 18.2, 15.6, 1.1, 15.6))
    shutter = shutter.union(block(145.5, HEIGHT+1.1, 23.5, 5, 3.0, 5))
    shutter = shutter.union(block(139.5, HEIGHT+4.1, 17.5, 17, 5, 17))
    refs['REF-shutter-with-example-keycap'] = (shutter, '#BB8350')
    for dx, dy, name in KEYS:
        x, y = CARRIER_X+dx, CARRIER_Y+dy
        switch = block(x-3, y-3, 54.8, 6, 6, 3.8)
        refs['REF-switch-'+name] = (switch.union(cylinder(x, y, 58.6, 3.5, 5.7)), '#AA774D')
    return refs


def export(out):
    out.mkdir(parents=True, exist_ok=True)
    parts = build_parts()
    assembly = cq.Assembly(name='Sickcamera-Rev-A')
    colors = {'body': '#344251', 'rear-cover': '#54716F', 'pi-tray': '#CB9462', 'camera-plate': '#CB9462'}
    for name, part in parts.items():
        if len(part.solids().vals()) != 1 or not part.val().isValid():
            raise ValueError(f"Invalid printed solid: {name}")
        assembly.add(part, name=name, color=cq.Color(colors[name]))
    names = list(parts)
    for i, name in enumerate(names):
        for other in names[i+1:]:
            if parts[name].val().intersect(parts[other].val()).Volume() >= .001:
                raise ValueError(f"Overlap between {name} and {other}")
    for name, (reference, color) in reference_parts().items():
        for printed, part in parts.items():
            if part.val().intersect(reference.val()).Volume() >= .001:
                raise ValueError(f"Overlap between {printed} and {name}")
        assembly.add(reference, name=name, color=cq.Color(color))

    # Keep previous files usable if a fit check or any exporter fails.
    with TemporaryDirectory(dir=out) as staging:
        stage = Path(staging)
        for name, part in parts.items():
            if name == 'rear-cover':
                part = part.rotate((0, 0, 0), (1, 0, 0), 180)
            box = part.val().BoundingBox()
            printable = part.translate((-box.xmin, -box.ymin, -box.zmin))
            cq.exporters.export(printable, str(stage / (name+'.stl')), tolerance=.04, angularTolerance=.1)
        assembly.export(str(stage/'Sickcamera-Rev-A.step'))
        for exported in stage.iterdir():
            exported.replace(out / exported.name)


if __name__ == '__main__':
    export(Path(sys.argv[1]) if len(sys.argv) > 1 else Path(__file__).parent/'exports')
