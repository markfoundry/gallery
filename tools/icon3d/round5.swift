// Round 5 icon renderer: flat, soft-gradient marks drawn from exact geometry. CoreGraphics only.
//
//   swiftc -O tools/icon3d/round5.swift -o tmp/r5/round5 && tmp/r5/round5 <outDir>
//   (or: tools/icon3d/round5.sh, which also builds docs/brand/round5/)
//
// For each of the six finalists it writes into <outDir>:
//   <key>-bg.png     432 x 432 full-bleed adaptive background
//   <key>-fg.png     432 x 432 transparent adaptive foreground
//   <key>-tile.png   1024 x 1024, the centre two thirds of the layers (what a launcher shows before its mask)
//   <key>-512.png    the store image, RGBA with alpha 255
//   <key>-mono.png   the themed layer, 432 x 432, black on transparent
//   <key>-mono.xml   the same themed layer as an Android vector (exact paths, not traced)
//   <key>-masks.png  mask sheet: 7 masks on 3 wallpapers, themed tints, 192 / 96 / 48 / 24 px
// and ideas.png (all ten ideas as tiles) and pick-sheet.png.
//
// Design space: the 108 x 108 dp adaptive canvas, origin top left, y down. The launcher shows the
// centre 72 dp; solid glyph pixels stay inside radius 33 dp unless the shape is a full-bleed ground.

import AppKit

// MARK: - Helpers

let sRGB = CGColorSpace(name: CGColorSpace.sRGB)!
typealias P = CGPoint
typealias Stop = (CGFloat, UInt32, CGFloat)   // location, colour, alpha
let mid = P(x: 54, y: 54)

func makeCtx(_ w: Int, _ h: Int) -> CGContext {
    let c = CGContext(data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: w * 4, space: sRGB,
                      bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)!
    c.interpolationQuality = .high
    return c
}

func rgb(_ hex: UInt32, _ a: CGFloat = 1) -> CGColor {
    CGColor(srgbRed: CGFloat((hex >> 16) & 255) / 255, green: CGFloat((hex >> 8) & 255) / 255, blue: CGFloat(hex & 255) / 255, alpha: a)
}

func gradient(_ stops: [Stop]) -> CGGradient {
    CGGradient(colorsSpace: sRGB, colors: stops.map { rgb($0.1, $0.2) } as CFArray, locations: stops.map { $0.0 })!
}

func savePNG(_ img: CGImage, _ path: String) {
    try! NSBitmapImageRep(cgImage: img).representation(using: .png, properties: [:])!.write(to: URL(fileURLWithPath: path))
}

func resized(_ img: CGImage, _ w: Int) -> CGImage {
    var cur = img
    while cur.width > w * 2 {
        let c = makeCtx(cur.width / 2, cur.height / 2)
        c.draw(cur, in: CGRect(x: 0, y: 0, width: cur.width / 2, height: cur.height / 2)); cur = c.makeImage()!
    }
    let c = makeCtx(w, w)
    c.draw(cur, in: CGRect(x: 0, y: 0, width: w, height: w))
    return c.makeImage()!
}

func roundedRect(_ r: CGRect, _ radius: CGFloat) -> CGPath { CGPath(roundedRect: r, cornerWidth: radius, cornerHeight: radius, transform: nil) }

/// Draws in the 108 dp design space (y down). `crop` shows only the centre 72 dp.
func canvas(_ px: Int, crop: Bool = false, _ draw: (CGContext) -> Void) -> CGImage {
    let c = makeCtx(px, px), s = CGFloat(px) / (crop ? 72 : 108)
    c.translateBy(x: 0, y: CGFloat(px)); c.scaleBy(x: s, y: -s)
    if crop { c.translateBy(x: -18, y: -18) }
    draw(c)
    return c.makeImage()!
}

func mix(_ a: UInt32, _ b: UInt32, _ t: CGFloat) -> UInt32 {
    func ch(_ s: UInt32) -> UInt32 { UInt32((CGFloat((a >> s) & 255) * (1 - t) + CGFloat((b >> s) & 255) * t).rounded()) }
    return ch(16) << 16 | ch(8) << 8 | ch(0)
}

// MARK: - Geometry (everything is built from circles and straight lines)

/// Polar point: 0 degrees is up, angles grow clockwise.
func pol(_ r: CGFloat, _ deg: CGFloat, _ c: P = mid) -> P { P(x: c.x + r * sin(deg * .pi / 180), y: c.y - r * cos(deg * .pi / 180)) }
func dist(_ a: P, _ b: P) -> CGFloat { hypot(a.x - b.x, a.y - b.y) }
func lerp(_ a: P, _ b: P, _ t: CGFloat) -> P { P(x: a.x + (b.x - a.x) * t, y: a.y + (b.y - a.y) * t) }

/// Points of the circular arc from a to b that bulges by the sagitta s to the right of the direction of travel.
func arc(_ a: P, _ b: P, _ s: CGFloat, n: Int = 40) -> [P] {
    let d = P(x: b.x - a.x, y: b.y - a.y), c = hypot(d.x, d.y), nrm = P(x: -d.y / c, y: d.x / c)
    let R = (c * c / 4 + s * s) / (2 * abs(s)), k = s - (s > 0 ? R : -R)
    let ctr = P(x: (a.x + b.x) / 2 + nrm.x * k, y: (a.y + b.y) / 2 + nrm.y * k)
    let a0 = atan2(a.y - ctr.y, a.x - ctr.x)
    var da = atan2(b.y - ctr.y, b.x - ctr.x) - a0
    while da > .pi { da -= 2 * .pi }
    while da < -.pi { da += 2 * .pi }
    return (0...n).map { i in let t = a0 + da * CGFloat(i) / CGFloat(n); return P(x: ctr.x + R * cos(t), y: ctr.y + R * sin(t)) }
}

func circlePts(_ c: P, _ r: CGFloat, n: Int = 180) -> [P] { (0..<n).map { pol(r, CGFloat($0) * 360 / CGFloat(n), c) } }
func circle(_ c: P, _ r: CGFloat) -> CGPath { CGPath(ellipseIn: CGRect(x: c.x - r, y: c.y - r, width: 2 * r, height: 2 * r), transform: nil) }

/// Closed path through pts; a vertex listed in `radii` is rounded with a true circular arc of that radius.
func smooth(_ pts: [P], _ radii: [Int: CGFloat] = [:]) -> CGPath {
    let p = CGMutablePath(), n = pts.count
    p.move(to: lerp(pts[n - 1], pts[0], 0.5))
    for i in 0..<n {
        if let r = radii[i] { p.addArc(tangent1End: pts[i], tangent2End: lerp(pts[i], pts[(i + 1) % n], 0.5), radius: r) } else { p.addLine(to: pts[i]) }
    }
    p.closeSubpath()
    return p
}

/// Centre and radius of the circle behind `arc(a, b, s)`.
func arcCircle(_ a: P, _ b: P, _ s: CGFloat) -> (P, CGFloat) {
    let d = P(x: b.x - a.x, y: b.y - a.y), c = hypot(d.x, d.y), nrm = P(x: -d.y / c, y: d.x / c)
    let R = (c * c / 4 + s * s) / (2 * abs(s)), k = s - (s > 0 ? R : -R)
    return (P(x: (a.x + b.x) / 2 + nrm.x * k, y: (a.y + b.y) / 2 + nrm.y * k), R)
}

/// Points on the circle (c, r) from the direction of `from` to the direction of `to`, the short way round.
func sweep(_ c: P, _ r: CGFloat, from: P, to: P, n: Int) -> [P] {
    let a0 = atan2(from.y - c.y, from.x - c.x)
    var da = atan2(to.y - c.y, to.x - c.x) - a0
    while da > .pi { da -= 2 * .pi }
    while da < -.pi { da += 2 * .pi }
    return (0..<n).map { i in let t = a0 + da * CGFloat(i) / CGFloat(n); return P(x: c.x + r * cos(t), y: c.y + r * sin(t)) }
}

/// A leaf from the root a to the tip b: two circular arcs (sagittas sRight and sLeft) joined by two small
/// circular arcs of radius rho at the ends. Every piece is a true arc and every join is tangent.
func leaf(_ a: P, _ b: P, _ sRight: CGFloat, _ sLeft: CGFloat, rho: CGFloat) -> CGPath {
    let l = dist(a, b), a1 = lerp(a, b, rho / l), b1 = lerp(b, a, rho / l)
    let (c1, r1) = arcCircle(a1, b1, sRight - rho), (c2, r2) = arcCircle(b1, a1, sLeft - rho)
    func out(_ c: P, _ p: P) -> P { P(x: p.x * 2 - c.x, y: p.y * 2 - c.y) }      // a point beyond p as seen from c
    let pts = sweep(c1, r1 + rho, from: a1, to: b1, n: 36) + sweep(b1, rho, from: out(c1, b1), to: out(c2, b1), n: 12)
            + sweep(c2, r2 + rho, from: b1, to: a1, n: 36) + sweep(a1, rho, from: out(c2, a1), to: out(c1, a1), n: 12)
    return smooth(pts)
}

/// The path as closed polygons (curves cut into short lines), for clipping.
func flatten(_ path: CGPath) -> [[P]] {
    var out: [[P]] = [], cur: [P] = [], last = P.zero
    path.applyWithBlock { e in
        let q = e.pointee.points
        switch e.pointee.type {
        case .moveToPoint: if cur.count > 2 { out.append(cur) }; cur = [q[0]]; last = q[0]
        case .addLineToPoint: cur.append(q[0]); last = q[0]
        case .addQuadCurveToPoint:
            for i in 1...10 { let t = CGFloat(i) / 10; cur.append(lerp(lerp(last, q[0], t), lerp(q[0], q[1], t), t)) }; last = q[1]
        case .addCurveToPoint:
            for i in 1...10 {
                let t = CGFloat(i) / 10, a = lerp(last, q[0], t), b = lerp(q[0], q[1], t), c = lerp(q[1], q[2], t)
                cur.append(lerp(lerp(a, b, t), lerp(b, c, t), t))
            }
            last = q[2]
        case .closeSubpath: if cur.count > 2 { out.append(cur) }; cur = []
        @unknown default: break
        }
    }
    if cur.count > 2 { out.append(cur) }
    return out
}

/// Keeps the part of a polygon where `keep` is true. `along` puts the new edge on the cutting curve.
func clip(_ pts: [P], keep: (P) -> Bool, along: ((P) -> P)? = nil) -> [P] {
    guard let first = pts.firstIndex(where: keep) else { return [] }
    let q = Array(pts[first...] + pts[..<first]), n = q.count
    func cross(_ inside: P, _ outside: P) -> P {
        var lo = inside, hi = outside
        for _ in 0..<32 { let m = lerp(lo, hi, 0.5); if keep(m) { lo = m } else { hi = m } }
        return lo
    }
    var out: [P] = [], exited = false
    for i in 0..<n {
        let a = q[i], b = q[(i + 1) % n], ka = keep(a), kb = keep(b)
        if ka && kb { out.append(b) } else if ka && !kb { out.append(cross(a, b)); exited = true } else if !ka && kb {
            let f = cross(b, a)
            if exited, let pr = along, let e = out.last { for t in 1..<16 { out.append(pr(lerp(e, f, CGFloat(t) / 16))) } }
            out.append(f); out.append(b); exited = false
        }
    }
    return out
}

func outside(_ c: P, _ r: CGFloat) -> (P) -> Bool { { dist($0, c) >= r } }
func onto(_ c: P, _ r: CGFloat) -> (P) -> P { { let d = dist($0, c); return P(x: c.x + ($0.x - c.x) * r / d, y: c.y + ($0.y - c.y) * r / d) } }

func scaled(_ path: CGPath, _ k: CGFloat, about c: P = mid, dx: CGFloat = 0, dy: CGFloat = 0) -> CGPath {
    var t = CGAffineTransform(translationX: c.x + dx, y: c.y + dy).scaledBy(x: k, y: k).translatedBy(x: -c.x, y: -c.y)
    return path.copy(using: &t)!
}

// MARK: - Painting

func paint(_ c: CGContext, _ path: CGPath, _ stops: [Stop], from a: P, to b: P, alpha: CGFloat = 1, blend: CGBlendMode = .normal, evenOdd: Bool = false) {
    c.saveGState()
    c.setAlpha(alpha); c.setBlendMode(blend)
    c.addPath(path); c.clip(using: evenOdd ? .evenOdd : .winding)
    c.drawLinearGradient(gradient(stops), start: a, end: b, options: [.drawsBeforeStartLocation, .drawsAfterEndLocation])
    c.restoreGState()
}

func flat(_ c: CGContext, _ path: CGPath, _ hex: UInt32, alpha: CGFloat = 1) { paint(c, path, [(0, hex, 1), (1, hex, 1)], from: .zero, to: P(x: 108, y: 108), alpha: alpha) }

/// The tile: one hue family, light at the top left, deep at the bottom right, and a very faint top-left lift.
func ground(_ c: CGContext, _ stops: [Stop], lift: CGFloat = 0.10) {
    c.drawLinearGradient(gradient(stops), start: P(x: 20, y: 18), end: P(x: 88, y: 92), options: [.drawsBeforeStartLocation, .drawsAfterEndLocation])
    if lift > 0 {
        c.drawRadialGradient(gradient([(0, 0xFFFFFF, lift), (1, 0xFFFFFF, 0)]), startCenter: P(x: 30, y: 24), startRadius: 0, endCenter: P(x: 30, y: 24), endRadius: 58, options: [])
    }
}

struct Icon {
    let key: String, name: String
    let bg: (CGContext) -> Void
    let fg: (CGContext) -> Void
    let mono: [CGPath]            // each filled even-odd, in one colour
    var parts: [Part] = []        // the glyph as recolourable pieces (colour options)
}

/// One piece of a glyph: its path, the axis its gradient runs along, and a role the painter may use.
struct Part { let path: CGPath; let a: P; let b: P; let role: Int }

// MARK: - The marks

/// n leaves around a centre, each running from radius r0 to r1 with the tip turned `twist` degrees clockwise.
func leaves(_ n: Int, centre: P = mid, r0: CGFloat, r1: CGFloat, twist: CGFloat, start: CGFloat, sRight: CGFloat, sLeft: CGFloat, rho: CGFloat = 1.3) -> [(CGPath, P, P)] {
    (0..<n).map { k in
        let t = start + CGFloat(k) * 360 / CGFloat(n), a = pol(r0, t, centre), b = pol(r1, t + twist, centre)
        return (leaf(a, b, sRight, sLeft, rho: rho), a, b)
    }
}

// 1. Leaf bloom: five turning leaves, white on persimmon. Signature: the open centre and the one-way turn.
func leafBloom() -> Icon {
    let ls = leaves(5, r0: 5.2, r1: 25.5, twist: 26, start: -26, sRight: 8.4, sLeft: 3.4)
    return Icon(key: "leafbloom", name: "Leaf bloom",
        bg: { c in ground(c, [(0, 0xF58B45, 1), (0.5, 0xD9531F, 1), (1, 0xAE3610, 1)]) },
        fg: { c in for (p, a, b) in ls { paint(c, p, [(0, 0xFFE2CC, 1), (0.55, 0xFFFFFF, 1), (1, 0xFFFFFF, 1)], from: a, to: b) } },
        mono: ls.map { $0.0 }, parts: ls.map { Part(path: $0.0, a: $0.1, b: $0.2, role: 0) })
}

// 2. Aperture bloom: seven overlapping blades that leave a seven-sided opening. Warm colours only, on cream.
func apertureBlades(_ d: CGFloat, _ len: CGFloat, _ half: CGFloat, _ tilt: CGFloat) -> [(CGPath, P, P)] {
    (0..<7).map { k in
        let t = CGFloat(k) * 360 / 7, ctr = pol(d, t), a = pol(len, t + tilt + 180, ctr), b = pol(len, t + tilt, ctr)
        return (leaf(a, b, half, half, rho: 2.2), a, b)
    }
}

func apertureBloom() -> Icon {
    let blades = apertureBlades(12.2, 13.2, 8.2, 52)
    let hues: [UInt32] = [0xFFBD3A, 0xFF9C3A, 0xF87F38, 0xEC6230, 0xEA5552, 0xF27896, 0xFFA277]
    return Icon(key: "aperture", name: "Aperture bloom",
        bg: { c in ground(c, [(0, 0xFFFEFB, 1), (1, 0xF7E4D3, 1)], lift: 0) },
        fg: { c in
            for (i, (p, a, b)) in blades.enumerated() {
                paint(c, p, [(0, mix(hues[i], 0xFFFFFF, 0.25), 1), (1, hues[i], 1)], from: a, to: b, blend: .multiply)
            }
        },
        mono: apertureBlades(14.6, 10.6, 4.9, 52).map { $0.0 }, parts: blades.map { Part(path: $0.0, a: $0.1, b: $0.2, role: 0) })
}

// 3. Three lobes: three fat petals of light on a dark tile; where they overlap the colour adds up.
func threeLobes() -> Icon {
    func lobes(_ back: CGFloat, _ half: CGFloat) -> [(CGPath, P, P)] {
        (0..<3).map { k in let t = CGFloat(k) * 120, a = pol(back, t + 180), b = pol(23.5, t); return (leaf(a, b, half, half, rho: back < 0 ? 3.0 : 4.5), a, b) }
    }
    let hues: [(UInt32, UInt32)] = [(0xFF8F2A, 0xFFC95A), (0xC63F16, 0xF4692A), (0xC42C5C, 0xF2557F)]
    return Icon(key: "threelobes", name: "Three lobes",
        bg: { c in ground(c, [(0, 0x6A2A3C, 1), (1, 0x2A1019, 1)], lift: 0.07) },
        fg: { c in
            c.beginTransparencyLayer(auxiliaryInfo: nil)
            for (i, (p, a, b)) in lobes(5.5, 10.4).enumerated() { paint(c, p, [(0, hues[i].0, 1), (1, hues[i].1, 1)], from: a, to: b, blend: i == 0 ? .normal : .screen) }
            c.endTransparencyLayer()
        },
        mono: lobes(-3.6, 7.8).map { $0.0 })
}

// 4. Peak and hill: one big peak, one round hill held off by a cut, and a sun. White on amber to persimmon.
func peakHill() -> Icon {
    let k: CGFloat = 0.93, dy: CGFloat = -1.2
    let apex = P(x: 45, y: 33.5), bl = P(x: 24.5, y: 73), br = P(x: 65.5, y: 73)
    let peak = scaled(smooth([apex, br, bl], [0: 4.6, 1: 2.6, 2: 2.6]), k, dy: dy)
    let hc = P(x: 66.5, y: 73), hr: CGFloat = 18
    var dome = arc(P(x: hc.x - hr, y: hc.y), P(x: hc.x + hr, y: hc.y), -hr + 0.001, n: 90)
    let e = P(x: br.x - apex.x, y: br.y - apex.y), el = hypot(e.x, e.y), nrm = P(x: e.y / el, y: -e.x / el)   // right of the peak's flank
    dome = clip(dome, keep: { ($0.x - apex.x) * nrm.x + ($0.y - apex.y) * nrm.y >= 2.5 })
    // round the three corners of the cut hill: find them by their turning angle
    var radii: [Int: CGFloat] = [:]
    for i in 0..<dome.count {
        let a = dome[(i + dome.count - 1) % dome.count], b = dome[i], c2 = dome[(i + 1) % dome.count]
        let turn = abs(atan2((b.x - a.x) * (c2.y - b.y) - (b.y - a.y) * (c2.x - b.x), (b.x - a.x) * (c2.x - b.x) + (b.y - a.y) * (c2.y - b.y)))
        if turn > 0.5 { radii[i] = 1.6 }
    }
    // drop the sampled points that sit too close to a rounded corner
    let corners = radii.keys.map { dome[$0] }
    var pts: [P] = [], rr: [Int: CGFloat] = [:]
    for (i, p) in dome.enumerated() {
        if radii[i] != nil { rr[pts.count] = 1.6; pts.append(p) } else if !corners.contains(where: { dist($0, p) < 3.0 }) { pts.append(p) }
    }
    let hill = scaled(smooth(pts, rr), k, dy: dy)
    let sun = scaled(circle(P(x: 72, y: 40), 5.9), k, dy: dy)
    return Icon(key: "peakhill", name: "Peak and hill",
        bg: { c in ground(c, [(0, 0xFFB550, 1), (0.5, 0xEE6E24, 1), (1, 0xC4460F, 1)]) },
        fg: { c in
            paint(c, hill, [(0, 0xFFFFFF, 1), (1, 0xFFE9D6, 1)], from: P(x: 54, y: 54), to: P(x: 54, y: 72), alpha: 0.80)
            paint(c, peak, [(0, 0xFFFFFF, 1), (1, 0xFFEEDF, 1)], from: P(x: 54, y: 34), to: P(x: 54, y: 72))
            flat(c, sun, 0xFFFFFF)
        },
        mono: [peak, hill, sun], parts: [Part(path: hill, a: P(x: 54, y: 54), b: P(x: 54, y: 72), role: 0), Part(path: peak, a: P(x: 54, y: 34), b: P(x: 54, y: 72), role: 1), Part(path: sun, a: P(x: 54, y: 34), b: P(x: 54, y: 46), role: 2)])
}

// 5. Split sunrise: a big persimmon sun held off two dunes by a cut, on a pale peach sky.
func splitSunrise() -> Icon {
    let b = (P(x: 27, y: 113), CGFloat(56)), f = (P(x: 87, y: 124), CGFloat(61)), gap: CGFloat = 2.4
    let sc = P(x: 54, y: 51.5), sr: CGFloat = 17.5
    var sun = circlePts(sc, sr, n: 240)
    sun = clip(sun, keep: outside(b.0, b.1 + gap), along: onto(b.0, b.1 + gap))
    sun = clip(sun, keep: outside(f.0, f.1 + gap), along: onto(f.0, f.1 + gap))
    let sunPath = smooth(sun)
    let back = circle(b.0, b.1), front = circle(f.0, f.1)
    let backCut = smooth(clip(circlePts(b.0, b.1, n: 720), keep: outside(f.0, f.1 + gap), along: onto(f.0, f.1 + gap)))
    return Icon(key: "splitsunrise", name: "Split sunrise",
        bg: { c in
            ground(c, [(0, 0xFFF9F0, 1), (1, 0xFFDCC0, 1)], lift: 0)
            paint(c, back, [(0, 0xFFB98A, 1), (1, 0xF79A66, 1)], from: P(x: 27, y: 57), to: P(x: 27, y: 92))
            paint(c, front, [(0, 0xB8401A, 1), (1, 0x8E2A10, 1)], from: P(x: 87, y: 63), to: P(x: 87, y: 94))
        },
        fg: { c in paint(c, sunPath, [(0, 0xFF9A3C, 1), (1, 0xD84E1C, 1)], from: P(x: 46, y: 34), to: P(x: 60, y: 66)) },
        mono: [sunPath, backCut, front])
}

// 6. Bloom sunrise (hybrid): the leaf bloom rises as the sun behind one hill, on a deep wine tile.
func bloomSunrise() -> Icon {
    let h = (P(x: 38, y: 131), CGFloat(68)), gap: CGFloat = 2.4, bc = P(x: 59, y: 49.5)
    let ls = leaves(5, centre: bc, r0: 4.2, r1: 20.5, twist: 26, start: -26, sRight: 6.8, sLeft: 2.8, rho: 1.1)
    let cut: [(CGPath, P, P)] = ls.compactMap { l in
        let poly = clip(flatten(l.0)[0], keep: outside(h.0, h.1 + gap), along: onto(h.0, h.1 + gap))
        return poly.count > 2 ? (smooth(poly), l.1, l.2) : nil
    }
    let hill = circle(h.0, h.1)
    return Icon(key: "bloomsunrise", name: "Bloom sunrise",
        bg: { c in
            ground(c, [(0, 0x5A2138, 1), (1, 0x260D1C, 1)], lift: 0.07)
            paint(c, hill, [(0, 0xF0702C, 1), (1, 0xB63A12, 1)], from: P(x: 30, y: 62), to: P(x: 70, y: 96))
        },
        fg: { c in for (p, a, b2) in cut { paint(c, p, [(0, 0xFFB04A, 1), (0.6, 0xFFD58A, 1), (1, 0xFFE7B8, 1)], from: a, to: b2) } },
        mono: cut.map { $0.0 } + [hill], parts: cut.map { Part(path: $0.0, a: $0.1, b: $0.2, role: 0) })
}

// The four ideas that were killed (drawn only for the ideas sheet).
func killed() -> [Icon] {
    let warm: (CGContext) -> Void = { c in ground(c, [(0, 0xF58B45, 1), (0.5, 0xD9531F, 1), (1, 0xAE3610, 1)]) }
    let calyx = leaves(4, r0: 3.5, r1: 25, twist: 0, start: 45, sRight: 8.5, sLeft: 8.5)
    let fan = (0..<5).map { k -> CGPath in let t = -72 + CGFloat(k) * 36, o = P(x: 54, y: 66); return leaf(pol(6, t, o), pol(27, t, o), 4.6, 4.6, rho: 2) }
    let bars = (0..<4).map { k -> CGPath in let y = 58 + CGFloat(k) * 5.2, w = 34 - CGFloat(k) * 7; return roundedRect(CGRect(x: 54 - w / 2, y: y, width: w, height: 2.4), 1.2) }
    let half = smooth(arc(P(x: 36, y: 54), P(x: 72, y: 54), -17.99, n: 80))
    let tiles6 = (0..<6).map { k -> CGPath in
        let ctr = pol(15.5, CGFloat(k) * 60); var t = CGAffineTransform(translationX: ctr.x, y: ctr.y).rotated(by: CGFloat(k) * .pi / 3)
        return CGPath(roundedRect: CGRect(x: -5.6, y: -7.4, width: 11.2, height: 14.8), cornerWidth: 3.2, cornerHeight: 3.2, transform: &t)
    }
    func white(_ ps: [CGPath]) -> (CGContext) -> Void { { c in for p in ps { flat(c, p, 0xFFFFFF) } } }
    return [
        Icon(key: "k-calyx", name: "Four-leaf calyx", bg: warm, fg: white(calyx.map { $0.0 }), mono: []),
        Icon(key: "k-fan", name: "Petal fan on a horizon", bg: warm, fg: white(fan + [roundedRect(CGRect(x: 28, y: 70, width: 52, height: 3), 1.5)]), mono: []),
        Icon(key: "k-stripes", name: "Striped sun", bg: warm, fg: white([half] + bars), mono: []),
        Icon(key: "k-tiles", name: "Six-print rosette", bg: warm, fg: white(tiles6), mono: []),
    ]
}

// MARK: - Output

func layers(_ i: Icon, _ px: Int, crop: Bool) -> CGImage { canvas(px, crop: crop) { c in i.bg(c); i.fg(c) } }

func monoImage(_ i: Icon, _ px: Int = 432) -> CGImage {
    canvas(px) { c in for p in i.mono { c.addPath(p); c.setFillColor(rgb(0)); c.fillPath(using: .evenOdd) } }
}

func pathData(_ path: CGPath) -> String {
    var s = ""
    func f(_ p: P) -> String { String(format: "%.2f,%.2f", p.x, p.y) }
    path.applyWithBlock { e in
        let q = e.pointee.points
        switch e.pointee.type {
        case .moveToPoint: s += "M" + f(q[0])
        case .addLineToPoint: s += "L" + f(q[0])
        case .addQuadCurveToPoint: s += "Q" + f(q[0]) + " " + f(q[1])
        case .addCurveToPoint: s += "C" + f(q[0]) + " " + f(q[1]) + " " + f(q[2])
        case .closeSubpath: s += "Z"
        @unknown default: break
        }
    }
    return s
}

func monoXML(_ i: Icon) -> String {
    let paths = i.mono.map { """
            <path
                android:fillColor="#FF000000"
                android:fillType="evenOdd"
                android:pathData="\(pathData($0))" />
        """ }.joined(separator: "\n")
    return """
        <?xml version="1.0" encoding="utf-8"?>
        <!-- Themed icon layer, round 5 "\(i.name)". Generated by tools/icon3d/round5.swift. Do not edit by hand. -->
        <vector xmlns:android="http://schemas.android.com/apk/res/android"
            android:width="108dp"
            android:height="108dp"
            android:viewportWidth="108"
            android:viewportHeight="108">
        \(paths)
        </vector>

        """
}

func maskPath(_ name: String, _ r: CGRect) -> CGPath {
    let s = r.width, m = P(x: r.midX, y: r.midY)
    func lobes(_ n: Int, _ depth: CGFloat) -> CGPath {
        smooth((0..<360).map { k in
            let a = CGFloat(k) / 360 * 2 * .pi, rad = s / 2 * (1 - depth + depth * cos(CGFloat(n) * a))
            return P(x: m.x + rad * cos(a), y: m.y + rad * sin(a))
        })
    }
    switch name {
    case "circle": return CGPath(ellipseIn: r, transform: nil)
    case "squircle":
        return smooth((0..<360).map { k in
            let a = CGFloat(k) / 360 * 2 * .pi, e: CGFloat = 2.0 / 5.0
            return P(x: m.x + s / 2 * pow(abs(cos(a)), e) * (cos(a) < 0 ? -1 : 1), y: m.y + s / 2 * pow(abs(sin(a)), e) * (sin(a) < 0 ? -1 : 1))
        })
    case "rounded": return roundedRect(r, s * 0.22)
    case "square": return roundedRect(r, s * 0.04)
    case "teardrop":
        let p = CGMutablePath(), rad = s / 2
        p.move(to: P(x: r.maxX, y: r.minY + s * 0.08))
        p.addArc(tangent1End: P(x: r.maxX, y: r.maxY), tangent2End: P(x: r.minX, y: r.maxY), radius: rad)
        p.addArc(tangent1End: P(x: r.minX, y: r.maxY), tangent2End: P(x: r.minX, y: r.minY), radius: rad)
        p.addArc(tangent1End: P(x: r.minX, y: r.minY), tangent2End: P(x: r.maxX, y: r.minY), radius: rad)
        p.addArc(tangent1End: P(x: r.maxX, y: r.minY), tangent2End: P(x: r.maxX, y: r.maxY), radius: s * 0.08)
        p.closeSubpath(); return p
    case "flower": return lobes(6, 0.06)
    case "cookie": return lobes(12, 0.035)
    default: fatalError(name)
    }
}

func drawMasked(_ c: CGContext, _ img: CGImage, _ mask: String, _ r: CGRect, shadow: Bool = true) {
    c.saveGState()
    if shadow { c.setShadow(offset: CGSize(width: 0, height: -3), blur: 8, color: rgb(0x000000, 0.22)) }
    c.beginTransparencyLayer(auxiliaryInfo: nil)
    c.addPath(maskPath(mask, r)); c.clip()
    c.draw(img, in: r)
    c.endTransparencyLayer()
    c.restoreGState()
}

func wallpaper(_ c: CGContext, _ kind: Int, _ r: CGRect) {
    c.saveGState(); c.clip(to: r)
    func lin(_ s: [Stop]) { c.drawLinearGradient(gradient(s), start: P(x: r.minX, y: r.maxY), end: P(x: r.maxX, y: r.minY), options: []) }
    switch kind {
    case 0: lin([(0, 0xFFFFFF, 1), (1, 0xF1F1F1, 1)])
    case 1: lin([(0, 0x101114, 1), (1, 0x000000, 1)])
    default:
        lin([(0, 0x1FA2FF, 1), (0.5, 0xA64DFF, 1), (1, 0xFF7A59, 1)])
        let p = P(x: r.minX + r.width * 0.2, y: r.minY + r.height * 0.2)
        c.drawRadialGradient(gradient([(0, 0x38F0B0, 0.7), (1, 0x38F0B0, 0)]), startCenter: p, startRadius: 0, endCenter: p, endRadius: r.width * 0.4, options: [])
    }
    c.restoreGState()
}

let maskNames = ["circle", "squircle", "rounded", "square", "teardrop", "flower", "cookie"]

func themed(_ mono: CGImage, _ pair: (UInt32, UInt32)) -> CGImage {
    let t = makeCtx(432, 432), full = CGRect(x: 0, y: 0, width: 432, height: 432)
    t.setFillColor(rgb(pair.0)); t.fill(full)
    t.clip(to: full, mask: mono); t.setFillColor(rgb(pair.1)); t.fill(full)
    return t.makeImage()!.cropping(to: CGRect(x: 72, y: 72, width: 288, height: 288))!
}

/// Masks on white, black and a busy wallpaper at 192 px; themed tints; then 192, 96, 48 and 24 px.
func maskSheet(_ tile: CGImage, _ mono: CGImage) -> CGImage {
    let cell: CGFloat = 230, cols = CGFloat(maskNames.count), W = Int(cell * cols + 20), H = Int(cell * 3 + 250 + 150 + 30)
    let c = makeCtx(W, H)
    c.setFillColor(rgb(0x30323A)); c.fill(CGRect(x: 0, y: 0, width: W, height: H))
    for row in 0..<3 {
        let y = CGFloat(H) - 10 - cell * CGFloat(row + 1)
        wallpaper(c, row, CGRect(x: 10, y: y, width: cell * cols, height: cell))
        for (i, m) in maskNames.enumerated() { drawMasked(c, resized(tile, 384), m, CGRect(x: 10 + cell * CGFloat(i) + 19, y: y + 19, width: 192, height: 192)) }
    }
    let third = cell * cols / 3
    for k in 0..<3 {                                  // sizes, real pixels
        let band = CGRect(x: 10 + CGFloat(k) * third, y: 170, width: third, height: 240)
        wallpaper(c, k, band)
        var x = band.minX + 22
        for s in [192, 96, 48, 24] as [CGFloat] {
            drawMasked(c, resized(tile, Int(s)), k == 1 ? "circle" : "squircle", CGRect(x: x, y: band.midY - s / 2, width: s, height: s))
            x += s + 22
        }
    }
    let pairs: [(UInt32, UInt32)] = [(0xE8DEF8, 0x381E72), (0x3A3A3C, 0xF2F2F7), (0xFFDBCE, 0x380D00)]
    for (k, pair) in pairs.enumerated() {             // themed icon
        let band = CGRect(x: 10 + CGFloat(k) * third, y: 10, width: third, height: 150)
        wallpaper(c, k, band)
        var x = band.minX + 22
        for (s, mask) in [(108, "squircle"), (108, "circle"), (48, "circle"), (24, "circle")] as [(CGFloat, String)] {
            drawMasked(c, themed(mono, pair), mask, CGRect(x: x, y: band.midY - s / 2, width: s, height: s))
            x += s + 22
        }
    }
    return c.makeImage()!
}

func label(_ c: CGContext, _ s: String, cx: CGFloat, y: CGFloat, size: CGFloat, ink: UInt32, weight: NSFont.Weight = .regular) {
    let a = NSAttributedString(string: s, attributes: [.font: NSFont.systemFont(ofSize: size, weight: weight), .foregroundColor: NSColor(cgColor: rgb(ink))!])
    let line = CTLineCreateWithAttributedString(a)
    c.textPosition = P(x: cx - CGFloat(CTLineGetTypographicBounds(line, nil, nil, nil)) / 2, y: y)
    CTLineDraw(line, c)
}

/// A phone-like home screen: a 3 x 3 grid, our icon in the middle, eight neutral placeholders around it.
func homeScreen(_ c: CGContext, _ tile: CGImage, _ r: CGRect, dark: Bool, mask: String) {
    c.saveGState()
    c.addPath(roundedRect(r, 40)); c.clip()
    c.drawLinearGradient(gradient(dark ? [(0, 0x1B1C20, 1), (1, 0x050506, 1)] : [(0, 0xFAFAF9, 1), (1, 0xE9E8E6, 1)]),
                         start: P(x: r.minX, y: r.maxY), end: P(x: r.maxX, y: r.minY), options: [])
    c.restoreGState()
    let s: CGFloat = 86, gx = (r.width - 3 * s) / 4, gy = (r.height - 3 * (s + 22)) / 4
    let greys: [UInt32] = dark ? [0x3A3B40, 0x46474D, 0x33343A, 0x4C4D54, 0, 0x3F4046, 0x35363B, 0x48494F, 0x3C3D43]
                               : [0xD3D2CF, 0xC6C5C2, 0xDAD9D6, 0xBEBDBA, 0, 0xCDCCC9, 0xD7D6D3, 0xC2C1BE, 0xD0CFCC]
    for k in 0..<9 {
        let col = CGFloat(k % 3), row = CGFloat(k / 3)
        let box = CGRect(x: r.minX + gx + col * (s + gx), y: r.maxY - gy - s - row * (s + 22 + gy), width: s, height: s)
        if k == 4 { drawMasked(c, resized(tile, Int(s * 2)), mask, box) } else {
            c.addPath(maskPath(mask, box)); c.setFillColor(rgb(greys[k])); c.fillPath()
        }
        c.addPath(roundedRect(CGRect(x: box.midX - 26, y: box.minY - 17, width: 52, height: 7), 3.5))
        c.setFillColor(rgb(dark ? 0x4A4B51 : 0xC4C3C0, k == 4 ? 1 : 0.7)); c.fillPath()
    }
}

/// The sheet the owner picks from: the six, numbered; then each one on a light and on a dark home screen.
func pickSheet(_ tiles: [CGImage]) -> CGImage {
    let W = 2760, H = 1740, cell: CGFloat = 440
    let c = makeCtx(W, H)
    c.setFillColor(rgb(0xEDEDEC)); c.fill(CGRect(x: 0, y: 0, width: W, height: H))
    for (i, t) in tiles.enumerated() {
        let x = 60 + CGFloat(i) * cell
        drawMasked(c, t, "squircle", CGRect(x: x + 40, y: 1310, width: 360, height: 360))
        label(c, "\(i + 1)", cx: x + 220, y: 1196, size: 84, ink: 0x1D1B1A, weight: .bold)
        homeScreen(c, t, CGRect(x: x + 20, y: 620, width: 400, height: 500), dark: false, mask: "squircle")
        homeScreen(c, t, CGRect(x: x + 20, y: 70, width: 400, height: 500), dark: true, mask: "circle")
    }
    return c.makeImage()!
}

func ideasSheet(_ all: [Icon]) -> CGImage {
    let W = 5 * 300 + 40, H = 2 * 340 + 40
    let c = makeCtx(W, H)
    c.setFillColor(rgb(0xEDEDEC)); c.fill(CGRect(x: 0, y: 0, width: W, height: H))
    for (k, i) in all.enumerated() {
        let x = 20 + CGFloat(k % 5) * 300 + 30, y = CGFloat(H) - 20 - CGFloat(k / 5 + 1) * 340 + 70
        drawMasked(c, layers(i, 480, crop: true), "squircle", CGRect(x: x, y: y, width: 240, height: 240))
        label(c, "\(k + 1)  \(i.name)\(k >= 6 ? "  (killed)" : "")", cx: x + 120, y: y - 40, size: 20, ink: 0x1D1B1A, weight: .medium)
    }
    return c.makeImage()!
}

/// Largest distance (dp) from the centre of a foreground pixel with alpha over 0.5: must be 33 or less for a contained glyph.
func reach(_ fg: CGImage) -> CGFloat {
    let w = fg.width, c = makeCtx(w, w)
    c.draw(fg, in: CGRect(x: 0, y: 0, width: w, height: w))
    let d = c.data!.bindMemory(to: UInt8.self, capacity: w * w * 4)
    var far: CGFloat = 0
    for y in 0..<w { for x in 0..<w where d[(y * w + x) * 4 + 3] > 127 { far = max(far, hypot(CGFloat(x) + 0.5 - CGFloat(w) / 2, CGFloat(y) + 0.5 - CGFloat(w) / 2)) } }
    return far * 108 / CGFloat(w)
}

// MARK: - Colour systems (icons 1, 2, 4 and 6): any tile with any glyph

/// A tile. kind: solid (one flat colour), gradient, multi (three hues), neutral (white to light grey), dark.
/// One stop means a flat tile. `hill` is what icon 6 puts on it. `blobs` are soft spots of a third hue (multi tiles).
struct Tile { let name: String; let kind: String; let stops: [UInt32]; let lift: CGFloat; let hill: (UInt32, UInt32); let blobs: [(P, CGFloat, UInt32)] }

func T(_ name: String, _ kind: String, _ stops: [UInt32], lift: CGFloat = 0, hill: (UInt32, UInt32)? = nil, blobs: [(P, CGFloat, UInt32)] = []) -> Tile {
    let flatTile = stops.count == 1, quiet = kind == "neutral" || kind == "dark"
    let own: (UInt32, UInt32) = quiet ? (flatTile ? (0xD9531F, 0xD9531F) : (0xF0702C, 0xB63A12))
        : flatTile ? (mix(stops[0], 0x000000, 0.42), mix(stops[0], 0x000000, 0.42))
        : (mix(stops[stops.count / 2], 0x000000, 0.36), mix(stops[stops.count - 1], 0x000000, 0.50))
    return Tile(name: name, kind: kind, stops: stops, lift: lift, hill: hill ?? own, blobs: blobs)
}

let tileList: [Tile] = [
    // gradient: light at the top left, deep at the bottom right
    T("Persimmon", "gradient", [0xF58B45, 0xD9531F, 0xAE3610], lift: 0.10, hill: (0x7E2610, 0x581709)),
    T("Amber", "gradient", [0xFFC860, 0xF59C26, 0xD87210], lift: 0.10, hill: (0xC6521A, 0x99360F)),
    T("Coral", "gradient", [0xFF9C7C, 0xEE6248, 0xC53D2C], lift: 0.10, hill: (0x8C2530, 0x661621)),
    T("Ember", "gradient", [0xFFB23C, 0xEE5A24, 0xA31C3E], lift: 0.08),
    T("Dusk", "gradient", [0xF58A3C, 0xC8406A, 0x5C2C80], lift: 0.08),
    T("Blush", "gradient", [0xFFA3B8, 0xF0587F, 0xC02A5E], lift: 0.08),
    T("Orchid", "gradient", [0xDC86EA, 0x9152E2, 0x5630B0], lift: 0.08),
    T("Plum", "gradient", [0x9A4A8A, 0x6A2A6E, 0x3A1648], lift: 0.07, hill: (0xF2A0C0, 0xD86A9A)),
    T("Sky", "gradient", [0x86D2FF, 0x3F9CF2, 0x2466D4], lift: 0.08),
    T("Ocean", "gradient", [0x3CC3D0, 0x2A78DA, 0x2740A8], lift: 0.08),
    T("Teal", "gradient", [0x2FA39A, 0x127A76, 0x07524F], lift: 0.08, hill: (0xD6F1E7, 0x9FD6C6)),
    T("Meadow", "gradient", [0xA6DC6E, 0x43B060, 0x1E7A54], lift: 0.08),
    T("Forest", "gradient", [0x417C58, 0x25593E, 0x123524], lift: 0.07, hill: (0xECA640, 0xC47A1E)),
    T("Cocoa", "gradient", [0x8C5C46, 0x643C2B, 0x402319], lift: 0.07, hill: (0xF4B67E, 0xD98C50)),
    T("Wine", "gradient", [0x7A2E44, 0x4C1B2C, 0x2A1019], lift: 0.07, hill: (0xF0702C, 0xB63A12)),
    // solid: one flat colour, nothing else
    T("Flat Persimmon", "solid", [0xCC4A1E]), T("Flat Amber", "solid", [0xF5A623]), T("Flat Coral", "solid", [0xF0624A]),
    T("Flat Rose", "solid", [0xE8467C]), T("Flat Violet", "solid", [0x7A52E0]), T("Flat Blue", "solid", [0x2F6BEA]),
    T("Flat Sky", "solid", [0x38A3EE]), T("Flat Teal", "solid", [0x119C94]), T("Flat Green", "solid", [0x2E9E5B]),
    T("Flat Wine", "solid", [0x5C2036], hill: (0xD9531F, 0xD9531F)),
    // multi: three hues in one tile
    T("Aurora", "multi", [0x35C6A0, 0x2C8FD8, 0x6A4FD8], blobs: [(P(x: 30, y: 30), 40, 0x7BE495), (P(x: 86, y: 80), 42, 0x8A5CF0)]),
    T("Sorbet", "multi", [0xFFC24A, 0xF5683C, 0xD43A8C], blobs: [(P(x: 84, y: 30), 36, 0xFF8A5C), (P(x: 28, y: 84), 40, 0xE8457A)]),
    T("Nebula", "multi", [0x3F6FE8, 0x7A4FE0, 0xD8459A], blobs: [(P(x: 28, y: 28), 38, 0x38B6F0), (P(x: 84, y: 84), 40, 0xF06A8C)]),
    // neutral
    T("White", "neutral", [0xFFFFFF]), T("Paper", "neutral", [0xF6EEE3]), T("Mist", "neutral", [0xECEEF1]),
    T("Cream", "neutral", [0xFFFEFB, 0xFBF1E6, 0xF4E1CF], hill: (0xF0702C, 0xC8481A)),
    // dark
    T("Ink", "dark", [0x3C3533, 0x201C1B, 0x0F0D0C], lift: 0.06), T("Black", "dark", [0x0B0B0C]),
    T("Midnight", "dark", [0x27335C, 0x151C36, 0x090C1A], lift: 0.06),
    // made for icon 6 on white and on black: each tile carries a hill tuned to it (they are plain white or black tiles for the other icons)
    T("Porcelain", "neutral", [0xFFFFFF, 0xFBF8F5, 0xF1ECE6], hill: (0x8A2F45, 0x5A1B2D)),          // wine hill
    T("Linen", "neutral", [0xFCF8F3, 0xF5EDE3, 0xEBDFD2], hill: (0xFFCDAE, 0xF3A57C)),              // soft apricot hill
    T("Chalk", "neutral", [0xFAF9F7, 0xF1EFEC, 0xE6E3DF], hill: (0x38302D, 0x191413)),              // ink hill
    T("Day", "neutral", [0xFFFFFF, 0xFAF6F1, 0xF0E9E1], hill: (0xF0702C, 0xC2441A)),                // persimmon hill, pairs with Night
    T("Onyx", "dark", [0x241D1B, 0x141010, 0x080606], lift: 0.05, hill: (0xA5341A, 0x57170A)),      // deep ember hill
    T("Jet", "dark", [0x000000], hill: (0xCC3C22, 0x7A1810)),                                       // red ember hill on pure black
    T("Coal", "dark", [0x2A1C20, 0x170E11, 0x090506], lift: 0.05, hill: (0x8E2F4E, 0x461427)),      // wine hill
    T("Night", "dark", [0x221B19, 0x130F0E, 0x070505], lift: 0.05, hill: (0xF0702C, 0xC2441A)),     // the same persimmon hill as Day
]

func drawTile(_ c: CGContext, _ t: Tile, hill: Bool) {
    if t.stops.count == 1 { c.setFillColor(rgb(t.stops[0])); c.fill(CGRect(x: 0, y: 0, width: 108, height: 108)) } else {
        ground(c, t.stops.enumerated().map { (CGFloat($0.offset) / CGFloat(t.stops.count - 1), $0.element, 1) }, lift: t.lift)
    }
    for b in t.blobs { c.drawRadialGradient(gradient([(0, b.2, 0.8), (1, b.2, 0)]), startCenter: b.0, startRadius: 0, endCenter: b.0, endRadius: b.1, options: []) }
    if hill { paint(c, circle(P(x: 38, y: 131), 68), [(0, t.hill.0, 1), (1, t.hill.1, 1)], from: P(x: 30, y: 62), to: P(x: 70, y: 96)) }
}

/// One-colour soft glyphs: (deep end, light end). The deep end sits at a leaf's root or a peak's foot.
let solids: [String: (UInt32, UInt32)] = [
    "White": (0xF4ECE6, 0xFFFFFF), "Cream": (0xFFDDAA, 0xFFF3DA), "Amber": (0xFF9A28, 0xFFD071),
    "Persimmon": (0xB63A12, 0xF2742E), "Ink": (0x1C110E, 0x3B221B),
    // tuned for white tiles (deep enough to read) and for black tiles (light enough to glow)
    "Ember": (0x9C2E0C, 0xDC5218), "Wine": (0x4E1829, 0x8A3050), "Rosehip": (0xB8264A, 0xEE6630),
    "Amber glow": (0xFFA930, 0xFFE9BC), "Flame": (0xF0662A, 0xFFC96E), "Rose glow": (0xEA4E80, 0xFFC2D0),
]
/// Flat glyphs: one colour, no gradient.
let flats: [(String, UInt32)] = [("Flat White", 0xFFFFFF), ("Flat Cream", 0xFFF1D6), ("Flat Amber", 0xFFB627), ("Flat Persimmon", 0xCC4A1E), ("Flat Ink", 0x1F1513)]

/// Multicolour palettes. five: the leaves of icons 1 and 6. seven: the blades of icon 2, in order round the circle.
/// three: peak, hill, sun of icon 4.
struct Pal { let name: String; let five: [UInt32]; let seven: [UInt32]; let three: [UInt32] }
let pals: [Pal] = [
    Pal(name: "Warm", five: [0xFFBD3A, 0xFF8F38, 0xEC6230, 0xE8504E, 0xF27896], seven: [0xFFBD3A, 0xFF9C3A, 0xF87F38, 0xEC6230, 0xEA5552, 0xF27896, 0xFFA277], three: [0xEC6230, 0xFFA277, 0xFFBD3A]),
    Pal(name: "Citrus", five: [0xFFD23F, 0xFFA62B, 0xFF7A1A, 0xF2542D, 0xA6CE39], seven: [0xFFE066, 0xFFD23F, 0xFFB62B, 0xFF8F1F, 0xF2642D, 0xD9E05A, 0xA6CE39], three: [0xFF8F1F, 0xA6CE39, 0xFFD23F]),
    Pal(name: "Garden", five: [0x3FAE5E, 0xA6CE39, 0xF2C230, 0xF28A2E, 0xE0507A], seven: [0x3FAE5E, 0x8CC63F, 0xD7D23A, 0xF2B230, 0xF28A2E, 0xE4572E, 0xD8558A], three: [0x2E9E5B, 0x8CC63F, 0xF2C230]),
    Pal(name: "Dusk", five: [0xFFB03A, 0xF26B3A, 0xD9456B, 0x9A45B0, 0x4F62D8], seven: [0xFFB03A, 0xF78A3A, 0xEE5F48, 0xD9456B, 0xB044A0, 0x7550C8, 0x4F6FE0], three: [0x7550C8, 0xD9456B, 0xFFB03A]),
    Pal(name: "Candy", five: [0xFF6FA5, 0xFFA25A, 0xFFD15C, 0x5FD0B4, 0x8F9BFF], seven: [0xFF6FA5, 0xFF9670, 0xFFC15C, 0xC9E27A, 0x6FD8C4, 0x7FB2FF, 0xC596FF], three: [0x8F9BFF, 0xFF8FB5, 0xFFD15C]),
    Pal(name: "Spectrum", five: [0xF5453D, 0xFBB02D, 0x43A857, 0x2F9BE0, 0x9B51D6], seven: [0xF5453D, 0xFB8C1E, 0xFBC02D, 0x43A857, 0x2FA9D6, 0x4F6FE0, 0xB04CC8], three: [0x2F7FE0, 0x43A857, 0xFBC02D]),
]
/// Icon 6 only: five leaf hues over a part of the colour wheel (amber round through red and violet to blue), uneven steps,
/// no green and no pure yellow. One is tuned deep for white tiles, one light for black tiles. The hill keeps the persimmon.
let bloomPals: [(String, [UInt32])] = [
    ("Daybreak", [0xF29A12, 0xE2452A, 0xC62C74, 0x7440BE, 0x1D86B8]),
    ("Afterglow", [0xFFBE45, 0xFF7B4F, 0xFF6C9E, 0xB48CF8, 0x56C4E6]),
]
let comboIcons = [1, 2, 4, 6]

/// (name, kind) with kind soft | flat | tonal | multi.
func glyphList(_ n: Int) -> [(String, String)] {
    let multi = pals.map { ($0.name, "multi") }, flat = flats.map { ($0.0, "flat") }, tonal = [("Tint", "tonal"), ("Shade", "tonal")]
    if n == 2 { return multi + [("Glow", "multi"), ("Amber", "soft"), ("Persimmon", "soft")] + flat + tonal }
    return ["White", "Cream", "Amber", "Persimmon", "Ink", "Sunset", "Ember", "Wine", "Rosehip", "Amber glow", "Flame", "Rose glow"].map { ($0, "soft") } + flat + tonal + multi + (n == 6 ? bloomPals.map { ($0.0, "multi") } : [])
}
func glyphNames(_ n: Int) -> [String] { glyphList(n).map { $0.0 } }

func drawGlyph(_ c: CGContext, _ n: Int, _ icon: Icon, _ g: String) {
    let parts = icon.parts
    func two(_ p: Part, _ a: UInt32, _ b: UInt32, alpha: CGFloat = 1, blend: CGBlendMode = .normal) { paint(c, p.path, [(0, a, 1), (1, b, 1)], from: p.a, to: p.b, alpha: alpha, blend: blend) }
    if let f = flats.first(where: { $0.0 == g }) {            // flat: one colour; icon 2 uses its themed shape, where blades do not stack
        if n == 2 { for p in icon.mono { flat(c, scaled(p, 1.16), f.1) } } else { for p in parts { flat(c, p.path, f.1, alpha: n == 4 && p.role == 0 ? 0.72 : 1) } }
        return
    }
    if g == "Tint" || g == "Shade" {                           // tonal: white or ink at part strength, so the tile's own hue shows through
        let tint = g == "Tint", col: UInt32 = tint ? 0xFFFFFF : 0x160F0D
        c.beginTransparencyLayer(auxiliaryInfo: nil)
        for p in parts {
            let a: CGFloat = n == 2 ? (tint ? 0.5 : 0.45) : n == 4 ? (p.role == 0 ? (tint ? 0.38 : 0.26) : (tint ? 0.74 : 0.5)) : (tint ? 0.68 : 0.46)
            flat(c, p.path, col, alpha: a)
        }
        c.endTransparencyLayer()
        return
    }
    if n == 6, let pal = bloomPals.first(where: { $0.0 == g }) {
        for (i, p) in parts.enumerated() { let h = pal.1[i % 5]; two(p, mix(h, 0xFFFFFF, 0.24), h) }
        return
    }
    if let pal = pals.first(where: { $0.name == g }) {         // multicolour: every part its own hue
        if n == 2 {
            c.beginTransparencyLayer(auxiliaryInfo: nil)
            for (i, p) in parts.enumerated() { two(p, mix(pal.seven[i], 0xFFFFFF, 0.25), pal.seven[i], blend: .multiply) }
            c.endTransparencyLayer()
        } else if n == 4 {
            for p in parts { let h = pal.three[p.role == 1 ? 0 : p.role == 0 ? 1 : 2]; two(p, mix(h, 0xFFFFFF, p.role == 1 ? 0.16 : 0), h, alpha: p.role == 0 ? 0.95 : 1) }
        } else {
            for (i, p) in parts.enumerated() { let h = pal.five[i % 5]; two(p, mix(h, 0xFFFFFF, 0.30), h) }
        }
        return
    }
    if n == 2 {                 // seven blades in one hue family; the overlaps are baked into the layer
        let glow: [UInt32] = [0xFFB02E, 0xF98A2A, 0xEE6A24, 0xD9501F, 0xD4405A, 0xE85C86, 0xF58A5E]
        c.beginTransparencyLayer(auxiliaryInfo: nil)
        for (i, p) in parts.enumerated() {
            switch g {
            case "Glow": two(p, glow[i], mix(glow[i], 0xFFFFFF, 0.12), blend: i == 0 ? .normal : .screen)
            case "Amber": two(p, 0xFFE3A0, 0xFFC24A, blend: .multiply)
            default: two(p, 0xF9AE8C, 0xF4875A, blend: .multiply)
            }
        }
        c.endTransparencyLayer()
        return
    }
    if n == 4 {                 // roles: 0 hill, 1 peak, 2 sun
        for p in parts {
            if g == "Sunset" {
                switch p.role { case 0: two(p, 0xFFC062, 0xFF9A28, alpha: 0.95); case 1: two(p, 0xFFF6E4, 0xFFE2B4); default: two(p, 0xFFD071, 0xFFD071) }
            } else {
                let (deep, light) = solids[g]!
                switch p.role { case 0: two(p, light, mix(light, deep, 0.6), alpha: 0.8); case 1: two(p, light, mix(light, deep, 0.45)); default: two(p, light, light) }
            }
        }
        return
    }
    for p in parts {            // icons 1 and 6: leaves, root to tip
        if g == "Sunset" { paint(c, p.path, [(0, 0xD9501F, 1), (0.55, 0xFF9A3C, 1), (1, 0xFFD88A, 1)], from: p.a, to: p.b) } else {
            let (deep, light) = solids[g]!
            paint(c, p.path, [(0, deep, 1), (0.6, light, 1), (1, light, 1)], from: p.a, to: p.b)
        }
    }
}

func rgba(_ img: CGImage) -> [UInt8] {
    let c = makeCtx(img.width, img.height)
    c.draw(img, in: CGRect(x: 0, y: 0, width: img.width, height: img.height))
    return Array(UnsafeBufferPointer(start: c.data!.bindMemory(to: UInt8.self, capacity: img.width * img.height * 4), count: img.width * img.height * 4))
}

let lumTable: [Double] = (0..<256).map { let u = Double($0) / 255; return u <= 0.03928 ? u / 12.92 : pow((u + 0.055) / 1.055, 2.4) }

/// Mean WCAG-style ratio, pixel by pixel, between the glyph as seen (over the tile) and the tile under it,
/// inside the 72 dp the launcher shows. Pixel by pixel so that a many-coloured glyph is judged fairly.
func contrast(_ tile: [UInt8], _ glyph: [UInt8], _ w: Int) -> Double {
    var sum = 0.0, n = 0.0
    for y in (w / 6)..<(w * 5 / 6) { for x in (w / 6)..<(w * 5 / 6) {
        let i = (y * w + x) * 4, a = Double(glyph[i + 3]) / 255
        if a < 0.25 { continue }
        var lg = 0.0, lt = 0.0
        for (k, wgt) in [0.2126, 0.7152, 0.0722].enumerated() {
            let tv = Double(tile[i + k]), seen = min(255, Double(glyph[i + k]) + tv * (1 - a))
            lg += wgt * lumTable[Int(seen)]; lt += wgt * lumTable[Int(tv)]
        }
        sum += (max(lg, lt) + 0.05) / (min(lg, lt) + 0.05); n += 1
    } }
    return n > 0 ? sum / n : 1
}

func meanHex(_ px: [UInt8], _ w: Int) -> String {
    var s = [0, 0, 0], n = 0
    for y in (w / 6)..<(w * 5 / 6) { for x in (w / 6)..<(w * 5 / 6) { let i = (y * w + x) * 4; for k in 0..<3 { s[k] += Int(px[i + k]) }; n += 1 } }
    return String(format: "#%02X%02X%02X", s[0] / n, s[1] / n, s[2] / n)
}

/// The centre two thirds of a background layer with a foreground layer on it.
func compose(_ bg: CGImage, _ fg: CGImage, _ px: Int) -> CGImage {
    let c = makeCtx(px, px), r = CGRect(x: -CGFloat(px) / 4, y: -CGFloat(px) / 4, width: CGFloat(px) * 1.5, height: CGFloat(px) * 1.5)
    c.draw(bg, in: r); c.draw(fg, in: r)
    return c.makeImage()!
}

/// Writes every tile and glyph layer, the contrast of every pair (combos.json) and look sheets (12 tiles a sheet) per icon.
func combos(_ out: String, _ six: [Icon], px: Int = 432) {
    var json = "{\n"
    for (k, n) in comboIcons.enumerated() {
        let icon = six[n - 1], list = glyphList(n), names = list.map { $0.0 }, hill = n == 6
        let bgs = tileList.map { t in canvas(px) { drawTile($0, t, hill: hill) } }
        let fgs = names.map { g in canvas(px) { drawGlyph($0, n, icon, g) } }
        for (t, img) in zip(tileList, bgs) { savePNG(img, "\(out)/tile-\(hill ? "hill" : "plain")-\(t.name).png") }
        for (g, img) in zip(names, fgs) { savePNG(img, "\(out)/glyph-\(n)-\(g).png") }
        savePNG(monoImage(icon, px), "\(out)/mono-\(n).png")
        let tp = bgs.map(rgba), gp = fgs.map(rgba)
        var rows: [String] = [], ratios: [[Double]] = []
        for i in 0..<tileList.count {
            ratios.append((0..<names.count).map { contrast(tp[i], gp[$0], px) })
            rows.append("      \"\(tileList[i].name)\": { \(zip(names, ratios[i]).map { String(format: "\"%@\": %.2f", $0.0, $0.1) }.joined(separator: ", ")) }")
        }
        let cell: CGFloat = 104, rowH: CGFloat = 126, per = 12
        for (sheetNo, start) in stride(from: 0, to: tileList.count, by: per).enumerated() {
            let chunk = Array(start..<min(start + per, tileList.count))
            let W = Int(cell * CGFloat(names.count) + 130), H = Int(rowH * CGFloat(chunk.count) + 44)
            let c = makeCtx(W, H)
            c.setFillColor(rgb(0xEDEDEC)); c.fill(CGRect(x: 0, y: 0, width: W, height: H))
            for (j, g) in names.enumerated() { label(c, g.replacingOccurrences(of: "Flat ", with: "F."), cx: 130 + cell * CGFloat(j) + 46, y: CGFloat(H) - 28, size: 14, ink: 0x1D1B1A, weight: .semibold) }
            for (r, i) in chunk.enumerated() {
                let y = CGFloat(H) - 44 - rowH * CGFloat(r + 1)
                label(c, tileList[i].name, cx: 65, y: y + 62, size: 14, ink: 0x1D1B1A, weight: .semibold)
                for j in 0..<names.count {
                    drawMasked(c, compose(bgs[i], fgs[j], 184), "squircle", CGRect(x: 130 + cell * CGFloat(j), y: y + 26, width: 92, height: 92))
                    label(c, String(format: "%.1f", ratios[i][j]), cx: 130 + cell * CGFloat(j) + 46, y: y + 8, size: 12, ink: ratios[i][j] < 3 ? 0xC0261C : 0x5E5651, weight: ratios[i][j] < 3 ? .bold : .regular)
                }
            }
            savePNG(c.makeImage()!, "\(out)/sheet-\(n)-\(sheetNo + 1).png")
        }
        json += "  \"\(n)\": {\n    \"name\": \"\(icon.name)\",\n    \"tileSet\": \"\(hill ? "hill" : "plain")\",\n"
        json += "    \"tiles\": [\(zip(tileList, tp).map { "{\"name\": \"\($0.0.name)\", \"kind\": \"\($0.0.kind)\", \"flat\": \($0.0.stops.count == 1), \"hex\": \"\(meanHex($0.1, px))\"}" }.joined(separator: ", "))],\n"
        json += "    \"glyphs\": [\(list.map { "{\"name\": \"\($0.0)\", \"kind\": \"\($0.1)\"}" }.joined(separator: ", "))],\n"
        json += "    \"contrast\": {\n\(rows.joined(separator: ",\n"))\n    }\n  }\(k == comboIcons.count - 1 ? "" : ",")\n"
    }
    json += "}\n"
    try! json.write(toFile: "\(out)/combos.json", atomically: true, encoding: .utf8)
}

/// One tile with one glyph, as the files apply.sh needs.
func pair(_ n: Int, _ tile: String, _ glyph: String, _ out: String, _ six: [Icon]) {
    guard comboIcons.contains(n), let t = tileList.first(where: { $0.name.lowercased() == tile.lowercased() }),
          let g = glyphNames(n).first(where: { $0.lowercased() == glyph.lowercased() }) else {
        print("unknown pair. icons: 1 2 4 6. tiles: \(tileList.map { $0.name }.joined(separator: ", ")). glyphs: \(comboIcons.contains(n) ? glyphNames(n).joined(separator: ", ") : "-")")
        exit(2)
    }
    let icon = six[n - 1]
    let tileImg = canvas(1024, crop: true) { drawTile($0, t, hill: n == 6); drawGlyph($0, n, icon, g) }
    let store = makeCtx(512, 512)
    store.draw(resized(tileImg, 512), in: CGRect(x: 0, y: 0, width: 512, height: 512))
    savePNG(canvas(432) { drawTile($0, t, hill: n == 6) }, "\(out)/bg.png")
    savePNG(canvas(432) { drawGlyph($0, n, icon, g) }, "\(out)/fg.png")
    savePNG(store.makeImage()!, "\(out)/512.png")
    savePNG(maskSheet(tileImg, monoImage(icon)), "\(out)/masks.png")
    print("icon \(n) / tile \(t.name) / glyph \(g)")
}

// MARK: - Brand kit for the final icon (icon 6, Bloom sunrise: tile Ink, glyph Afterglow)

enum Brand {
    static let icon = 6, tile = "Ink", glyph = "Afterglow"
    static let persimmon: UInt32 = 0xCC4A1E, light: UInt32 = 0xF58B45, deep: UInt32 = 0xAE3610, onLight: UInt32 = 0xA83E12
    static let ink: UInt32 = 0x1D1B1A, ink2: UInt32 = 0x4C4744, paper: UInt32 = 0xFCFAF8, cream: UInt32 = 0xFFF3E4
    static let night: UInt32 = 0x141312, onDark: UInt32 = 0xE7E2DF, accentOnDark: UInt32 = 0xFFB599
}

/// Draws left-aligned system text with its baseline at y and returns its width. `draw: false` only measures.
@discardableResult
func text(_ c: CGContext, _ s: String, x: CGFloat, y: CGFloat, size: CGFloat, ink: UInt32, weight: NSFont.Weight = .regular, kern: CGFloat = 0, draw: Bool = true) -> CGFloat {
    let a = NSAttributedString(string: s, attributes: [.font: NSFont.systemFont(ofSize: size, weight: weight), .foregroundColor: NSColor(cgColor: rgb(ink))!, .kern: kern])
    let line = CTLineCreateWithAttributedString(a)
    if draw { c.textPosition = P(x: x, y: y); CTLineDraw(line, c) }
    return CGFloat(CTLineGetTypographicBounds(line, nil, nil, nil))
}

func fill(_ c: CGContext, _ r: CGRect, _ hex: UInt32, radius: CGFloat = 0) { c.setFillColor(rgb(hex)); c.addPath(roundedRect(r, radius)); c.fillPath() }

/// PNG without an alpha channel (the store feature graphic must be 24-bit).
func saveOpaque(_ img: CGImage, _ path: String) {
    let c = CGContext(data: nil, width: img.width, height: img.height, bitsPerComponent: 8, bytesPerRow: img.width * 4, space: sRGB, bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)!
    c.draw(img, in: CGRect(x: 0, y: 0, width: img.width, height: img.height))
    let d = CGImageDestinationCreateWithURL(URL(fileURLWithPath: path) as CFURL, "public.png" as CFString, 1, nil)!
    CGImageDestinationAddImage(d, c.makeImage()!, nil); CGImageDestinationFinalize(d)
}

/// A drawn stand-in for a photograph: a sky, a sun and two hills in one of eight colour moods. No real photo is used anywhere.
func syntheticPhoto(_ c: CGContext, _ r: CGRect, _ k: Int, radius: CGFloat) {
    let moods: [(UInt32, UInt32, UInt32, UInt32, UInt32)] = [       // sky top, sky bottom, sun, far hill, near hill
        (0xFFD9A0, 0xF58B45, 0xFFF3DA, 0xB8431A, 0x6E2410), (0xBFE3F2, 0xF6E7C8, 0xFFFFFF, 0x6FA58A, 0x2E6B52),
        (0x2B2F5A, 0xD9668A, 0xFFD08A, 0x5A2A5E, 0x24143A), (0xF7E7B0, 0xF2B95A, 0xFFFFFF, 0xC98A2E, 0x7A4F18),
        (0xCDE8D4, 0x8CC7B0, 0xFFF6D8, 0x3F8F7A, 0x1F5A52), (0xFFC9C0, 0xF08A7A, 0xFFF0E0, 0xA8483E, 0x5E2028),
        (0xDCE6F5, 0xA9BDE0, 0xFFFFFF, 0x5F78A8, 0x2F426E), (0x3A2A22, 0xCC4A1E, 0xFFC56B, 0x7A2A12, 0x2A120C),
    ]
    let m = moods[k % moods.count], h = r.height, w = r.width
    c.saveGState()
    c.addPath(roundedRect(r, radius)); c.clip()
    c.drawLinearGradient(gradient([(0, m.0, 1), (1, m.1, 1)]), start: P(x: r.minX, y: r.maxY), end: P(x: r.minX, y: r.minY + h * 0.25), options: [.drawsAfterEndLocation])
    let jitter = CGFloat((k * 37) % 40) / 100
    c.setFillColor(rgb(m.2)); c.fillEllipse(in: CGRect(x: r.minX + w * (0.2 + jitter), y: r.minY + h * (0.5 + jitter * 0.4), width: w * 0.2, height: w * 0.2))
    c.setFillColor(rgb(m.3)); c.fillEllipse(in: CGRect(x: r.minX - w * 0.5 + w * jitter, y: r.minY - h * 0.75, width: w * 1.5, height: h * 1.2))
    c.setFillColor(rgb(m.4)); c.fillEllipse(in: CGRect(x: r.minX + w * (0.25 - jitter), y: r.minY - h * 0.95, width: w * 1.6, height: h * 1.25))
    c.restoreGState()
}

final class Kit {
    let icon: Icon, tile: Tile, name: String, out: String, big: CGImage
    let tagline = "Your photos stay here."
    init(_ six: [Icon], name: String, out: String) {
        let i = six[Brand.icon - 1], t = tileList.first { $0.name == Brand.tile }!
        icon = i; tile = t; self.name = name; self.out = out
        big = canvas(1024, crop: true) { drawTile($0, t, hill: Brand.icon == 6); drawGlyph($0, Brand.icon, i, Brand.glyph) }
    }
    func ctx(_ w: Int, _ h: Int, _ bg: UInt32?) -> CGContext {
        let c = makeCtx(w, h)
        if let bg = bg { c.setFillColor(rgb(bg)); c.fill(CGRect(x: 0, y: 0, width: w, height: h)) }
        return c
    }
    /// The icon as a squircle.
    func mark(_ c: CGContext, _ r: CGRect, shadow: Bool = false) { drawMasked(c, r.width >= 512 ? big : resized(big, Int(r.width) * 2), "squircle", r, shadow: shadow) }
    /// The 72 dp window of the adaptive icon, as the rounded square the mark and the site draw.
    static let window = CGRect(x: 18, y: 18, width: 72, height: 72)
    static let windowRadius: CGFloat = 16.5

    /// The glyph alone, in one colour (same paths as the themed icon). `r` is the 72 dp window. The hill of icon 6 runs past the window, so
    /// the glyph is cut to the window's own rounded square.
    func glyph(_ c: CGContext, _ r: CGRect, _ ink: UInt32) {
        c.saveGState()
        c.translateBy(x: r.minX, y: r.maxY); c.scaleBy(x: r.width / 72, y: -r.width / 72); c.translateBy(x: -18, y: -18)
        c.addPath(roundedRect(Kit.window, Kit.windowRadius)); c.clip()
        for p in icon.mono { c.addPath(p) }
        c.setFillColor(rgb(ink)); c.fillPath(using: .evenOdd)
        c.restoreGState()
    }
    func wordWidth(_ size: CGFloat) -> CGFloat { text(makeCtx(4, 4), name, x: 0, y: 0, size: size, ink: 0, weight: .semibold, kern: -size * 0.02, draw: false) }
    func word(_ c: CGContext, x: CGFloat, y: CGFloat, size: CGFloat, ink: UInt32) { text(c, name, x: x, y: y, size: size, ink: ink, weight: .semibold, kern: -size * 0.02) }

    func lockup(horizontal: Bool, dark: Bool, mono: Bool) -> CGImage {
        let m: CGFloat = 240, size: CGFloat = horizontal ? 150 : 120, pad: CGFloat = 70, ww = wordWidth(size)
        let W = horizontal ? pad * 2 + m + 56 + ww : pad * 2 + max(m, ww), H = horizontal ? pad * 2 + m : pad * 2 + m + 150
        let c = ctx(Int(W), Int(H), dark ? Brand.night : Brand.paper), ink = dark ? Brand.onDark : Brand.ink
        let box = horizontal ? CGRect(x: pad, y: pad, width: m, height: m) : CGRect(x: (W - m) / 2, y: H - pad - m, width: m, height: m)
        // Icon 1's leaves sit inside the window with room round them, so the glyph is drawn larger; icon 6 fills its window (the hill) and is drawn at the tile's size.
        let grow = Brand.icon == 6 ? 0 : m * 0.12
        if mono { glyph(c, box.insetBy(dx: -grow, dy: -grow), ink) } else { mark(c, box) }
        if horizontal { word(c, x: pad + m + 56, y: pad + m / 2 - size * 0.34, size: size, ink: ink) } else { word(c, x: (W - ww) / 2, y: pad + 6, size: size, ink: ink) }
        return c.makeImage()!
    }

    /// A screen of the app, drawn: 0 is the grid, 1 is one photo open. Synthetic pictures only, no device frame.
    func screen(_ c: CGContext, _ r: CGRect, _ kind: Int) {
        c.saveGState()
        c.setShadow(offset: CGSize(width: 0, height: -8), blur: 30, color: rgb(0x5A1E08, 0.28))
        fill(c, r, kind == 0 ? Brand.paper : 0x0E0D0C, radius: r.width * 0.09)
        c.restoreGState()
        c.saveGState(); c.addPath(roundedRect(r, r.width * 0.09)); c.clip()
        let u = r.width / 100
        if kind == 0 {
            text(c, name, x: r.minX + 7 * u, y: r.maxY - 17 * u, size: 8.5 * u, ink: Brand.ink, weight: .semibold)
            fill(c, CGRect(x: r.maxX - 15 * u, y: r.maxY - 17.5 * u, width: 8 * u, height: 8 * u), 0xE4E1DE, radius: 4 * u)
            text(c, "Today", x: r.minX + 7 * u, y: r.maxY - 29 * u, size: 4.6 * u, ink: Brand.ink2, weight: .medium)
            let cell = (100 - 14 - 4) * u / 3
            for k in 0..<15 { syntheticPhoto(c, CGRect(x: r.minX + 7 * u + CGFloat(k % 3) * (cell + 2 * u), y: r.maxY - 33 * u - cell - CGFloat(k / 3) * (cell + 2 * u), width: cell, height: cell), k * 3 + 1, radius: 2.2 * u) }
            fill(c, CGRect(x: r.minX, y: r.minY, width: r.width, height: 20 * u), 0xF6F3F1)
            fill(c, CGRect(x: r.minX + 12 * u, y: r.minY + 6 * u, width: 22 * u, height: 9 * u), 0xF6DED5, radius: 4.5 * u)
            for k in 0..<3 { fill(c, CGRect(x: r.minX + (19 + CGFloat(k) * 28) * u, y: r.minY + 8 * u, width: 8 * u, height: 5 * u), k == 0 ? Brand.onLight : 0x99918D, radius: 2.5 * u) }
        } else {
            syntheticPhoto(c, CGRect(x: r.minX, y: r.minY + 46 * u, width: r.width, height: 112 * u), 0, radius: 0)
            for k in 0..<5 { syntheticPhoto(c, CGRect(x: r.minX + (5 + CGFloat(k) * 18.5) * u, y: r.minY + 17 * u, width: 16 * u, height: 16 * u), k + 2, radius: 2 * u) }
            c.setStrokeColor(rgb(0xFFFFFF)); c.setLineWidth(0.9 * u); c.addPath(roundedRect(CGRect(x: r.minX + 4.2 * u, y: r.minY + 16.2 * u, width: 17.6 * u, height: 17.6 * u), 2.6 * u)); c.strokePath()
            for k in 0..<4 { fill(c, CGRect(x: r.minX + (14 + CGFloat(k) * 21) * u, y: r.minY + 6 * u, width: 9 * u, height: 4 * u), 0x4C4744, radius: 2 * u) }
        }
        c.restoreGState()
    }

    /// One layout for every promotional image: icon, name and line on the left, two drawn screens on the right.
    func promo(_ W: Int, _ H: Int, screens: Bool = true) -> CGImage {
        let c = ctx(W, H, nil), w = CGFloat(W), h = CGFloat(H), square = W == H
        c.drawLinearGradient(gradient([(0, 0xFFF8EE, 1), (1, 0xFFE2C8, 1)]), start: P(x: 0, y: h), end: P(x: w, y: 0), options: [])
        let m = square ? h * 0.25 : h * 0.34, x = square ? (w - m) / 2 : w * 0.07, size = square ? h * 0.095 : h * 0.15
        if square {
            if screens { screen(c, CGRect(x: w * 0.10, y: h * 0.40 - w * 0.76, width: w * 0.36, height: w * 0.76), 0); screen(c, CGRect(x: w * 0.54, y: h * 0.35 - w * 0.76, width: w * 0.36, height: w * 0.76), 1) }
            mark(c, CGRect(x: x, y: h * 0.69, width: m, height: m), shadow: true)
            word(c, x: (w - wordWidth(size)) / 2, y: h * 0.69 - size * 1.15, size: size, ink: Brand.ink)
            let tw = text(c, tagline, x: 0, y: 0, size: size * 0.36, ink: 0, weight: .medium, draw: false)
            text(c, tagline, x: (w - tw) / 2, y: h * 0.69 - size * 1.75, size: size * 0.36, ink: Brand.onLight, weight: .medium)
        } else if !screens {            // a banner: the mark, then the name and the line beside it
            let bm = h * 0.56, bs = h * 0.34
            mark(c, CGRect(x: w * 0.06, y: (h - bm) / 2, width: bm, height: bm), shadow: true)
            word(c, x: w * 0.06 + bm * 1.22, y: h * 0.47, size: bs, ink: Brand.ink)
            text(c, tagline, x: w * 0.06 + bm * 1.24, y: h * 0.29, size: bs * 0.3, ink: Brand.onLight, weight: .medium)
        } else {
            mark(c, CGRect(x: x, y: h * 0.52, width: m, height: m), shadow: true)
            word(c, x: x - size * 0.03, y: h * 0.52 - size * 1.08, size: size, ink: Brand.ink)
            text(c, tagline, x: x, y: h * 0.52 - size * 1.62, size: size * 0.33, ink: Brand.onLight, weight: .medium)
            if screens {
                let sw = min(w * 0.215, h * 0.52)
                screen(c, CGRect(x: w * 0.50, y: h * 0.90 - sw * 2.06, width: sw, height: sw * 2.06), 0)
                screen(c, CGRect(x: w * 0.50 + sw * 1.14, y: h * 0.78 - sw * 2.06, width: sw, height: sw * 2.06), 1)
            }
        }
        return c.makeImage()!
    }

    func svgPath(_ p: CGPath) -> String {
        var s = ""
        func f(_ q: P) -> String { String(format: "%.2f %.2f", q.x, q.y) }
        p.applyWithBlock { e in
            let q = e.pointee.points
            switch e.pointee.type {
            case .moveToPoint: s += "M" + f(q[0]); case .addLineToPoint: s += "L" + f(q[0])
            case .addQuadCurveToPoint: s += "Q" + f(q[0]) + " " + f(q[1]); case .addCurveToPoint: s += "C" + f(q[0]) + " " + f(q[1]) + " " + f(q[2])
            case .closeSubpath: s += "Z"
            @unknown default: break
            }
        }
        return s
    }

    func sheet() -> CGImage {
        let W = 1800, H = 1200, c = ctx(W, H, Brand.paper), h = CGFloat(H)
        text(c, "\(name): brand sheet", x: 80, y: h - 110, size: 44, ink: Brand.ink, weight: .semibold)
        text(c, "One mark: a bloom of five leaves in five colours rising over a persimmon hill, on an ink tile. The name is live text and can change.", x: 80, y: h - 152, size: 22, ink: Brand.ink2)
        mark(c, CGRect(x: 80, y: h - 560, width: 340, height: 340), shadow: true)
        var x: CGFloat = 470
        for s in [192, 96, 48, 24] as [CGFloat] { mark(c, CGRect(x: x, y: h - 560, width: s, height: s), shadow: true); text(c, "\(Int(s))", x: x, y: h - 590, size: 16, ink: Brand.ink2); x += s + 30 }
        fill(c, CGRect(x: 470, y: h - 330, width: 150, height: 110), 0xFFDBCE, radius: 24); glyph(c, CGRect(x: 495, y: h - 325, width: 100, height: 100), 0x380D00)
        fill(c, CGRect(x: 640, y: h - 330, width: 150, height: 110), 0x3A3A3C, radius: 24); glyph(c, CGRect(x: 665, y: h - 325, width: 100, height: 100), 0xF2F2F7)
        text(c, "Themed icon", x: 470, y: h - 356, size: 16, ink: Brand.ink2)
        let sw: [(String, UInt32, String)] = [("Persimmon", Brand.persimmon, "#CC4A1E"), ("Light", Brand.light, "#F58B45"), ("Deep", Brand.deep, "#AE3610"), ("Text on light", Brand.onLight, "#A83E12"),
                                              ("Accent on dark", Brand.accentOnDark, "#FFB599"), ("Ink", Brand.ink, "#1D1B1A"), ("Paper", Brand.paper, "#FCFAF8"), ("Night", Brand.night, "#141312")]
        text(c, "COLOUR", x: 960, y: h - 240, size: 16, ink: Brand.ink2, weight: .semibold, kern: 1.5)
        for (k, s) in sw.enumerated() {
            let r = CGRect(x: 960 + CGFloat(k % 4) * 195, y: h - 360 - CGFloat(k / 4) * 190, width: 175, height: 100)
            fill(c, r, s.1, radius: 18)
            if s.1 == Brand.paper { c.setStrokeColor(rgb(0xD0C8C4)); c.setLineWidth(1.5); c.addPath(roundedRect(r, 18)); c.strokePath() }
            text(c, s.0, x: r.minX, y: r.minY - 26, size: 17, ink: Brand.ink, weight: .medium); text(c, s.2, x: r.minX, y: r.minY - 48, size: 15, ink: Brand.ink2)
        }
        text(c, "TYPE", x: 80, y: h - 680, size: 16, ink: Brand.ink2, weight: .semibold, kern: 1.5)
        word(c, x: 78, y: h - 800, size: 110, ink: Brand.ink)
        text(c, "System font, semibold, tracking minus 2%. No bundled or web fonts.", x: 80, y: h - 846, size: 20, ink: Brand.ink2)
        text(c, tagline, x: 80, y: h - 884, size: 24, ink: Brand.onLight, weight: .medium)
        text(c, "LOCKUPS", x: 960, y: h - 680, size: 16, ink: Brand.ink2, weight: .semibold, kern: 1.5)
        let ls = [lockup(horizontal: true, dark: false, mono: false), lockup(horizontal: true, dark: true, mono: false), lockup(horizontal: true, dark: false, mono: true), lockup(horizontal: true, dark: true, mono: true)]
        for (k, l) in ls.enumerated() {
            let lw: CGFloat = 370, lh = lw * CGFloat(l.height) / CGFloat(l.width), r = CGRect(x: 960 + CGFloat(k % 2) * 395, y: h - 720 - lh - CGFloat(k / 2) * (lh + 20), width: lw, height: lh)
            c.saveGState(); c.addPath(roundedRect(r, 16)); c.clip(); c.draw(l, in: r); c.restoreGState()
            c.setStrokeColor(rgb(0xD0C8C4)); c.setLineWidth(1.5); c.addPath(roundedRect(r, 16)); c.strokePath()
        }
        text(c, "RULES", x: 80, y: h - 970, size: 16, ink: Brand.ink2, weight: .semibold, kern: 1.5)
        for (k, line) in ["Keep clear space of one leaf width around the mark.", "Smallest size 24 px. Below 48 px use the tile, never the glyph alone on a busy ground.",
                          "Keep the five colours on the ink tile, or one flat colour when themed. No outline, no shadow on the glyph.",
                          "Do not rotate, stretch or re-space the leaves. Text on light grounds uses #A83E12, never the persimmon colour."].enumerated() {
            text(c, line, x: 80, y: h - 1010 - CGFloat(k) * 34, size: 20, ink: Brand.ink)
        }
        return c.makeImage()!
    }

    /// The SVG clip of the 72 dp window: the rounded square every vector of the mark is cut to (the hill of icon 6 runs past it).
    private var windowClip: String {
        let w = Kit.window
        return "<clipPath id=\"mark-window\"><rect x=\"\(w.minX)\" y=\"\(w.minY)\" width=\"\(w.width)\" height=\"\(w.height)\" rx=\"\(Kit.windowRadius)\"/></clipPath>"
    }

    /// The glyph in one colour as a vector (the themed icon's paths), cut to the window.
    func monoSVG() -> String {
        let d = icon.mono.map(svgPath).joined()
        return "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"18 18 72 72\" width=\"432\" height=\"432\"><defs>\(windowClip)</defs><g clip-path=\"url(#mark-window)\"><path fill=\"#\(String(format: "%06X", Brand.ink))\" fill-rule=\"evenodd\" d=\"\(d)\"/></g></svg>\n"
    }

    /// The two ends of each part's gradient for the glyph the kit draws (the same rule as `drawGlyph`): icon 6 with a five-colour bloom, or a one-colour soft glyph.
    private func partStops(_ i: Int) -> [(Double, UInt32)] {
        if Brand.icon == 6, let pal = bloomPals.first(where: { $0.0 == Brand.glyph }) { let h = pal.1[i % 5]; return [(0, mix(h, 0xFFFFFF, 0.24)), (1, h)] }
        let (deep, light) = solids[Brand.glyph]!
        return [(0, deep), (0.6, light), (1, light)]
    }

    /// The whole mark as a vector: the tile with its faint lift, the hill of icon 6, and the glyph, each part with its own gradient. Cut to the window.
    func markSVG() -> String {
        func hex(_ v: UInt32) -> String { String(format: "#%06X", v) }
        func stops(_ list: [(Double, UInt32)]) -> String { list.map { "<stop offset=\"\($0.0)\" stop-color=\"\(hex($0.1))\"/>" }.joined() }
        func gradient(_ id: String, _ a: P, _ b: P, _ list: [(Double, UInt32)]) -> String {
            "<linearGradient id=\"\(id)\" gradientUnits=\"userSpaceOnUse\" x1=\"\(a.x)\" y1=\"\(a.y)\" x2=\"\(b.x)\" y2=\"\(b.y)\">\(stops(list))</linearGradient>"
        }
        let tileStops = tile.stops.enumerated().map { (Double($0.offset) / Double(tile.stops.count - 1), $0.element) }
        let w = Kit.window
        var defs = windowClip + gradient("mark-tile", P(x: 20, y: 18), P(x: 88, y: 92), tileStops)
        var body = "<rect x=\"\(w.minX)\" y=\"\(w.minY)\" width=\"\(w.width)\" height=\"\(w.height)\" fill=\"url(#mark-tile)\"/>"
        if tile.lift > 0 {
            defs += "<radialGradient id=\"mark-lift\" gradientUnits=\"userSpaceOnUse\" cx=\"30\" cy=\"24\" r=\"58\"><stop offset=\"0\" stop-color=\"#FFFFFF\" stop-opacity=\"\(tile.lift)\"/><stop offset=\"1\" stop-color=\"#FFFFFF\" stop-opacity=\"0\"/></radialGradient>"
            body += "<rect x=\"\(w.minX)\" y=\"\(w.minY)\" width=\"\(w.width)\" height=\"\(w.height)\" fill=\"url(#mark-lift)\"/>"
        }
        if Brand.icon == 6 {
            defs += gradient("mark-hill", P(x: 30, y: 62), P(x: 70, y: 96), [(0, tile.hill.0), (1, tile.hill.1)])
            body += "<circle cx=\"38\" cy=\"131\" r=\"68\" fill=\"url(#mark-hill)\"/>"
        }
        for (i, p) in icon.parts.enumerated() {
            defs += gradient("mark-leaf-\(i)", p.a, p.b, partStops(i))
            body += "<path fill=\"url(#mark-leaf-\(i))\" d=\"\(svgPath(p.path))\"/>"
        }
        return "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"18 18 72 72\" width=\"512\" height=\"512\"><defs>\(defs)</defs><g clip-path=\"url(#mark-window)\">\(body)</g></svg>\n"
    }

    func build(site: String) {
        for s in [512, 256, 64, 32, 16] {
            let c = makeCtx(s, s); mark(c, CGRect(x: 0, y: 0, width: s, height: s)); savePNG(c.makeImage()!, "\(out)/mark-\(s).png")
        }
        for (suffix, ink) in [("light", Brand.ink), ("dark", Brand.onDark)] {
            let c = makeCtx(512, 512); glyph(c, CGRect(x: 0, y: 0, width: 512, height: 512), ink); savePNG(c.makeImage()!, "\(out)/mark-mono-\(suffix).png")
            let ww = wordWidth(150), w = makeCtx(Int(ww) + 80, 240); word(w, x: 40, y: 70, size: 150, ink: ink); savePNG(w.makeImage()!, "\(out)/wordmark-\(suffix).png")
        }
        try! monoSVG().write(toFile: "\(out)/mark-mono.svg", atomically: true, encoding: .utf8)
        try! markSVG().write(toFile: "\(out)/mark.svg", atomically: true, encoding: .utf8)
        for h in [true, false] { for d in [false, true] { for m in [false, true] {
            savePNG(lockup(horizontal: h, dark: d, mono: m), "\(out)/lockup-\(h ? "horizontal" : "stacked")\(m ? "-mono" : "")-\(d ? "dark" : "light").png")
        } } }
        savePNG(sheet(), "\(out)/brand-sheet.png")
        saveOpaque(promo(1024, 500), "\(out)/feature-graphic.png")
        savePNG(promo(1280, 320, screens: false), "\(out)/readme-header.png")
        savePNG(promo(1600, 900), "\(out)/site-hero.png")
        savePNG(promo(1200, 630), "\(out)/og-image.png")
        savePNG(promo(1024, 1024), "\(out)/social-1x1.png")
        let f = makeCtx(64, 64); mark(f, CGRect(x: 0, y: 0, width: 64, height: 64)); savePNG(f.makeImage()!, "\(site)/favicon.png")
        savePNG(lockup(horizontal: true, dark: false, mono: false), "\(site)/logo.png")
    }
}

// MARK: - Icon 6 on white and on black (trial sheet)

let bloomTrial: [(String, String, String)] = [        // label, tile, glyph
    ("1", "Porcelain", "Ember"), ("2", "Linen", "Wine"), ("3", "Chalk", "Rosehip"),
    ("4", "Onyx", "Amber glow"), ("5", "Jet", "Flame"), ("6", "Coal", "Rose glow"),
    ("7 light", "Day", "Ember"), ("7 dark", "Night", "Amber glow"),
]

/// The two pairs the owner pinned (full colour wheel, flagged too close) and a safer sibling of each on the same tile.
let spectrumTrial: [(String, String, String)] = [
    ("A", "Ink", "Spectrum"), ("B", "Day", "Spectrum"), ("A2", "Ink", "Afterglow"), ("B2", "Day", "Daybreak"),
]

func bloomSheet(_ six: [Icon], _ path: String, _ bloomTrial: [(String, String, String)] = bloomTrial, notes: [String] = []) {
    let icon = six[5], rowH: CGFloat = 400, W = 2500, H = Int(rowH) * bloomTrial.count + 90
    let c = makeCtx(W, H)
    c.setFillColor(rgb(0xEDEDEC)); c.fill(CGRect(x: 0, y: 0, width: W, height: H))
    for (x, t) in [(60, "Variant"), (330, "On a plain ground"), (700, "Light, dark and busy wallpaper"), (1290, "Home screen"), (1700, "192, 96, 48, 24 px"), (2190, "Themed")] as [(CGFloat, String)] {
        text(c, t, x: x, y: CGFloat(H) - 56, size: 22, ink: 0x5E5651, weight: .semibold)
    }
    let mono = monoImage(icon)
    for (k, v) in bloomTrial.enumerated() {
        let t = tileList.first { $0.name == v.1 }!, dark = t.kind == "dark"
        let bg = canvas(432) { drawTile($0, t, hill: true) }, fg = canvas(432) { drawGlyph($0, 6, icon, v.2) }
        let ratio = contrast(rgba(bg), rgba(fg), 432)
        let img = canvas(1024, crop: true) { drawTile($0, t, hill: true); drawGlyph($0, 6, icon, v.2) }
        let y = CGFloat(H) - 90 - rowH * CGFloat(k + 1), midY = y + rowH / 2
        text(c, v.0, x: 60, y: midY + 20, size: 64, ink: 0x1D1B1A, weight: .bold)
        text(c, "\(v.1) / \(v.2)", x: 60, y: midY - 24, size: 22, ink: 0x1D1B1A, weight: .medium)
        text(c, String(format: "contrast %.1f:1", ratio), x: 60, y: midY - 54, size: 20, ink: 0x5E5651)
        if k < notes.count { text(c, notes[k], x: 60, y: midY - 84, size: 20, ink: 0xB63A12, weight: .semibold) }
        drawMasked(c, img, "squircle", CGRect(x: 330, y: midY - 150, width: 300, height: 300))
        for w in 0..<3 {
            let band = CGRect(x: 700 + CGFloat(w) * 180, y: midY - 150, width: 170, height: 300)
            c.saveGState(); c.addPath(roundedRect(band, 20)); c.clip(); wallpaper(c, w, band); c.restoreGState()
            drawMasked(c, resized(img, 240), "squircle", CGRect(x: band.midX - 60, y: band.midY + 12, width: 120, height: 120))
            drawMasked(c, resized(img, 240), "circle", CGRect(x: band.midX - 60, y: band.midY - 132, width: 120, height: 120))
        }
        homeScreen(c, img, CGRect(x: 1290, y: midY - 185, width: 340, height: 370), dark: dark, mask: dark ? "circle" : "squircle")
        let strip = CGRect(x: 1700, y: midY - 130, width: 430, height: 260)
        c.saveGState(); c.addPath(roundedRect(strip, 20)); c.clip(); wallpaper(c, dark ? 1 : 0, strip); c.restoreGState()
        var x = strip.minX + 20
        for s in [192, 96, 48, 24] as [CGFloat] { drawMasked(c, resized(img, Int(s)), "squircle", CGRect(x: x, y: strip.midY - s / 2, width: s, height: s)); x += s + 20 }
        drawMasked(c, themed(mono, (0xFFDBCE, 0x380D00)), "squircle", CGRect(x: 2190, y: midY - 48, width: 96, height: 96))
        drawMasked(c, themed(mono, (0x3A3A3C, 0xF2F2F7)), "circle", CGRect(x: 2310, y: midY - 48, width: 96, height: 96))
    }
    savePNG(c.makeImage()!, path)
}

// MARK: - Main

let argv = CommandLine.arguments
guard argv.count >= 2 else { print("usage: round5 <outDir> | round5 combos [px] <outDir> | round5 pair <1|2|4|6> <tile> <glyph> <outDir> | round5 kit <brandDir> <siteDir> [name] | round5 check <resDir> <out.png>"); exit(2) }
let six = [leafBloom(), apertureBloom(), threeLobes(), peakHill(), splitSunrise(), bloomSunrise()]
if argv[1] == "check" {          // the shipped layers (decoded from the app's WebP files) under masks, 432 to 24 px, on light and dark
    guard argv.count == 4 else { print("usage: round5 check <dir with ic_launcher_background.webp and ic_launcher_foreground.webp> <out.png>"); exit(2) }
    func layer(_ name: String) -> CGImage {
        guard let src = CGImageSourceCreateWithURL(URL(fileURLWithPath: "\(argv[2])/\(name)") as CFURL, nil), let img = CGImageSourceCreateImageAtIndex(src, 0, nil) else { print("cannot read \(name)"); exit(1) }
        return img
    }
    let bg = layer("ic_launcher_background.webp"), fg = layer("ic_launcher_foreground.webp")
    print("background \(bg.width)x\(bg.height) alpha \(bg.alphaInfo == .none || bg.alphaInfo == .noneSkipLast || bg.alphaInfo == .noneSkipFirst ? "none" : "present"), foreground \(fg.width)x\(fg.height)")
    let masks = ["circle", "squircle", "rounded", "teardrop", "cookie"], sizes: [CGFloat] = [432, 192, 96, 48, 24]
    let rowH: CGFloat = 470, W = 1000, H = Int(rowH) * masks.count * 2
    let c = makeCtx(W, H)
    for (k, m) in (masks + masks).enumerated() {
        let band = CGRect(x: 0, y: CGFloat(H) - rowH * CGFloat(k + 1), width: CGFloat(W), height: rowH)
        wallpaper(c, k < masks.count ? 0 : 1, band)
        var x: CGFloat = 20
        for s in sizes { drawMasked(c, compose(bg, fg, Int(s)), m, CGRect(x: x, y: band.midY - s / 2, width: s, height: s)); x += s + 24 }
    }
    savePNG(c.makeImage()!, argv[3])
    exit(0)
}
if argv[1] == "bloomsheet" { bloomSheet(six, argv[2]); exit(0) }
if argv[1] == "spectrumsheet" { bloomSheet(six, argv[2], spectrumTrial, notes: ["as pinned, too close", "as pinned, too close", "safer", "safer"]); exit(0) }
if argv[1] == "kit" {
    guard argv.count >= 4 else { print("usage: round5 kit <brandDir> <siteDir> [name]"); exit(2) }
    Kit(six, name: argv.count > 4 ? argv[4] : "Photos", out: argv[2]).build(site: argv[3])
    exit(0)
}
if argv[1] == "combos" || argv[1] == "pair" {
    let dir = argv[argv.count - 1]
    try? FileManager.default.createDirectory(atPath: dir, withIntermediateDirectories: true)
    if argv[1] == "combos" { combos(dir, six, px: argv.count > 3 ? Int(argv[2]) ?? 432 : 432) } else { guard argv.count == 6, let n = Int(argv[2]) else { print("usage: round5 pair <1|2|4|6> <tile> <glyph> <outDir>"); exit(2) }; pair(n, argv[3], argv[4], dir, six) }
    exit(0)
}
let out = argv[1]
try? FileManager.default.createDirectory(atPath: out, withIntermediateDirectories: true)
var tiles: [CGImage] = []
for i in six {
    let bg = canvas(432) { i.bg($0) }, fg = canvas(432) { i.fg($0) }
    let tile = layers(i, 1024, crop: true), mono = monoImage(i)
    let store = makeCtx(512, 512)
    store.setFillColor(rgb(0xFFFFFF)); store.fill(CGRect(x: 0, y: 0, width: 512, height: 512))
    store.draw(resized(tile, 512), in: CGRect(x: 0, y: 0, width: 512, height: 512))
    savePNG(bg, "\(out)/\(i.key)-bg.png"); savePNG(fg, "\(out)/\(i.key)-fg.png")
    savePNG(tile, "\(out)/\(i.key)-tile.png"); savePNG(store.makeImage()!, "\(out)/\(i.key)-512.png")
    savePNG(mono, "\(out)/\(i.key)-mono.png")
    try! monoXML(i).write(toFile: "\(out)/\(i.key)-mono.xml", atomically: true, encoding: .utf8)
    savePNG(maskSheet(tile, mono), "\(out)/\(i.key)-masks.png")
    tiles.append(tile)
    print(String(format: "%@: foreground reach %.1f dp", i.key, reach(fg)))
}
savePNG(ideasSheet(six + killed()), "\(out)/ideas.png")
savePNG(pickSheet(tiles), "\(out)/pick-sheet.png")
