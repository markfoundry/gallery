// App icon renderer. Offline, no dependencies beyond the macOS SDK (SceneKit, CoreGraphics).
//
//   swift tools/icon3d/render.swift <concept>[:ground] <outDir>
//         round 3: persimmon (shipped) | moth | stamp | paper | lift, ground dusk | ember | light
//         round 2: stack | orb | kaki | curl
//   swift tools/icon3d/render.swift mono <outDir> <concept>...    themed layer as PNG, SVG and Android vector (round 3 concepts)
//   swift tools/icon3d/render.swift sheet <outDir> <concept>...   mask sheets from already rendered layers
//   swift tools/icon3d/render.swift kit <layersDir> <outDir> [name] [font]   brand kit for the persimmon; the name is live text
//   swift tools/icon3d/render.swift brand <outDir> <concept>...   round-2 bare mark, favicons and lockups
//
// For a concept it writes into <outDir>:
//   <concept>-bg.png    432 x 432 full-bleed adaptive background
//   <concept>-fg.png    432 x 432 transparent adaptive foreground (object + its shadow, inside the 264 px safe zone)
//   <concept>-tile.png  1024 x 1024 full-bleed tile = the centre two thirds of bg + fg, which is what a launcher shows
//   <concept>-fg@3x.png the foreground at 1296 x 1296, for large brand images
//   <concept>-512.png   the same tile at 512 x 512, RGBA with alpha 255 (store image)
// Every 3D object is rendered at 2048 px with 4x MSAA and scaled down.
//
// Units: the camera frames 10.8 x 10.8 scene units = the 108 dp adaptive canvas, so 1 unit = 10 dp.
// The safe zone is the circle of radius 3.3 around the origin.

import AppKit
import SceneKit

// MARK: - CoreGraphics helpers

let sRGB = CGColorSpace(name: CGColorSpace.sRGB)!

func makeCtx(_ w: Int, _ h: Int) -> CGContext {
    let c = CGContext(data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: w * 4, space: sRGB,
                      bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)!
    c.interpolationQuality = .high
    return c
}

func rgb(_ hex: UInt32, _ a: CGFloat = 1) -> CGColor {
    CGColor(srgbRed: CGFloat((hex >> 16) & 255) / 255, green: CGFloat((hex >> 8) & 255) / 255,
            blue: CGFloat(hex & 255) / 255, alpha: a)
}

typealias Stop = (CGFloat, UInt32, CGFloat)   // location, colour, alpha

func gradient(_ stops: [Stop]) -> CGGradient {
    CGGradient(colorsSpace: sRGB, colors: stops.map { rgb($0.1, $0.2) } as CFArray, locations: stops.map { $0.0 })!
}

func linear(_ c: CGContext, _ stops: [Stop], from a: CGPoint, to b: CGPoint) {
    c.drawLinearGradient(gradient(stops), start: a, end: b, options: [.drawsBeforeStartLocation, .drawsAfterEndLocation])
}

func radial(_ c: CGContext, _ stops: [Stop], at p: CGPoint, radius r: CGFloat) {
    c.drawRadialGradient(gradient(stops), startCenter: p, startRadius: 0, endCenter: p, endRadius: r, options: [])
}

func savePNG(_ img: CGImage, _ path: String) {
    let rep = NSBitmapImageRep(cgImage: img)
    try! rep.representation(using: .png, properties: [:])!.write(to: URL(fileURLWithPath: path))
    print("wrote \(path) \(img.width)x\(img.height)")
}

func loadPNG(_ path: String) -> CGImage {
    guard let src = CGImageSourceCreateWithURL(URL(fileURLWithPath: path) as CFURL, nil),
          let img = CGImageSourceCreateImageAtIndex(src, 0, nil) else { fatalError("cannot read \(path)") }
    return img
}

/// Scales in halving steps so a 2048 px render keeps its edges clean at 432 px.
func resized(_ img: CGImage, _ w: Int, _ h: Int) -> CGImage {
    var cur = img
    while cur.width > w * 2 {
        let c = makeCtx(cur.width / 2, cur.height / 2)
        c.draw(cur, in: CGRect(x: 0, y: 0, width: cur.width / 2, height: cur.height / 2))
        cur = c.makeImage()!
    }
    let c = makeCtx(w, h)
    c.draw(cur, in: CGRect(x: 0, y: 0, width: w, height: h))
    return c.makeImage()!
}

/// Draws only the shadow of `img` (the image itself is drawn far off canvas).
func drawShadow(_ c: CGContext, of img: CGImage, in r: CGRect, dx: CGFloat, dy: CGFloat, blur: CGFloat, color: CGColor) {
    let far: CGFloat = 20000
    c.saveGState()
    c.setShadow(offset: CGSize(width: dx + far, height: dy), blur: blur, color: color)
    c.draw(img, in: r.offsetBy(dx: -far, dy: 0))
    c.restoreGState()
}

func roundedRect(_ r: CGRect, _ radius: CGFloat) -> CGPath {
    CGPath(roundedRect: r, cornerWidth: radius, cornerHeight: radius, transform: nil)
}

// MARK: - The procedural "photo" (what the prints and the orb show)

struct Palette {
    var sky: [Stop]            // top to horizon
    var sun: UInt32
    var glow: UInt32
    var hills: [UInt32]        // far to near
    var haze: UInt32
    var sunX: CGFloat = 0.5
    var sunY: CGFloat = 0.42   // fraction of height, from the bottom
    var sunR: CGFloat = 0.10
    var sea: UInt32? = nil     // water colour: the scene becomes a sun over the sea with one far headland
}

let palettes: [String: Palette] = [
    "sunset": Palette(sky: [(0, 0x241E63, 1), (0.34, 0x6A2C8C, 1), (0.6, 0xDD4A7C, 1), (0.82, 0xFF8B4A, 1), (1, 0xFFD67E, 1)],
                      sun: 0xFFF6D0, glow: 0xFFD25E, hills: [0x8A3276, 0x5A2069, 0x361350, 0x1B0933], haze: 0xFF8E6A),
    "lagoon": Palette(sky: [(0, 0x08256B, 1), (0.42, 0x0F62B4, 1), (0.74, 0x25B4C8, 1), (1, 0xFFE9A0, 1)],
                      sun: 0xFFF3C0, glow: 0xFFD060, hills: [0x1C6FA0], haze: 0x9FE8E0,
                      sunX: 0.60, sunY: 0.47, sunR: 0.105, sea: 0x0A3F8A),
    "bloom": Palette(sky: [(0, 0x35157A, 1), (0.45, 0xA62AA0, 1), (0.78, 0xFF5C8C, 1), (1, 0xFFC79C, 1)],
                     sun: 0xFFF2DC, glow: 0xFFB08A, hills: [0xD0569C, 0x9A2F91, 0x62207E, 0x38125E], haze: 0xFFA6B4,
                     sunX: 0.36, sunY: 0.46),
    // round 3, brand colours only: used for mock screens and onboarding cards
    "emberhills": Palette(sky: [(0, 0xFEDEBD, 1), (0.55, 0xFFB764, 1), (1, 0xF2805A, 1)],
                          sun: 0xFFF6E0, glow: 0xFFD9A0, hills: [0xCC4A1E, 0xA83E12, 0x812F11, 0x4E1C0B], haze: 0xFFB764, sunX: 0.34, sunY: 0.50, sunR: 0.07),
    "duskhills": Palette(sky: [(0, 0x1E133F, 1), (0.45, 0x422B83, 1), (0.8, 0x6A53BD, 1), (1, 0xF2A548, 1)],
                         sun: 0xFFE9C0, glow: 0xFFB764, hills: [0x6A53BD, 0x422B83, 0x2F1F60, 0x1E133F], haze: 0xB0A6ED, sunX: 0.66, sunY: 0.44, sunR: 0.06),
    "meadow": Palette(sky: [(0, 0x1668C9, 1), (0.5, 0x4FB2EE, 1), (1, 0xDDF6E4, 1)],
                      sun: 0xFFFEF0, glow: 0xFFF3A8, hills: [0x8FD06A, 0x55B255, 0x2C9150, 0x146C44], haze: 0xE6FBD0,
                      sunX: 0.3, sunY: 0.72, sunR: 0.08),
]

func scenePhoto(_ name: String, _ w: Int, _ h: Int) -> CGImage {
    let p = palettes[name]!
    let c = makeCtx(w, h)
    let W = CGFloat(w), H = CGFloat(h)
    let horizon = H * 0.30
    linear(c, p.sky, from: CGPoint(x: 0, y: H), to: CGPoint(x: 0, y: horizon))
    // sun: wide glow, tight glow, disc
    let sun = CGPoint(x: W * p.sunX, y: H * p.sunY)
    c.setBlendMode(.screen)
    radial(c, [(0, p.glow, 0.70), (0.30, p.glow, 0.26), (1, p.glow, 0)], at: sun, radius: W * 0.60)
    radial(c, [(0, p.sun, 0.9), (0.5, p.sun, 0.40), (1, p.sun, 0)], at: sun, radius: W * p.sunR * 1.9)
    c.setBlendMode(.normal)
    radial(c, [(0, 0xFFFFFF, 1), (0.82, p.sun, 1), (1, p.sun, 0)], at: sun, radius: W * p.sunR)
    if let sea = p.sea {
        // water: darker towards the viewer, a band of light on the horizon, the sun's path broken into ripples
        let hz = H * 0.36
        c.saveGState(); c.clip(to: CGRect(x: 0, y: 0, width: W, height: hz))
        linear(c, [(0, p.haze, 1), (0.10, sea, 1), (1, 0x061C4E, 1)], from: CGPoint(x: 0, y: hz), to: .zero)
        c.setBlendMode(.screen)
        for k in 0..<22 {
            let t = CGFloat(k) / 21
            let y = hz - H * 0.012 - t * t * hz * 0.92
            let half = W * (0.045 + 0.16 * t) * (0.75 + 0.25 * sin(CGFloat(k) * 2.4))
            let thick = H * (0.006 + 0.016 * t)
            c.setFillColor(rgb(p.sun, 0.55 - 0.32 * t))
            c.addPath(roundedRect(CGRect(x: sun.x - half + W * 0.02 * sin(CGFloat(k) * 1.7), y: y, width: half * 2, height: thick), thick / 2))
            c.fillPath()
        }
        radial(c, [(0, p.glow, 0.55), (1, p.glow, 0)], at: CGPoint(x: sun.x, y: hz), radius: W * 0.42)
        c.setBlendMode(.normal)
        c.restoreGState()
        // far headland
        let path = CGMutablePath()
        path.move(to: CGPoint(x: 0, y: hz))
        for s in 0...80 {
            let x = CGFloat(s) / 80 * 0.46
            path.addLine(to: CGPoint(x: x * W, y: hz + H * 0.075 * pow(sin(.pi * (1 - x / 0.46) * 0.5), 1.5) * (0.85 + 0.15 * sin(x * 30))))
        }
        path.closeSubpath()
        c.addPath(path); c.setFillColor(rgb(p.hills[0])); c.fillPath()
        c.drawRadialGradient(gradient([(0, 0x000000, 0), (1, 0x050A2A, 0.34)]), startCenter: CGPoint(x: W / 2, y: H / 2), startRadius: W * 0.35,
                             endCenter: CGPoint(x: W / 2, y: H / 2), endRadius: W * 0.80, options: [.drawsAfterEndLocation])
        return c.makeImage()!
    }
    // layered hills, far to near, each with a haze rim at its crest for depth
    let n = p.hills.count
    for (i, colour) in p.hills.enumerated() {
        let t = CGFloat(i) / CGFloat(n - 1)
        let base = H * (0.40 - 0.30 * t)
        let amp = H * (0.050 + 0.030 * t)
        let f1 = 1.1 + 0.9 * CGFloat(i), ph = 1.7 * CGFloat(i) + 0.4
        let path = CGMutablePath()
        path.move(to: CGPoint(x: 0, y: 0))
        var top: CGFloat = 0
        for s in 0...160 {
            let x = CGFloat(s) / 160
            let y = base + amp * (0.62 * sin(f1 * x * 3.1 + ph) + 0.28 * sin(f1 * x * 6.7 + ph * 2.3) + 0.10 * sin(x * 19 + ph))
            top = max(top, y)
            path.addLine(to: CGPoint(x: x * W, y: y))
        }
        path.addLine(to: CGPoint(x: W, y: 0))
        path.closeSubpath()
        c.saveGState()
        c.addPath(path); c.clip()
        c.setFillColor(rgb(colour)); c.fill(CGRect(x: 0, y: 0, width: W, height: H))
        linear(c, [(0, p.haze, 0.26 * (1 - t) + 0.04), (1, p.haze, 0)], from: CGPoint(x: 0, y: top), to: CGPoint(x: 0, y: top - H * 0.16))
        c.setBlendMode(.screen)   // the sun lights the slopes under it
        radial(c, [(0, p.glow, 0.20 * (1 - t)), (1, p.glow, 0)], at: CGPoint(x: sun.x, y: top), radius: W * 0.45)
        c.setBlendMode(.normal)
        c.restoreGState()
    }
    // soft vignette
    c.drawRadialGradient(gradient([(0, 0x000000, 0), (1, 0x120822, 0.30)]), startCenter: CGPoint(x: W / 2, y: H / 2), startRadius: W * 0.35,
                         endCenter: CGPoint(x: W / 2, y: H / 2), endRadius: W * 0.80, options: [.drawsAfterEndLocation])
    return c.makeImage()!
}

// MARK: - Backgrounds (full-bleed tile gradients)

func background(_ concept: String, _ size: Int) -> CGImage {
    let c = makeCtx(size, size)
    let S = CGFloat(size)
    func base(_ a: UInt32, _ b: UInt32, glow: UInt32, glowAt: CGPoint, glowAlpha: CGFloat, shade: UInt32) {
        linear(c, [(0, a, 1), (1, b, 1)], from: CGPoint(x: S * 0.2, y: S), to: CGPoint(x: S * 0.8, y: 0))
        c.setBlendMode(.screen)
        radial(c, [(0, glow, glowAlpha), (1, glow, 0)], at: CGPoint(x: S * glowAt.x, y: S * glowAt.y), radius: S * 0.62)
        c.setBlendMode(.normal)
        c.drawRadialGradient(gradient([(0, shade, 0), (1, shade, 0.42)]), startCenter: CGPoint(x: S * 0.42, y: S * 0.6), startRadius: S * 0.30,
                             endCenter: CGPoint(x: S * 0.5, y: S * 0.5), endRadius: S * 0.78, options: [.drawsAfterEndLocation])
    }
    switch concept {
    case "stack": base(0xFF9A3D, 0xD63A1C, glow: 0xFFE08A, glowAt: CGPoint(x: 0.30, y: 0.74), glowAlpha: 0.55, shade: 0x8E1608)
    case "orb": base(0x3A2A8C, 0x150B3A, glow: 0x9A6CFF, glowAt: CGPoint(x: 0.34, y: 0.72), glowAlpha: 0.40, shade: 0x05021A)
    case "kaki": base(0x1F8A78, 0x0B4A4E, glow: 0x8CF0C8, glowAt: CGPoint(x: 0.32, y: 0.74), glowAlpha: 0.40, shade: 0x04262E)
    case "curl": base(0xFFD75A, 0xFF9A1F, glow: 0xFFF6C0, glowAt: CGPoint(x: 0.30, y: 0.74), glowAlpha: 0.55, shade: 0xC2500A)
    // round 3 grounds (playbook 4.2)
    case "dusk": base(0x4C3A9E, 0x2F1F60, glow: 0x8068DA, glowAt: CGPoint(x: 0.34, y: 0.70), glowAlpha: 0.24, shade: 0x1E133F)
    case "ember": base(0x8A3212, 0x45180A, glow: 0xE0702E, glowAt: CGPoint(x: 0.34, y: 0.70), glowAlpha: 0.26, shade: 0x1E0903)
    case "light": base(0xFFF4E6, 0xFFE2C4, glow: 0xFFFFFF, glowAt: CGPoint(x: 0.34, y: 0.70), glowAlpha: 0.50, shade: 0xD98A4E)
    case "pearl": base(0xFFFFFF, 0xEDE4DE, glow: 0xFFFFFF, glowAt: CGPoint(x: 0.34, y: 0.70), glowAlpha: 0.60, shade: 0xC9B4AC)
    case "peach": base(0xFFEBD6, 0xFFC79E, glow: 0xFFFFFF, glowAt: CGPoint(x: 0.34, y: 0.70), glowAlpha: 0.55, shade: 0xD9703A)
    case "ink": base(0x24345E, 0x0C1430, glow: 0x4A6ACF, glowAt: CGPoint(x: 0.34, y: 0.70), glowAlpha: 0.28, shade: 0x04081A)
    default: fatalError("unknown concept \(concept)")
    }
    if ["dusk", "ember", "light", "pearl", "peach", "ink"].contains(concept) { return grain(c.makeImage()!) }
    return c.makeImage()!
}

// MARK: - SceneKit helpers

/// Equirectangular studio environment: soft sky, warm floor, two soft boxes. Gives the glossy reflections.
func environment() -> CGImage {
    let w = 1024, h = 512
    let c = makeCtx(w, h)
    linear(c, [(0, 0x9AA0B4, 1), (0.45, 0x8A8E9E, 1), (0.55, 0x5C5964, 1), (1, 0x3A3238, 1)], from: CGPoint(x: 0, y: h), to: .zero)
    func box(_ x: CGFloat, _ y: CGFloat, _ rw: CGFloat, _ rh: CGFloat, _ a: CGFloat) {
        c.saveGState()
        c.setShadow(offset: .zero, blur: 26, color: rgb(0xFFFFFF, a))
        c.setFillColor(rgb(0xFFFFFF, a))
        c.addPath(roundedRect(CGRect(x: x * CGFloat(w), y: y * CGFloat(h), width: rw * CGFloat(w), height: rh * CGFloat(h)), 18))
        c.fillPath()
        c.restoreGState()
    }
    box(0.30, 0.66, 0.13, 0.22, 1.0)   // key soft box, up and to the left of the camera
    box(0.56, 0.60, 0.05, 0.26, 0.6)   // strip on the right
    box(0.05, 0.55, 0.10, 0.12, 0.35)  // faint back light
    return c.makeImage()!
}

func pbr(_ diffuse: Any, roughness: CGFloat, metalness: CGFloat = 0, clearCoat: CGFloat = 0, emission: Any? = nil, emissionIntensity: CGFloat = 1) -> SCNMaterial {
    let m = SCNMaterial()
    m.lightingModel = .physicallyBased
    m.diffuse.contents = diffuse
    m.roughness.contents = roughness
    m.metalness.contents = metalness
    m.clearCoat.contents = clearCoat
    m.clearCoatRoughness.contents = 0.04
    if let e = emission { m.emission.contents = e; m.emission.intensity = emissionIntensity }
    return m
}

func baseScene(keyIntensity: CGFloat = 900, envIntensity: CGFloat = 1.0) -> (SCNScene, SCNNode) {
    let scene = SCNScene()
    scene.background.contents = NSColor.clear
    scene.lightingEnvironment.contents = environment()
    scene.lightingEnvironment.intensity = envIntensity
    let cam = SCNCamera()
    cam.fieldOfView = 20
    cam.zNear = 1; cam.zFar = 100
    cam.screenSpaceAmbientOcclusionIntensity = 0.9
    cam.screenSpaceAmbientOcclusionRadius = 0.5
    let camNode = SCNNode(); camNode.camera = cam
    camNode.position = SCNVector3(0, 0, 5.4 / tan(10 * CGFloat.pi / 180))
    scene.rootNode.addChildNode(camNode)
    func light(_ type: SCNLight.LightType, _ intensity: CGFloat, _ colour: UInt32, euler: SCNVector3, shadow: Bool = false) {
        let l = SCNLight(); l.type = type; l.intensity = intensity; l.color = NSColor(cgColor: rgb(colour))!
        if shadow {
            l.castsShadow = true; l.shadowRadius = 10; l.shadowSampleCount = 48
            l.shadowMapSize = CGSize(width: 4096, height: 4096)
            l.shadowColor = NSColor(calibratedRed: 0.10, green: 0.03, blue: 0.12, alpha: 0.55)
            l.shadowBias = 2
        }
        let n = SCNNode(); n.light = l; n.eulerAngles = euler
        scene.rootNode.addChildNode(n)
    }
    light(.directional, keyIntensity, 0xFFF4E6, euler: SCNVector3(-0.75, -0.55, 0), shadow: true)   // key: up-left, in front
    light(.directional, 260, 0xCFE0FF, euler: SCNVector3(-0.1, 0.9, 0))                            // fill from the right
    light(.directional, 500, 0xFFE2C8, euler: SCNVector3(-2.4, 0.6, 0))                            // rim from behind
    return (scene, camNode)
}

func snapshot(_ scene: SCNScene, _ cam: SCNNode, _ px: Int = 2048) -> CGImage {
    let r = SCNRenderer(device: MTLCreateSystemDefaultDevice(), options: nil)
    r.scene = scene; r.pointOfView = cam
    let img = r.snapshot(atTime: 0, with: CGSize(width: px, height: px), antialiasingMode: .multisampling4X)
    return img.cgImage(forProposedRect: nil, context: nil, hints: nil)!
}

/// A grid mesh from a parametric surface, with smooth normals and UVs (u right, v up).
func surface(_ nu: Int, _ nv: Int, wrapU: Bool = false, uvMap: ((SIMD3<Float>) -> CGPoint)? = nil, _ f: (Float, Float) -> SIMD3<Float>) -> SCNGeometry {
    var pos = [SIMD3<Float>](); var uv = [CGPoint]()
    for j in 0...nv { for i in 0...nu {
        let u = Float(i) / Float(nu), v = Float(j) / Float(nv)
        let p = f(u, v)
        pos.append(p); uv.append(uvMap?(p) ?? CGPoint(x: CGFloat(u), y: CGFloat(1 - v)))
    } }
    func at(_ i: Int, _ j: Int) -> SIMD3<Float> {
        var ii = i
        if wrapU { ii = (i + nu) % nu } else { ii = min(max(i, 0), nu) }
        return pos[min(max(j, 0), nv) * (nu + 1) + ii]
    }
    var nrm = [SCNVector3]()
    for j in 0...nv { for i in 0...nu {
        let du = at(i + 1, j) - at(i - 1, j), dv = at(i, j + 1) - at(i, j - 1)
        var n = simd_cross(du, dv)
        let len = simd_length(n)
        n = len > 1e-9 ? n / len : SIMD3<Float>(0, 1, 0)
        nrm.append(SCNVector3(CGFloat(n.x), CGFloat(n.y), CGFloat(n.z)))
    } }
    var idx = [Int32]()
    for j in 0..<nv { for i in 0..<nu {
        let a = Int32(j * (nu + 1) + i), b = a + 1, c = a + Int32(nu + 1), d = c + 1
        idx += [a, b, c, b, d, c]
    } }
    let g = SCNGeometry(sources: [SCNGeometrySource(vertices: pos.map { SCNVector3(CGFloat($0.x), CGFloat($0.y), CGFloat($0.z)) }),
                                  SCNGeometrySource(normals: nrm), SCNGeometrySource(textureCoordinates: uv)],
                        elements: [SCNGeometryElement(indices: idx, primitiveType: .triangles)])
    return g
}

func deg(_ d: CGFloat) -> CGFloat { d * .pi / 180 }

// MARK: - Concept A: Stack (three thick glossy prints, fanned)

func printNode(side: CGFloat, photo: CGImage, depth: CGFloat = 0.46) -> SCNNode {
    let corner = side * 0.17, border = side * 0.055
    let path = NSBezierPath(roundedRect: NSRect(x: -side / 2, y: -side / 2, width: side, height: side), xRadius: corner, yRadius: corner)
    path.flatness = 0.002
    let slab = SCNShape(path: path, extrusionDepth: depth)
    slab.chamferRadius = 0.09; slab.chamferMode = .both
    slab.materials = [pbr(NSColor(cgColor: rgb(0xFFFBF4))!, roughness: 0.32, clearCoat: 1)]
    let node = SCNNode(geometry: slab)
    // a soft diagonal sheen, as on a glossy print under a window
    let g = makeCtx(photo.width, photo.height), GW = CGFloat(photo.width), GH = CGFloat(photo.height)
    g.draw(photo, in: CGRect(x: 0, y: 0, width: GW, height: GH))
    g.setBlendMode(.screen)
    linear(g, [(0, 0xFFFFFF, 0.30), (0.34, 0xFFFFFF, 0.10), (0.36, 0xFFFFFF, 0.0), (1, 0xFFFFFF, 0)], from: CGPoint(x: 0, y: GH), to: CGPoint(x: GW * 0.75, y: GH * 0.1))
    let photo = g.makeImage()!
    let face = SCNPlane(width: side - 2 * border, height: side - 2 * border)
    face.cornerRadius = corner - border; face.cornerSegmentCount = 32
    face.materials = [pbr(photo, roughness: 0.25, clearCoat: 0.8, emission: photo, emissionIntensity: 0.38)]
    let faceNode = SCNNode(geometry: face)
    faceNode.position = SCNVector3(0, 0, depth / 2 + 0.006)
    node.addChildNode(faceNode)
    return node
}

func renderStack() -> CGImage {
    let (scene, cam) = baseScene()
    let group = SCNNode()
    let specs: [(String, CGFloat, CGFloat, CGFloat, CGFloat)] = [   // photo, x, y, z, roll in degrees
        ("bloom", -0.46, 0.34, -1.10, 15),
        ("meadow", 0.46, 0.38, -0.55, -11),
        ("lagoon", 0.0, -0.16, 0, 2),
    ]
    for (name, x, y, z, roll) in specs {
        let n = printNode(side: 3.85, photo: scenePhoto(name, 1024, 1024))
        n.position = SCNVector3(x, y, z)
        n.eulerAngles = SCNVector3(0, 0, deg(roll))
        group.addChildNode(n)
    }
    group.eulerAngles = SCNVector3(deg(-26), deg(20), deg(-4))
    group.position = SCNVector3(0.42, 0.04, 0)
    scene.rootNode.addChildNode(group)
    return snapshot(scene, cam)
}

// MARK: - Concept C: Kaki (a glossy persimmon with a lens)

let kakiR: Float = 2.75, kakiRy: Float = 2.05

func kakiPoint(_ az: Float, _ pol: Float) -> SIMD3<Float> {      // az around y, pol from the top (0) to the bottom (pi)
    let lobes = 1 + 0.030 * cos(4 * az) * sin(pol)
    let rho = kakiR * pow(sin(pol), 0.86) * lobes
    var y = kakiRy * cos(pol)
    y -= 0.42 * exp(-pow(rho / 1.05, 2)) * (pol < .pi / 2 ? 1 : 0.35)   // dimple under the calyx, slight one below
    return SIMD3(rho * sin(az), y, rho * cos(az))
}

func kakiTopY(_ rho: Float) -> Float {
    let pol = asin(pow(min(rho / kakiR, 1), 1 / 0.86))
    return kakiRy * cos(pol) - 0.42 * exp(-pow(rho / 1.05, 2))
}

func lensTexture() -> CGImage {
    let s = 512, c = makeCtx(s, s), S = CGFloat(s), mid = CGPoint(x: S / 2, y: S / 2)
    c.addEllipse(in: CGRect(x: 0, y: 0, width: S, height: S)); c.clip()
    radial(c, [(0, 0x05060F, 1), (0.45, 0x0B1030, 1), (0.72, 0x1B1560, 1), (0.9, 0x0A0B22, 1), (1, 0x020208, 1)], at: mid, radius: S / 2)
    c.setBlendMode(.screen)
    radial(c, [(0, 0x3BE0FF, 0.55), (1, 0x3BE0FF, 0)], at: CGPoint(x: S * 0.66, y: S * 0.30), radius: S * 0.26)   // coating glints
    radial(c, [(0, 0xB04CFF, 0.60), (1, 0xB04CFF, 0)], at: CGPoint(x: S * 0.30, y: S * 0.36), radius: S * 0.22)
    radial(c, [(0, 0xFF8A3C, 0.35), (1, 0xFF8A3C, 0)], at: CGPoint(x: S * 0.58, y: S * 0.56), radius: S * 0.16)
    radial(c, [(0, 0xFFFFFF, 1), (0.5, 0xFFFFFF, 0.85), (1, 0xFFFFFF, 0)], at: CGPoint(x: S * 0.36, y: S * 0.68), radius: S * 0.10)   // the glint
    radial(c, [(0, 0xFFFFFF, 0.8), (1, 0xFFFFFF, 0)], at: CGPoint(x: S * 0.63, y: S * 0.37), radius: S * 0.035)
    c.setBlendMode(.normal)
    c.setStrokeColor(rgb(0x2A2F6A, 0.9)); c.setLineWidth(S * 0.012)
    c.strokeEllipse(in: CGRect(x: S * 0.2, y: S * 0.2, width: S * 0.6, height: S * 0.6))
    return c.makeImage()!
}

func renderKaki() -> CGImage {
    let (scene, cam) = baseScene(keyIntensity: 1000, envIntensity: 1.1)
    let group = SCNNode()
    // fruit
    let fruit = surface(180, 120, wrapU: true) { u, v in kakiPoint(u * 2 * .pi, max(1 - v, 0.0005) * .pi) }
    let skin = pbr(NSColor(cgColor: rgb(0xE64A0C))!, roughness: 0.28, clearCoat: 1.0,
                   emission: NSColor(cgColor: rgb(0xC62C06))!, emissionIntensity: 0.22)
    // warmer, lighter rim: stands in for light passing through the flesh at grazing angles
    skin.shaderModifiers = [.surface: """
        float rim = pow(1.0 - clamp(dot(normalize(_surface.view), _surface.normal), 0.0, 1.0), 2.4);
        _surface.emission.rgb += vec3(1.0, 0.36, 0.06) * rim * 0.40;
        _surface.diffuse.rgb = mix(_surface.diffuse.rgb, vec3(1.0, 0.55, 0.12), clamp(_surface.normal.y * 0.4 + 0.05, 0.0, 0.30));
        """]
    fruit.materials = [skin]
    group.addChildNode(SCNNode(geometry: fruit))
    // calyx: four broad leaves that follow the shoulder and lift at the tip
    let leafMat = pbr(NSColor(cgColor: rgb(0x3F7020))!, roughness: 0.38, clearCoat: 0.8)
    leafMat.isDoubleSided = true
    for k in 0..<4 {
        let leaf = surface(40, 24) { s, t in
            let a = (t - 0.5) * 2
            let width = 0.95 * pow(sin(.pi * pow(s, 0.55)), 0.9) * (1 - 0.45 * s)
            let rho = 0.10 + 1.95 * s
            let x = a * width
            let y = kakiTopY(sqrt(rho * rho + x * x)) + 0.06 + 0.42 * pow(s, 3) + 0.16 * abs(a) * width
            return SIMD3(x, y, rho)
        }
        leaf.materials = [leafMat]
        let n = SCNNode(geometry: leaf)
        n.eulerAngles = SCNVector3(0, deg(45 + 90 * CGFloat(k)), 0)
        group.addChildNode(n)
    }
    let stem = SCNCone(topRadius: 0.17, bottomRadius: 0.24, height: 0.52)
    stem.materials = [pbr(NSColor(cgColor: rgb(0x6B5230))!, roughness: 0.6)]
    let stemNode = SCNNode(geometry: stem); stemNode.position = SCNVector3(0, CGFloat(kakiTopY(0)) + 0.26, 0)
    group.addChildNode(stemNode)
    // lens: chrome ring, dark barrel, glass
    let lens = SCNNode()
    let ring = SCNTorus(ringRadius: 0.88, pipeRadius: 0.17); ring.ringSegmentCount = 96; ring.pipeSegmentCount = 48
    ring.materials = [pbr(NSColor(cgColor: rgb(0xFFF4E2))!, roughness: 0.25, clearCoat: 1)]
    let ringNode = SCNNode(geometry: ring); ringNode.eulerAngles = SCNVector3(deg(90), 0, 0)
    lens.addChildNode(ringNode)
    let glass = SCNPlane(width: 1.6, height: 1.6); glass.cornerRadius = 0.8; glass.cornerSegmentCount = 64
    let tex = lensTexture()
    let glassMat = pbr(NSColor.black, roughness: 0.05, clearCoat: 1, emission: tex, emissionIntensity: 1)
    glassMat.diffuse.contents = tex
    glass.materials = [glassMat]
    let glassHolder = SCNNode(geometry: glass); glassHolder.position = SCNVector3(0, 0, 0.10)
    let barrel = SCNCylinder(radius: 0.84, height: 0.5)
    barrel.materials = [pbr(NSColor(cgColor: rgb(0x14121C))!, roughness: 0.4)]
    let barrelNode = SCNNode(geometry: barrel); barrelNode.eulerAngles = SCNVector3(deg(90), 0, 0); barrelNode.position = SCNVector3(0, 0, -0.17)
    lens.addChildNode(barrelNode)
    lens.addChildNode(glassHolder)
    let front = kakiPoint(0, Float(deg(80)))
    lens.position = SCNVector3(0, CGFloat(front.y), CGFloat(front.z) + 0.02)
    lens.eulerAngles = SCNVector3(deg(-12), 0, 0)
    group.addChildNode(lens)
    group.eulerAngles = SCNVector3(deg(26), deg(0), 0)
    group.position = SCNVector3(0, -0.15, 0)
    group.scale = SCNVector3(0.98, 0.98, 0.98)
    scene.rootNode.addChildNode(group)
    return snapshot(scene, cam)
}

// MARK: - Concept D: Curl (one print with a curled corner)

func renderCurl() -> CGImage {
    let (scene, cam) = baseScene()
    let side: Float = 4.6, R: Float = 0.62, start: Float = 0.95
    // print texture with a white border and round corners baked in
    let px = 1536
    let c = makeCtx(px, px), P = CGFloat(px)
    c.addPath(roundedRect(CGRect(x: 0, y: 0, width: P, height: P), P * 0.15)); c.clip()
    c.setFillColor(rgb(0xFFFBF4)); c.fill(CGRect(x: 0, y: 0, width: P, height: P))
    let inset = P * 0.055
    c.addPath(roundedRect(CGRect(x: inset, y: inset, width: P - 2 * inset, height: P - 2 * inset), P * 0.15 - inset)); c.clip()
    c.draw(scenePhoto("sunset", px, px), in: CGRect(x: 0, y: 0, width: P, height: P))
    let front = c.makeImage()!
    let b = makeCtx(px, px)
    b.addPath(roundedRect(CGRect(x: 0, y: 0, width: P, height: P), P * 0.15)); b.clip()
    linear(b, [(0, 0xFFFFFF, 1), (1, 0xFFF4E8, 1)], from: CGPoint(x: P, y: 0), to: CGPoint(x: P * 0.5, y: P * 0.5))
    let back = b.makeImage()!

    let dir = SIMD2<Float>(1, -1) / sqrt(2)     // towards the bottom right corner
    let sheet = { (u: Float, v: Float) -> SIMD3<Float> in
        let p = SIMD2<Float>((u - 0.5) * side, (v - 0.5) * side)
        let d = simd_dot(p, dir) - start
        if d <= 0 { return SIMD3(p.x, p.y, 0) }
        let onLine = p - dir * d
        let ang = d / R
        let q = onLine + dir * (R * sin(ang))
        return SIMD3(q.x, q.y, R * (1 - cos(ang)))
    }
    let frontGeo = surface(240, 240, sheet)
    let fm = pbr(front, roughness: 0.22, clearCoat: 1, emission: front, emissionIntensity: 0.45)
    fm.cullMode = .back
    frontGeo.materials = [fm]
    let backGeo = surface(240, 240) { u, v in sheet(u, v) }
    let bm = pbr(back, roughness: 0.45, clearCoat: 0.3, emission: back, emissionIntensity: 0.35)
    bm.cullMode = .front
    backGeo.materials = [bm]
    let group = SCNNode()
    group.addChildNode(SCNNode(geometry: frontGeo)); group.addChildNode(SCNNode(geometry: backGeo))
    let under = SCNPlane(width: CGFloat(side), height: CGFloat(side)); under.cornerRadius = CGFloat(side) * 0.15; under.cornerSegmentCount = 32
    let underPhoto = scenePhoto("meadow", 1024, 1024)
    under.materials = [pbr(underPhoto, roughness: 0.3, clearCoat: 0.6, emission: underPhoto, emissionIntensity: 0.4)]
    let underNode = SCNNode(geometry: under)
    underNode.position = SCNVector3(0.10, -0.10, -0.10); underNode.eulerAngles = SCNVector3(0, 0, deg(7))
    group.addChildNode(underNode)
    group.eulerAngles = SCNVector3(deg(-14), deg(12), deg(-4))
    group.scale = SCNVector3(0.95, 0.95, 0.95)
    scene.rootNode.addChildNode(group)
    return snapshot(scene, cam)
}

// MARK: - Concept B: Orb (a glass ball holding a sunset), traced per pixel

struct Bitmap {
    let w: Int, h: Int
    var px: [UInt8]
    init(_ img: CGImage) {
        w = img.width; h = img.height
        px = [UInt8](repeating: 0, count: w * h * 4)
        px.withUnsafeMutableBytes { buf in
            let c = CGContext(data: buf.baseAddress, width: w, height: h, bitsPerComponent: 8, bytesPerRow: w * 4, space: sRGB,
                              bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)!
            c.draw(img, in: CGRect(x: 0, y: 0, width: w, height: h))
        }
    }
    /// Bilinear sample, u right, v up, both 0...1, as linear-ish float RGB (0...1, still sRGB encoded).
    func sample(_ u: Float, _ v: Float) -> SIMD3<Float> {
        let x = min(max(u, 0), 1) * Float(w - 1), y = (1 - min(max(v, 0), 1)) * Float(h - 1)
        let x0 = Int(x), y0 = Int(y), x1 = min(x0 + 1, w - 1), y1 = min(y0 + 1, h - 1)
        let fx = x - Float(x0), fy = y - Float(y0)
        func p(_ xx: Int, _ yy: Int) -> SIMD3<Float> {
            let i = (yy * w + xx) * 4
            return SIMD3(Float(px[i]), Float(px[i + 1]), Float(px[i + 2])) / 255
        }
        return (p(x0, y0) * (1 - fx) + p(x1, y0) * fx) * (1 - fy) + (p(x0, y1) * (1 - fx) + p(x1, y1) * fx) * fy
    }
}

func smooth(_ a: Float, _ b: Float, _ x: Float) -> Float {
    let t = min(max((x - a) / (b - a), 0), 1)
    return t * t * (3 - 2 * t)
}

func renderOrb() -> CGImage {
    let size = 1728                       // the full 432 canvas at 4x
    let radius: Float = 2.56 / 10.8 * Float(size)
    let cx = Float(size) / 2, cy = Float(size) / 2 + 0.20 / 10.8 * Float(size)   // y up
    let photo = Bitmap(scenePhoto("sunset", 1024, 1024))
    var out = [UInt8](repeating: 0, count: size * size * 4)
    let keyDir = simd_normalize(SIMD3<Float>(-0.52, 0.62, 0.59))
    for j in 0..<size { for i in 0..<size {
        var acc = SIMD4<Float>(0, 0, 0, 0)
        for sy in 0..<2 { for sx in 0..<2 {
            let x = (Float(i) + 0.25 + 0.5 * Float(sx) - cx) / radius
            let y = (Float(size - 1 - j) + 0.25 + 0.5 * Float(sy) - cy) / radius
            let r2 = x * x + y * y
            if r2 >= 1 { continue }
            let r = sqrt(r2), nz = sqrt(1 - r2)
            // the world inside: a fisheye view of the photo, magnified in the middle, squeezed at the rim
            let k = r > 1e-5 ? (asin(r) / (.pi / 2)) / r : 2 / .pi
            let u = 0.5 + x * k * 0.47, v = 0.5 + y * k * 0.47 - 0.02
            var col = photo.sample(u, v)
            col = col * col * (3 - 2 * col) * 0.35 + col * 0.72     // a little contrast
            // glass thickness: deeper and cooler towards the rim
            let edge = pow(r, 5)
            col = col * (1 - 0.70 * edge) + SIMD3<Float>(0.07, 0.02, 0.18) * (0.70 * edge)
            // light gathered on the far side from the key (the bright inner crescent of a glass ball)
            let opp = max(-(x * keyDir.x + y * keyDir.y) / 0.81, 0)
            let crescent = smooth(0.55, 0.98, r) * pow(opp, 3) * (1 - smooth(0.965, 1.0, r))
            col += SIMD3<Float>(1.0, 0.72, 0.42) * crescent * 0.85
            // reflections of the studio: fresnel sky, a soft box window, a small hot spot
            let fres = 0.04 + 0.96 * pow(1 - nz, 5)
            let refl = SIMD3<Float>(2 * nz * x, 2 * nz * y, 2 * nz * nz - 1)
            let sky = SIMD3<Float>(0.80, 0.86, 1.0) * smooth(-0.3, 0.9, refl.y) + SIMD3<Float>(0.30, 0.16, 0.30) * (1 - smooth(-0.3, 0.9, refl.y))
            col = col * (1 - fres * 0.75) + sky * fres * 0.75
            // soft box: a rounded window in the upper left, bent by the sphere
            let bx = (x + 0.42) / 0.20 - (y - 0.50) * 0.9, by = (y - 0.50) / 0.15 + (x + 0.42) * 1.3
            let win = (1 - smooth(0.62, 1.0, pow(pow(abs(bx), 3) + pow(abs(by), 3), 1 / 3)))
            let winFade = 0.55 + 0.45 * smooth(-1, 1, by)
            col += SIMD3<Float>(1, 1, 1) * win * 0.66 * winFade
            let spec = pow(max(simd_dot(refl, keyDir), 0), 900)
            col += SIMD3<Float>(1, 1, 1) * spec * 1.2
            // small bounce highlight low on the right
            let b2 = SIMD2<Float>(x - 0.52, y + 0.60)
            col += SIMD3<Float>(1.0, 0.9, 0.8) * exp(-simd_dot(b2, b2) / 0.006) * 0.35
            // thin bright rim
            col += SIMD3<Float>(0.9, 0.8, 1.0) * smooth(0.93, 1.0, r) * 0.22 * smooth(-0.6, 0.8, y)
            acc += SIMD4<Float>(simd_min(col, SIMD3<Float>(1, 1, 1)), 1)
        } }
        let a = acc.w / 4
        if a > 0 {
            let o = (j * size + i) * 4
            out[o] = UInt8(min(acc.x / 4, 1) * 255); out[o + 1] = UInt8(min(acc.y / 4, 1) * 255)
            out[o + 2] = UInt8(min(acc.z / 4, 1) * 255); out[o + 3] = UInt8(a * 255)
        }
    } }
    let ball = out.withUnsafeMutableBytes { buf -> CGImage in
        CGContext(data: buf.baseAddress, width: size, height: size, bitsPerComponent: 8, bytesPerRow: size * 4, space: sRGB,
                  bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)!.makeImage()!
    }
    // floor: contact shadow and the warm light the ball focuses onto it
    let c = makeCtx(size, size), S = CGFloat(size)
    let floorY = CGFloat(cy - radius) + S * 0.012
    func ellipse(_ stops: [Stop], _ cxr: CGFloat, _ rw: CGFloat, _ rh: CGFloat, dy: CGFloat = 0) {
        c.saveGState()
        c.translateBy(x: S * cxr, y: floorY + dy); c.scaleBy(x: 1, y: rh / rw)
        radial(c, stops, at: .zero, radius: S * rw)
        c.restoreGState()
    }
    ellipse([(0, 0x05021A, 0.70), (0.55, 0x05021A, 0.38), (1, 0x05021A, 0)], 0.53, 0.235, 0.055)
    c.setBlendMode(.screen)
    ellipse([(0, 0xFFC56A, 0.95), (0.4, 0xFF7E4A, 0.55), (1, 0xFF4E7A, 0)], 0.545, 0.122, 0.028, dy: -S * 0.004)
    c.setBlendMode(.normal)
    c.draw(ball, in: CGRect(x: 0, y: 0, width: S, height: S))
    return c.makeImage()!
}

// MARK: - Round 3 helpers

func spow(_ x: Float, _ e: Float) -> Float { x < 0 ? -pow(-x, e) : pow(x, e) }

/// Seeded generator, so every procedural detail can be reproduced.
struct LCG {
    var s: UInt64
    init(_ seed: UInt64) { s = seed &* 6364136223846793005 &+ 1442695040888963407 }
    mutating func next() -> Float {
        s = s &* 6364136223846793005 &+ 1442695040888963407
        return Float((s >> 33) & 0xFFFFFF) / Float(0x1000000)
    }
}

/// Adds about `amount` levels of monochrome noise to an opaque image (keeps gradients from banding in 8 bits).
func grain(_ img: CGImage, amount: Float = 1.6, seed: UInt64 = 7) -> CGImage {
    let w = img.width, h = img.height
    var px = [UInt8](repeating: 0, count: w * h * 4)
    var rng = LCG(seed)
    return px.withUnsafeMutableBytes { buf -> CGImage in
        let c = CGContext(data: buf.baseAddress, width: w, height: h, bitsPerComponent: 8, bytesPerRow: w * 4, space: sRGB,
                          bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)!
        c.draw(img, in: CGRect(x: 0, y: 0, width: w, height: h))
        let p = buf.bindMemory(to: UInt8.self)
        for i in 0..<(w * h) {
            let n = (rng.next() + rng.next() - 1) * amount
            for k in 0..<3 { p[i * 4 + k] = UInt8(min(max(Float(p[i * 4 + k]) + n, 0), 255).rounded()) }
        }
        return c.makeImage()!
    }
}

/// Flat-shaded mesh: every triangle keeps its own normal (folded paper, cut stone).
func faceted(_ tris: [[SIMD3<Float>]]) -> SCNGeometry {
    var pos = [SCNVector3](), nrm = [SCNVector3](), idx = [Int32]()
    for t in tris {
        var n = simd_cross(t[1] - t[0], t[2] - t[0])
        let len = simd_length(n)
        n = len > 1e-9 ? n / len : SIMD3<Float>(0, 1, 0)
        for v in t {
            idx.append(Int32(pos.count))
            pos.append(SCNVector3(CGFloat(v.x), CGFloat(v.y), CGFloat(v.z)))
            nrm.append(SCNVector3(CGFloat(n.x), CGFloat(n.y), CGFloat(n.z)))
        }
    }
    return SCNGeometry(sources: [SCNGeometrySource(vertices: pos), SCNGeometrySource(normals: nrm)],
                       elements: [SCNGeometryElement(indices: idx, primitiveType: .triangles)])
}

func colour(_ hex: UInt32) -> NSColor { NSColor(cgColor: rgb(hex))! }

/// Studio with a single soft box (one window reflection) and a faint cool wall on the right.
func quietEnvironment(box: CGFloat = 1.0, strip: CGFloat = 0.0) -> CGImage {
    let w = 1024, h = 512
    let c = makeCtx(w, h)
    linear(c, [(0, 0x8E90A6, 1), (0.45, 0x7C7E90, 1), (0.55, 0x4E4A58, 1), (1, 0x2E2630, 1)], from: CGPoint(x: 0, y: h), to: .zero)
    func soft(_ x: CGFloat, _ y: CGFloat, _ rw: CGFloat, _ rh: CGFloat, _ a: CGFloat, _ hex: UInt32) {
        guard a > 0 else { return }
        c.saveGState()
        c.setShadow(offset: .zero, blur: 30, color: rgb(hex, a))
        c.setFillColor(rgb(hex, a))
        c.addPath(roundedRect(CGRect(x: x * CGFloat(w), y: y * CGFloat(h), width: rw * CGFloat(w), height: rh * CGFloat(h)), 22))
        c.fillPath()
        c.restoreGState()
    }
    soft(0.30, 0.64, 0.13, 0.22, box, 0xFFF8EE)
    soft(0.58, 0.56, 0.06, 0.22, strip, 0xCFE0FF)
    return c.makeImage()!
}

// MARK: - Round 3, concept 1: Persimmon (the fruit, leaning, one calyx leaf lifted)

let k3R: Float = 2.42, k3Ry: Float = 1.78

func kaki3(_ az: Float, _ pol: Float) -> SIMD3<Float> {
    let s = sin(pol), c = cos(pol)
    let lobes: Float = 1 + 0.062 * cos(4 * az) * s * s
    let rho = k3R * pow(s, 0.70) * lobes
    var y = k3Ry * spow(c, 0.80)
    let d = exp(-pow(rho / 0.95, 2))
    y += c > 0 ? -0.26 * d : 0.12 * d
    return SIMD3(rho * sin(az), y, rho * cos(az))
}

/// Height of the upper skin at distance `rho` from the axis (lobes ignored: the calyx floats a hair above).
func kaki3Top(_ rho: Float) -> Float {
    let s = pow(min(rho / k3R, 1), 1 / 0.70)
    let c = sqrt(max(1 - s * s, 0))
    return k3Ry * pow(c, 0.80) - 0.26 * exp(-pow(rho / 0.95, 2))
}

func persimmonSkin() -> CGImage {
    let w = 64, h = 1024
    let c = makeCtx(w, h)
    // image top = the fruit's top: sunlit orange on the shoulder, deeper and redder towards the base
    linear(c, [(0, 0xF6982C, 1), (0.22, 0xEE7A1E, 1), (0.55, 0xDF5A16, 1), (0.85, 0xBC4010, 1), (1, 0xA2330E, 1)],
           from: CGPoint(x: 0, y: h), to: .zero)
    return c.makeImage()!
}

func persimmonNode(leafColour: UInt32 = 0x8C9644) -> SCNNode {
    let group = SCNNode()
    let fruit = surface(200, 140, wrapU: true) { u, v in kaki3(u * 2 * .pi, max(1 - v, 0.0005) * .pi) }
    let skin = pbr(persimmonSkin(), roughness: 0.46, clearCoat: 0.55, emission: colour(0xB8350A), emissionIntensity: 0.16)
    skin.clearCoatRoughness.contents = 0.20
    // light passing through the flesh at grazing angles, stronger on the side away from the key
    skin.shaderModifiers = [.surface: """
        float rim = pow(1.0 - clamp(dot(normalize(_surface.view), _surface.normal), 0.0, 1.0), 2.6);
        float away = clamp(0.55 + 0.45 * (_surface.normal.x - _surface.normal.y), 0.0, 1.0);
        _surface.emission.rgb += vec3(1.0, 0.42, 0.10) * rim * (0.22 + 0.38 * away);
        """]
    fruit.materials = [skin]
    group.addChildNode(SCNNode(geometry: fruit))
    // calyx: four broad leaves lying on the shoulder; the front right one is lifted
    let leafMat = pbr(colour(leafColour), roughness: 0.72)
    leafMat.isDoubleSided = true
    for k in 0..<4 {
        let lifted = k == 1
        let leaf = surface(44, 28) { s, t in
            let a = (t - 0.5) * 2
            let width = 1.02 * pow(sin(.pi * pow(s, 0.55)), 0.70) * (1 - 0.32 * s)
            let reach: Float = lifted ? 1.80 * (s - 0.20 * s * s * s) : 1.98 * s
            let rho = reach
            let x = a * width
            var y = kaki3Top(min(sqrt(rho * rho + x * x), k3R * 0.985)) + 0.06
            y += lifted ? 1.30 * pow(s, 2.0) : 0.34 * pow(s, 4.0)
            y += 0.10 * a * a * width
            return SIMD3(x, y, rho)
        }
        leaf.materials = [leafMat]
        let n = SCNNode(geometry: leaf)
        n.eulerAngles = SCNVector3(0, deg(40 + 90 * CGFloat(k)), 0)
        group.addChildNode(n)
    }
    let stem = SCNCone(topRadius: 0.13, bottomRadius: 0.20, height: 0.42)
    stem.materials = [pbr(colour(0x7A6238), roughness: 0.75)]
    let stemNode = SCNNode(geometry: stem)
    stemNode.position = SCNVector3(0, CGFloat(kaki3Top(0)) + 0.24, 0)
    group.addChildNode(stemNode)
    return group
}

func renderPersimmon() -> CGImage {
    let (scene, cam) = baseScene(keyIntensity: 980, envIntensity: 1.0)
    scene.lightingEnvironment.contents = quietEnvironment(box: 0.95, strip: 0.0)
    let fruit = persimmonNode()
    fruit.eulerAngles = SCNVector3(deg(27), deg(-24), deg(-9))
    fruit.position = SCNVector3(-0.10, 0.30, 0)
    fruit.scale = SCNVector3(0.93, 0.93, 0.93)
    scene.rootNode.addChildNode(fruit)
    return snapshot(scene, cam)
}

// MARK: - Round 3, concept 2: Paper (the persimmon folded from paper)

func renderPaper() -> CGImage {
    let (scene, cam) = baseScene(keyIntensity: 1050, envIntensity: 0.75)
    scene.lightingEnvironment.contents = quietEnvironment(box: 0.5)
    let group = SCNNode()
    let sides = 8
    let rings: [(Float, Float)] = [(1.30, 0.70), (1.12, 1.95), (0.20, 2.50), (-0.92, 2.22), (-1.62, 1.20)]   // y, radius
    func ring(_ i: Int, _ k: Int) -> SIMD3<Float> {
        let a = (Float(k % sides) + 0.5) / Float(sides) * 2 * .pi
        let r = rings[i].1 * (k % 2 == 0 ? 1.0 : 0.93)
        return SIMD3(r * sin(a), rings[i].0, r * cos(a))
    }
    var tris = [[SIMD3<Float>]]()
    for i in 0..<(rings.count - 1) { for k in 0..<sides {
        let a = ring(i, k), b = ring(i, k + 1), c = ring(i + 1, k), d = ring(i + 1, k + 1)
        tris.append([a, c, b]); tris.append([b, c, d])
    } }
    let top = SIMD3<Float>(0, 1.12, 0), bottom = SIMD3<Float>(0, -1.62, 0)
    for k in 0..<sides {
        tris.append([top, ring(0, k), ring(0, k + 1)])
        tris.append([bottom, ring(rings.count - 1, k + 1), ring(rings.count - 1, k)])
    }
    let body = faceted(tris)
    let paper = pbr(colour(0xDD5A1C), roughness: 0.66, emission: colour(0xB8380C), emissionIntensity: 0.10)
    paper.isDoubleSided = true
    body.materials = [paper]
    group.addChildNode(SCNNode(geometry: body))
    // calyx: four folded flaps, one standing up
    var flaps = [[SIMD3<Float>]]()
    for k in 0..<4 {
        let a = (Float(k) + 0.30) / 4 * 2 * .pi
        func at(_ r: Float, _ da: Float, _ y: Float) -> SIMD3<Float> { SIMD3(r * sin(a + da), y, r * cos(a + da)) }
        let centre = SIMD3<Float>(0, 1.40, 0)
        let l = at(1.05, -0.74, 1.36), r = at(1.05, 0.74, 1.36)
        let tip = k == 1 ? at(1.55, 0, 2.55) : at(2.35, 0, 1.10)
        flaps.append([centre, l, tip]); flaps.append([centre, tip, r])
    }
    let calyx = faceted(flaps)
    let leafPaper = pbr(colour(0x8C9644), roughness: 0.7)
    leafPaper.isDoubleSided = true
    calyx.materials = [leafPaper]
    group.addChildNode(SCNNode(geometry: calyx))
    group.eulerAngles = SCNVector3(deg(27), deg(-20), deg(-9))
    group.position = SCNVector3(-0.05, 0.18, 0)
    scene.rootNode.addChildNode(group)
    return snapshot(scene, cam)
}

// MARK: - Round 3, concept 3: Stamp (a perforated stamp that shows the persimmon)

func stampPath(_ w: CGFloat, _ h: CGFloat, bite: CGFloat, nx: Int, ny: Int) -> NSBezierPath {
    let p = NSBezierPath()
    let px = w / CGFloat(nx), py = h / CGFloat(ny)
    p.move(to: NSPoint(x: -w / 2, y: h / 2))
    for i in 0..<nx {
        let cx = -w / 2 + (CGFloat(i) + 0.5) * px
        p.line(to: NSPoint(x: cx - bite, y: h / 2))
        p.appendArc(withCenter: NSPoint(x: cx, y: h / 2), radius: bite, startAngle: 180, endAngle: 360, clockwise: false)
    }
    p.line(to: NSPoint(x: w / 2, y: h / 2))
    for i in 0..<ny {
        let cy = h / 2 - (CGFloat(i) + 0.5) * py
        p.line(to: NSPoint(x: w / 2, y: cy + bite))
        p.appendArc(withCenter: NSPoint(x: w / 2, y: cy), radius: bite, startAngle: 90, endAngle: 270, clockwise: false)
    }
    p.line(to: NSPoint(x: w / 2, y: -h / 2))
    for i in 0..<nx {
        let cx = w / 2 - (CGFloat(i) + 0.5) * px
        p.line(to: NSPoint(x: cx + bite, y: -h / 2))
        p.appendArc(withCenter: NSPoint(x: cx, y: -h / 2), radius: bite, startAngle: 0, endAngle: 180, clockwise: false)
    }
    p.line(to: NSPoint(x: -w / 2, y: -h / 2))
    for i in 0..<ny {
        let cy = -h / 2 + (CGFloat(i) + 0.5) * py
        p.line(to: NSPoint(x: -w / 2, y: cy - bite))
        p.appendArc(withCenter: NSPoint(x: -w / 2, y: cy), radius: bite, startAngle: 270, endAngle: 450, clockwise: false)
    }
    p.close()
    p.flatness = 0.002
    return p
}

func renderStamp() -> CGImage {
    let fruit = renderPersimmon()
    let (scene, cam) = baseScene(keyIntensity: 900, envIntensity: 0.8)
    scene.lightingEnvironment.contents = quietEnvironment(box: 0.7)
    let w: CGFloat = 3.9, h: CGFloat = 4.7, depth: CGFloat = 0.16
    let slab = SCNShape(path: stampPath(w, h, bite: 0.21, nx: 6, ny: 7), extrusionDepth: depth)
    slab.chamferRadius = 0.03; slab.chamferMode = .both
    slab.materials = [pbr(colour(0xFFF4E4), roughness: 0.62, emission: colour(0xFFE8CC), emissionIntensity: 0.10)]
    let node = SCNNode(geometry: slab)
    // the picture: the fruit on an apricot field, light from the upper left
    let tw = 1024, th = Int(1024 * (h - 0.92) / (w - 0.92))
    let c = makeCtx(tw, th), TW = CGFloat(tw), TH = CGFloat(th)
    linear(c, [(0, 0xFFD9A6, 1), (0.5, 0xFFC27A, 1), (1, 0xF2A04A, 1)], from: CGPoint(x: 0, y: TH), to: CGPoint(x: TW, y: 0))
    c.setBlendMode(.screen)
    radial(c, [(0, 0xFFF1D6, 0.75), (1, 0xFFF1D6, 0)], at: CGPoint(x: TW * 0.30, y: TH * 0.72), radius: TW * 0.62)
    c.setBlendMode(.normal)
    let fr = CGRect(x: TW * 0.5 - TW * 0.98, y: TH * 0.48 - TW * 0.98, width: TW * 1.96, height: TW * 1.96)
    c.saveGState()
    c.translateBy(x: TW * 0.57, y: TH * 0.48 - TW * 0.425); c.scaleBy(x: 1, y: 0.22)
    radial(c, [(0, 0x7A2606, 0.60), (0.6, 0x7A2606, 0.26), (1, 0x7A2606, 0)], at: .zero, radius: TW * 0.50)
    c.restoreGState()
    c.draw(fruit, in: fr)
    let picture = c.makeImage()!
    let face = SCNPlane(width: w - 0.92, height: h - 0.92)
    face.cornerRadius = 0.06
    face.materials = [pbr(picture, roughness: 0.42, clearCoat: 0.25, emission: picture, emissionIntensity: 0.42)]
    let faceNode = SCNNode(geometry: face)
    faceNode.position = SCNVector3(0, 0, depth / 2 + 0.004)
    node.addChildNode(faceNode)
    node.eulerAngles = SCNVector3(deg(-16), deg(17), deg(8))
    node.position = SCNVector3(-0.05, 0.10, 0)
    scene.rootNode.addChildNode(node)
    return snapshot(scene, cam)
}

// MARK: - Round 3, concept 4: Lift (a wall of tiles with one lifted and lit)

func renderLift() -> CGImage {
    let (scene, cam) = baseScene(keyIntensity: 950, envIntensity: 0.9)
    scene.lightingEnvironment.contents = quietEnvironment(box: 0.8)
    let board = SCNNode()
    let tones: [UInt32] = [0x6A53BD, 0xA83E12, 0xF2A548, 0xCC4A1E, 0x422B83, 0xB0A6ED, 0xF2805A, 0x6A53BD, 0xCC4A1E]
    let pitch: CGFloat = 1.34, side: CGFloat = 1.18
    var n = 0
    for j in 0..<3 { for i in 0..<3 {
        let lit = i == 2 && j == 2
        let box = SCNBox(width: side, height: side, length: 0.34, chamferRadius: 0.12)
        box.chamferSegmentCount = 8
        if lit {
            let m = pbr(colour(0xF0763A), roughness: 0.25, clearCoat: 1, emission: colour(0xFF9A4A), emissionIntensity: 0.55)
            box.materials = [m]
        } else {
            box.materials = [pbr(colour(tones[n]), roughness: 0.55, clearCoat: 0.2, emission: colour(tones[n]), emissionIntensity: 0.10)]
        }
        let t = SCNNode(geometry: box)
        t.position = SCNVector3(CGFloat(i - 1) * pitch, CGFloat(j - 1) * pitch, lit ? 1.0 : 0)
        if lit { t.eulerAngles = SCNVector3(deg(8), deg(-10), deg(6)) }
        board.addChildNode(t)
        n += 1
    } }
    board.eulerAngles = SCNVector3(0, 0, deg(34))
    let group = SCNNode(); group.addChildNode(board)
    group.eulerAngles = SCNVector3(deg(-50), 0, 0)
    group.position = SCNVector3(0, -0.25, 0)
    scene.rootNode.addChildNode(group)
    return snapshot(scene, cam)
}

// MARK: - Round 3, concept 5: Moth (a moth whose wings are two prints)

func wingPicture(_ flip: Bool) -> CGImage {
    let w = 768, h = 1000
    let c = makeCtx(w, h), W = CGFloat(w), H = CGFloat(h)
    // a colour field, no scene: warm light pooling towards the body side
    linear(c, [(0, 0xF2A548, 1), (0.45, 0xE8641E, 1), (1, 0xA83E12, 1)], from: CGPoint(x: flip ? 0 : W, y: H), to: CGPoint(x: flip ? W : 0, y: 0))
    c.setBlendMode(.screen)
    radial(c, [(0, 0xFFD9A0, 0.80), (0.5, 0xFFB764, 0.30), (1, 0xFFB764, 0)], at: CGPoint(x: flip ? W * 0.18 : W * 0.82, y: H * 0.74), radius: W * 0.80)
    c.setBlendMode(.normal)
    return grain(c.makeImage()!, amount: 2.0, seed: flip ? 11 : 12)
}

func renderMoth() -> CGImage {
    let (scene, cam) = baseScene(keyIntensity: 950, envIntensity: 0.8)
    scene.lightingEnvironment.contents = quietEnvironment(box: 0.7)
    let group = SCNNode()
    let ww: CGFloat = 2.35, wh: CGFloat = 3.05, depth: CGFloat = 0.20, corner: CGFloat = 0.42, border: CGFloat = 0.17
    for side in [-1.0, 1.0] as [CGFloat] {
        let path = NSBezierPath(roundedRect: NSRect(x: -ww / 2, y: -wh / 2, width: ww, height: wh), xRadius: corner, yRadius: corner)
        path.flatness = 0.002
        let slab = SCNShape(path: path, extrusionDepth: depth)
        slab.chamferRadius = 0.05; slab.chamferMode = .both
        slab.materials = [pbr(colour(0xFFF4E4), roughness: 0.6, emission: colour(0xFFE8CC), emissionIntensity: 0.10)]
        let wing = SCNNode(geometry: slab)
        let pic = wingPicture(side < 0)
        let face = SCNPlane(width: ww - 2 * border, height: wh - 2 * border)
        face.cornerRadius = corner - border; face.cornerSegmentCount = 32
        face.materials = [pbr(pic, roughness: 0.40, clearCoat: 0.30, emission: pic, emissionIntensity: 0.30)]
        let faceNode = SCNNode(geometry: face); faceNode.position = SCNVector3(0, 0, depth / 2 + 0.005)
        wing.addChildNode(faceNode)
        // hinge at the wing's inner lower corner: splay outwards, then lift the outer edge towards the viewer
        let hinge = SCNNode()
        wing.position = SCNVector3(side * (ww / 2 + 0.02), wh / 2 - 0.55, 0)
        hinge.addChildNode(wing)
        hinge.eulerAngles = SCNVector3(0, -side * deg(20), -side * deg(40))
        hinge.position = SCNVector3(side * 0.22, -0.95, 0)
        group.addChildNode(hinge)
    }
    let fur = pbr(colour(0xFEDEBD), roughness: 0.85, emission: colour(0xF2A548), emissionIntensity: 0.12)
    let body = SCNCapsule(capRadius: 0.27, height: 2.3); body.materials = [fur]
    let bodyNode = SCNNode(geometry: body); bodyNode.position = SCNVector3(0, -0.30, 0.34)
    group.addChildNode(bodyNode)
    let head = SCNSphere(radius: 0.31); head.materials = [fur]
    let headNode = SCNNode(geometry: head); headNode.position = SCNVector3(0, 0.95, 0.36)
    group.addChildNode(headNode)
    for side in [-1.0, 1.0] as [CGFloat] {      // broad feathered antennae, the mark of a moth
        let p = NSBezierPath()
        p.move(to: NSPoint(x: 0, y: 0))
        p.curve(to: NSPoint(x: 0.06, y: 1.15), controlPoint1: NSPoint(x: 0.20, y: 0.30), controlPoint2: NSPoint(x: 0.22, y: 0.90))
        p.curve(to: NSPoint(x: 0, y: 0), controlPoint1: NSPoint(x: -0.06, y: 0.80), controlPoint2: NSPoint(x: -0.08, y: 0.30))
        p.flatness = 0.002
        let a = SCNShape(path: p, extrusionDepth: 0.08); a.materials = [fur]
        let n = SCNNode(geometry: a)
        n.position = SCNVector3(side * 0.18, 1.30, 0.36)
        n.eulerAngles = SCNVector3(0, side < 0 ? deg(180) : 0, 0)
        let holder = SCNNode(); holder.addChildNode(n)
        n.position = SCNVector3(0, 0, 0)
        holder.position = SCNVector3(side * 0.14, 1.12, 0.36)
        holder.eulerAngles = SCNVector3(0, 0, -side * deg(48))
        group.addChildNode(holder)
    }
    group.eulerAngles = SCNVector3(deg(-12), deg(13), deg(-7))
    group.position = SCNVector3(0.0, 0.30, 0)
    group.scale = SCNVector3(0.86, 0.86, 0.86)
    scene.rootNode.addChildNode(group)
    return snapshot(scene, cam)
}

// MARK: - Round 4: six finalists in three families
//
//   glassfan, prism      A. colourful glass abstract (drawn in CoreGraphics, real mixing where panes overlap)
//   notch, peel          B. one photo object that holds a photographic-looking image
//   diecut, glasskaki    C. the persimmon made photo-literal

/// A "photograph": a rendered scene with depth, light and atmosphere. Seeded, never a real photo.
func richPhoto(_ kind: String, _ w: Int, _ h: Int, seed: UInt64 = 3) -> CGImage {
    let c = makeCtx(w, h), W = CGFloat(w), H = CGFloat(h)
    var rng = LCG(seed)
    func r() -> CGFloat { CGFloat(rng.next()) }
    if kind == "bokeh" {      // lights out of focus at dusk
        linear(c, [(0, 0x1A1440, 1), (0.6, 0x2A1238, 1), (1, 0x4A1A1E, 1)], from: CGPoint(x: 0, y: H), to: CGPoint(x: W, y: 0))
        let tones: [UInt32] = [0xFF8A3C, 0xFFB764, 0xFF5C8C, 0xFFD9A0, 0xF2805A, 0x8A7CFF]
        c.setBlendMode(.screen)
        for k in 0..<64 {
            let rad = W * (0.035 + 0.085 * r() * r()), x = W * r(), y = H * (0.08 + 0.84 * r())
            let tone = tones[k % tones.count], a = 0.16 + 0.34 * r()
            let rect = CGRect(x: x - rad, y: y - rad, width: 2 * rad, height: 2 * rad)
            c.setFillColor(rgb(tone, a)); c.fillEllipse(in: rect)
            c.setStrokeColor(rgb(tone, a * 0.9)); c.setLineWidth(rad * 0.10); c.strokeEllipse(in: rect.insetBy(dx: rad * 0.05, dy: rad * 0.05))
        }
        radial(c, [(0, 0xFFE2B0, 0.55), (1, 0xFFE2B0, 0)], at: CGPoint(x: W * 0.36, y: H * 0.60), radius: W * 0.5)
        c.setBlendMode(.normal)
        return grain(c.makeImage()!, amount: 2.5, seed: seed)
    }
    // "lake": last light over water, clouds lit from below, far ridges in haze, a dark bank in front
    let hz = H * 0.37, sun = CGPoint(x: W * 0.60, y: hz + H * 0.045)
    linear(c, [(0, 0x322A6E, 1), (0.30, 0x8A3E7E, 1), (0.52, 0xE8566A, 1), (0.74, 0xFF8A3C, 1), (1, 0xFFE2A0, 1)], from: CGPoint(x: 0, y: H), to: CGPoint(x: 0, y: hz))
    c.setBlendMode(.screen)
    radial(c, [(0, 0xFFD27A, 0.80), (0.35, 0xFF9A4A, 0.30), (1, 0xFF9A4A, 0)], at: sun, radius: W * 0.70)
    c.setBlendMode(.normal)
    for _ in 0..<30 {       // clouds: a darker body, a rim of light on the side of the sun
        let cw = W * (0.10 + 0.30 * r()), ch = H * (0.010 + 0.030 * r()), x = W * (r() * 1.2 - 0.1), y = hz + H * (0.10 + 0.50 * r())
        let near = 1 - min(abs(y - sun.y) / (H * 0.6), 1)
        c.saveGState(); c.translateBy(x: x, y: y); c.scaleBy(x: 1, y: ch / cw)
        radial(c, [(0, 0x6A3468, 0.40), (0.6, 0x6A3468, 0.18), (1, 0x6A3468, 0)], at: .zero, radius: cw)
        c.setBlendMode(.screen)
        radial(c, [(0, 0xFFB078, 0.30 + 0.50 * near), (0.7, 0xFF7A6A, 0.12), (1, 0xFF7A6A, 0)], at: CGPoint(x: (sun.x - x) * 0.10, y: -cw * 0.55), radius: cw * 0.9)
        c.setBlendMode(.normal)
        c.restoreGState()
    }
    radial(c, [(0, 0xFFFFFF, 1), (0.7, 0xFFF2C8, 1), (1, 0xFFE2A0, 0)], at: sun, radius: W * 0.042)
    for (i, tone) in ([0xA8506E, 0x6E3466, 0x381C48] as [UInt32]).enumerated() {       // ridges
        let t = CGFloat(i), base = hz + H * (0.060 - 0.024 * t), amp = H * (0.030 + 0.012 * t), ph = r() * 6
        let p = CGMutablePath(); p.move(to: CGPoint(x: 0, y: hz))
        for s in 0...200 {
            let x = CGFloat(s) / 200
            let y = base + amp * (0.55 * sin(x * (4 + 2 * t) + ph) + 0.30 * sin(x * (11 + 3 * t) + ph * 2) + 0.15 * sin(x * 37 + ph * 3)) * (0.5 + 0.5 * abs(x - 0.60) * 1.6)
            p.addLine(to: CGPoint(x: x * W, y: max(y, hz)))
        }
        p.addLine(to: CGPoint(x: W, y: hz)); p.closeSubpath()
        c.saveGState(); c.addPath(p); c.clip()
        c.setFillColor(rgb(tone)); c.fill(CGRect(x: 0, y: 0, width: W, height: H))
        c.setBlendMode(.screen)
        radial(c, [(0, 0xFF9A5A, 0.55 - 0.15 * t), (1, 0xFF9A5A, 0)], at: CGPoint(x: sun.x, y: hz), radius: W * 0.5)
        c.setBlendMode(.normal); c.restoreGState()
    }
    c.saveGState(); c.clip(to: CGRect(x: 0, y: 0, width: W, height: hz))      // water
    linear(c, [(0, 0xFFC680, 1), (0.12, 0xF0803C, 1), (0.45, 0xB04A5A, 1), (1, 0x2A1A4A, 1)], from: CGPoint(x: 0, y: hz), to: .zero)
    c.setBlendMode(.screen)
    for k in 0..<34 {
        let t = CGFloat(k) / 33, y = hz - H * 0.006 - t * t * hz * 0.95
        let half = W * (0.035 + 0.20 * t) * (0.6 + 0.4 * r()), thick = H * (0.004 + 0.015 * t)
        c.setFillColor(rgb(0xFFF0C0, 0.70 - 0.40 * t))
        c.addPath(roundedRect(CGRect(x: sun.x - half + W * 0.05 * (r() - 0.5), y: y, width: half * 2, height: thick), thick / 2)); c.fillPath()
    }
    for _ in 0..<70 {
        let y = hz * r(), t = 1 - y / hz, len = W * (0.04 + 0.16 * r()) * (0.4 + t)
        c.setFillColor(rgb(0xFFB088, 0.05 + 0.10 * r()))
        c.fill(CGRect(x: W * r() - len / 2, y: y, width: len, height: H * (0.002 + 0.004 * t)))
    }
    radial(c, [(0, 0xFFC27A, 0.55), (1, 0xFFC27A, 0)], at: CGPoint(x: sun.x, y: hz), radius: W * 0.40)
    c.setBlendMode(.normal); c.restoreGState()
    let bank = CGMutablePath(); bank.move(to: .zero)        // near bank and reeds, almost black, a little violet
    for s in 0...60 { let x = CGFloat(s) / 60 * 0.46; bank.addLine(to: CGPoint(x: x * W, y: H * 0.13 * pow(1 - x / 0.46, 1.4) * (0.9 + 0.1 * sin(x * 60)))) }
    bank.closeSubpath(); c.addPath(bank); c.setFillColor(rgb(0x120A24)); c.fillPath()
    c.setStrokeColor(rgb(0x120A24)); c.setLineCap(.round)
    for _ in 0..<26 {
        let x = W * 0.34 * r(), base = H * 0.10 * (1 - x / (W * 0.46)), len = H * (0.05 + 0.10 * r())
        c.setLineWidth(W * (0.003 + 0.004 * r()))
        c.move(to: CGPoint(x: x, y: base)); c.addQuadCurve(to: CGPoint(x: x + W * 0.03 * (r() - 0.3), y: base + len), control: CGPoint(x: x, y: base + len * 0.6)); c.strokePath()
    }
    c.drawRadialGradient(gradient([(0, 0x000000, 0), (1, 0x0C0620, 0.42)]), startCenter: CGPoint(x: W * 0.55, y: H * 0.5), startRadius: W * 0.30,
                         endCenter: CGPoint(x: W / 2, y: H / 2), endRadius: W * 0.85, options: [.drawsAfterEndLocation])
    return grain(c.makeImage()!, amount: 2.2, seed: seed)
}

/// A flat face with planar texture coordinates over the bounding box of `pts` (fan around the centroid).
func planarFace(_ pts: [CGPoint], z: CGFloat) -> SCNGeometry {
    let xs = pts.map { $0.x }, ys = pts.map { $0.y }
    let x0 = xs.min()!, x1 = xs.max()!, y0 = ys.min()!, y1 = ys.max()!
    let mid = CGPoint(x: xs.reduce(0, +) / CGFloat(pts.count), y: ys.reduce(0, +) / CGFloat(pts.count))
    let all = [mid] + pts
    var idx = [Int32]()
    for i in 1...pts.count { idx += [0, Int32(i), Int32(i % pts.count + 1)] }
    return SCNGeometry(sources: [SCNGeometrySource(vertices: all.map { SCNVector3($0.x, $0.y, z) }),
                                 SCNGeometrySource(normals: all.map { _ in SCNVector3(0, 0, 1) }),
                                 SCNGeometrySource(textureCoordinates: all.map { CGPoint(x: ($0.x - x0) / (x1 - x0), y: 1 - ($0.y - y0) / (y1 - y0)) })],
                       elements: [SCNGeometryElement(indices: idx, primitiveType: .triangles)])
}
func polygonPath(_ pts: [CGPoint]) -> NSBezierPath {
    let p = NSBezierPath(); p.move(to: pts[0]); for q in pts.dropFirst() { p.line(to: q) }; p.close(); p.flatness = 0.002; return p
}
/// Glossy cover: the picture under glass, with a soft diagonal sheen baked in.
func underGlass(_ photo: CGImage) -> SCNMaterial {
    let g = makeCtx(photo.width, photo.height), GW = CGFloat(photo.width), GH = CGFloat(photo.height)
    g.draw(photo, in: CGRect(x: 0, y: 0, width: GW, height: GH))
    g.setBlendMode(.screen)
    linear(g, [(0, 0xFFFFFF, 0.26), (0.30, 0xFFFFFF, 0.09), (0.32, 0xFFFFFF, 0.0), (1, 0xFFFFFF, 0)], from: CGPoint(x: 0, y: GH), to: CGPoint(x: GW * 0.8, y: GH * 0.1))
    let img = g.makeImage()!
    let m = pbr(img, roughness: 0.22, clearCoat: 1, emission: img, emissionIntensity: 0.55)
    m.isDoubleSided = true
    return m
}

// B1. Notch: one thick glossy print with a bite out of its corner, a persimmon bead sitting in the bite
func renderNotch() -> CGImage {
    let (scene, cam) = baseScene(keyIntensity: 900, envIntensity: 0.9)
    scene.lightingEnvironment.contents = quietEnvironment(box: 0.9)
    func outline(_ half: CGFloat, _ corner: CGFloat, _ bite: CGFloat) -> [CGPoint] {
        var pts = [CGPoint]()
        func arc(_ cx: CGFloat, _ cy: CGFloat, _ rad: CGFloat, _ a0: CGFloat, _ a1: CGFloat) {
            for k in 0...24 { let a = (a0 + (a1 - a0) * CGFloat(k) / 24) * .pi / 180; pts.append(CGPoint(x: cx + rad * cos(a), y: cy + rad * sin(a))) }
        }
        arc(half, half, bite, 180, 270)                                  // the bite, concave, centred on the top right corner
        arc(half - corner, -half + corner, corner, 0, -90)
        arc(-half + corner, -half + corner, corner, -90, -180)
        arc(-half + corner, half - corner, corner, 180, 90)
        return pts
    }
    let half: CGFloat = 2.25, depth: CGFloat = 0.42
    let slab = SCNShape(path: polygonPath(outline(half, 0.62, 1.42)), extrusionDepth: depth)
    slab.chamferRadius = 0.08; slab.chamferMode = .both
    slab.materials = [pbr(colour(0xFFFBF4), roughness: 0.34, clearCoat: 0.8)]
    let node = SCNNode(geometry: slab)
    let face = planarFace(outline(half - 0.26, 0.40, 1.42 + 0.26), z: depth / 2 + 0.006)
    face.materials = [underGlass(richPhoto("lake", 1024, 1024))]
    node.addChildNode(SCNNode(geometry: face))
    let fruit = persimmonNode()          // the brand fruit sits in the bite
    fruit.scale = SCNVector3(0.36, 0.36, 0.36)
    fruit.eulerAngles = SCNVector3(deg(48), deg(-24), deg(-9))
    fruit.position = SCNVector3(half - 0.30, half - 0.34, 0.55)
    node.addChildNode(fruit)
    node.eulerAngles = SCNVector3(deg(-20), deg(18), deg(-5))
    node.position = SCNVector3(-0.22, -0.20, 0)
    node.scale = SCNVector3(0.90, 0.90, 0.90)
    scene.rootNode.addChildNode(node)
    return snapshot(scene, cam)
}

// B2. Peel: one print with its corner peeled back, a persimmon underside, a second picture beneath
func renderPeel() -> CGImage {
    let (scene, cam) = baseScene(keyIntensity: 900, envIntensity: 0.9)
    scene.lightingEnvironment.contents = quietEnvironment(box: 0.9)
    let side: Float = 4.5, R: Float = 0.66, start: Float = 0.62
    let px = 1536, P = CGFloat(px)
    let c = makeCtx(px, px)
    c.addPath(roundedRect(CGRect(x: 0, y: 0, width: P, height: P), P * 0.14)); c.clip()
    c.setFillColor(rgb(0xFFFBF4)); c.fill(CGRect(x: 0, y: 0, width: P, height: P))
    let inset = P * 0.05
    c.addPath(roundedRect(CGRect(x: inset, y: inset, width: P - 2 * inset, height: P - 2 * inset), P * 0.14 - inset)); c.clip()
    c.draw(richPhoto("lake", px, px), in: CGRect(x: 0, y: 0, width: P, height: P))
    c.setBlendMode(.screen)
    linear(c, [(0, 0xFFFFFF, 0.24), (0.30, 0xFFFFFF, 0.08), (0.32, 0xFFFFFF, 0), (1, 0xFFFFFF, 0)], from: CGPoint(x: 0, y: P), to: CGPoint(x: P * 0.8, y: P * 0.1))
    let front = c.makeImage()!
    let b = makeCtx(px, px)
    b.addPath(roundedRect(CGRect(x: 0, y: 0, width: P, height: P), P * 0.14)); b.clip()
    linear(b, [(0, 0xF2805A, 1), (0.5, 0xDC5518, 1), (1, 0xA83E12, 1)], from: CGPoint(x: P, y: 0), to: CGPoint(x: P * 0.45, y: P * 0.55))
    let back = b.makeImage()!
    let dir = SIMD2<Float>(1, -1) / sqrt(2)
    let sheet = { (u: Float, v: Float) -> SIMD3<Float> in
        let p = SIMD2<Float>((u - 0.5) * side, (v - 0.5) * side)
        let d = simd_dot(p, dir) - start
        if d <= 0 { return SIMD3(p.x, p.y, 0) }
        let onLine = p - dir * d, ang = d / R
        let q = onLine + dir * (R * sin(ang))
        return SIMD3(q.x, q.y, R * (1 - cos(ang)))
    }
    let frontGeo = surface(240, 240, sheet)
    let fm = pbr(front, roughness: 0.22, clearCoat: 1, emission: front, emissionIntensity: 0.50); fm.cullMode = .back
    frontGeo.materials = [fm]
    let backGeo = surface(240, 240) { u, v in sheet(u, v) }
    let bm = pbr(back, roughness: 0.38, clearCoat: 0.5, emission: back, emissionIntensity: 0.42); bm.cullMode = .front
    backGeo.materials = [bm]
    let group = SCNNode()
    group.addChildNode(SCNNode(geometry: frontGeo)); group.addChildNode(SCNNode(geometry: backGeo))
    let under = SCNPlane(width: CGFloat(side), height: CGFloat(side)); under.cornerRadius = CGFloat(side) * 0.14; under.cornerSegmentCount = 32
    let below = richPhoto("bokeh", 1024, 1024)
    under.materials = [pbr(below, roughness: 0.3, clearCoat: 0.6, emission: below, emissionIntensity: 0.55)]
    let underNode = SCNNode(geometry: under); underNode.position = SCNVector3(0.0, 0.0, -0.12)
    group.addChildNode(underNode)
    group.eulerAngles = SCNVector3(deg(-16), deg(14), deg(-5))
    group.scale = SCNVector3(0.94, 0.94, 0.94)
    scene.rootNode.addChildNode(group)
    return snapshot(scene, cam)
}

func kakiOutline(_ rx: CGFloat, _ ry: CGFloat, _ n: Int = 120) -> [CGPoint] {
    (0..<n).map { k in
        let a = CGFloat(k) / CGFloat(n) * 2 * .pi, e: CGFloat = 0.70
        return CGPoint(x: rx * pow(abs(cos(a)), e) * (cos(a) < 0 ? -1 : 1), y: ry * pow(abs(sin(a)), e) * (sin(a) < 0 ? -1 : 1))
    }
}

// C1. Diecut: a thick print cut in the persimmon's shape; the picture is the hero, the calyx is a clip on its top edge
func renderDiecut() -> CGImage {
    let (scene, cam) = baseScene(keyIntensity: 900, envIntensity: 0.9)
    scene.lightingEnvironment.contents = quietEnvironment(box: 0.9)
    let depth: CGFloat = 0.42
    let slab = SCNShape(path: polygonPath(kakiOutline(2.62, 2.08)), extrusionDepth: depth)
    slab.chamferRadius = 0.08; slab.chamferMode = .both
    slab.materials = [pbr(colour(0xFFFBF4), roughness: 0.34, clearCoat: 0.8)]
    let node = SCNNode(geometry: slab)
    let face = planarFace(kakiOutline(2.38, 1.84), z: depth / 2 + 0.006)
    face.materials = [underGlass(richPhoto("lake", 1280, 1024, seed: 9))]
    node.addChildNode(SCNNode(geometry: face))
    let leafMat = pbr(colour(0x9AA44C), roughness: 0.6, clearCoat: 0.2)
    func leaf(_ len: CGFloat, _ wid: CGFloat, _ angle: CGFloat, lift: CGFloat = 0) {
        let p = NSBezierPath(); p.move(to: .zero)
        p.curve(to: NSPoint(x: len, y: 0), controlPoint1: NSPoint(x: len * 0.25, y: wid), controlPoint2: NSPoint(x: len * 0.8, y: wid * 0.8))
        p.curve(to: .zero, controlPoint1: NSPoint(x: len * 0.8, y: -wid * 0.8), controlPoint2: NSPoint(x: len * 0.25, y: -wid))
        p.flatness = 0.002
        let g = SCNShape(path: p, extrusionDepth: 0.14); g.chamferRadius = 0.04; g.materials = [leafMat]
        let n = SCNNode(geometry: g)
        n.position = SCNVector3(0.25, 1.92, depth / 2 + 0.10 + lift)
        n.eulerAngles = SCNVector3(0, -lift * 0.9, deg(angle))
        node.addChildNode(n)
    }
    leaf(1.95, 0.60, 192); leaf(1.70, 0.58, -16); leaf(1.80, 0.52, 58, lift: 0.22)
    let stem = SCNCylinder(radius: 0.17, height: 0.34); stem.materials = [pbr(colour(0x7A6238), roughness: 0.7)]
    let stemNode = SCNNode(geometry: stem); stemNode.eulerAngles = SCNVector3(deg(90), 0, 0); stemNode.position = SCNVector3(0.25, 1.92, depth / 2 + 0.30)
    node.addChildNode(stemNode)
    node.eulerAngles = SCNVector3(deg(-18), deg(16), deg(-8))
    node.position = SCNVector3(-0.05, -0.22, 0)
    node.scale = SCNVector3(0.93, 0.93, 0.93)
    scene.rootNode.addChildNode(node)
    return snapshot(scene, cam)
}

// C2. Glass persimmon: the fruit as a glass body, a picture of last light inside it
func renderGlassKaki() -> CGImage {
    let (scene, cam) = baseScene(keyIntensity: 850, envIntensity: 1.1)
    scene.lightingEnvironment.contents = quietEnvironment(box: 1.0)
    let pose = SCNNode(); pose.eulerAngles = SCNVector3(deg(27), deg(-24), deg(-9))
    let m = pose.simdTransform
    let group = SCNNode()
    let fruit = surface(200, 140, wrapU: true, uvMap: { p in
        let q = m * SIMD4<Float>(p.x, p.y, p.z, 0)          // where this point lands on screen: the picture is seen through the body
        let rr = min(sqrt(q.x * q.x + q.y * q.y) / 2.5, 1), k: Float = 0.80 + 0.20 * rr
        return CGPoint(x: CGFloat(0.5 + q.x * k / 5.4), y: CGFloat(0.5 - (q.y + 0.25) * k / 4.2))
    }) { u, v in kaki3(u * 2 * .pi, max(1 - v, 0.0005) * .pi) }
    let inside = richPhoto("lake", 1280, 1024, seed: 9)
    let glass = pbr(colour(0x1A0A06), roughness: 0.10, clearCoat: 1, emission: inside, emissionIntensity: 1.0)
    glass.shaderModifiers = [.surface: """
        float facing = clamp(dot(normalize(_surface.view), _surface.normal), 0.0, 1.0);
        float edge = pow(1.0 - facing, 3.0);
        float away = clamp(0.5 + 0.5 * (_surface.normal.x - _surface.normal.y), 0.0, 1.0);
        _surface.emission.rgb = _surface.emission.rgb * (1.0 - 0.55 * edge) + vec3(1.0, 0.50, 0.16) * edge * (0.25 + 0.75 * away);
        """]
    fruit.materials = [glass]
    group.addChildNode(SCNNode(geometry: fruit))
    let whole = persimmonNode()
    for n in whole.childNodes.dropFirst() { group.addChildNode(n) }      // calyx and stem as on the round-3 fruit
    group.eulerAngles = pose.eulerAngles
    group.position = SCNVector3(-0.10, 0.30, 0)
    group.scale = SCNVector3(0.93, 0.93, 0.93)
    scene.rootNode.addChildNode(group)
    return snapshot(scene, cam)
}

/// One pane of coloured glass (canvas in dp x 12, y up). Translucent body, inner light, a bright lit edge, a darker far edge.
func glassPane(_ c: CGContext, path: CGPath, box: CGRect, tones: [UInt32], alpha: CGFloat, shadow: UInt32, shadowAlpha: CGFloat) {
    c.saveGState()
    c.setShadow(offset: CGSize(width: 14, height: -22), blur: 46, color: rgb(shadow, shadowAlpha))
    c.addPath(path); c.setFillColor(rgb(tones[1], alpha * 0.35)); c.fillPath()
    c.restoreGState()
    c.saveGState(); c.addPath(path); c.clip()
    linear(c, [(0, tones[0], alpha), (0.55, tones[1], alpha), (1, tones[2], alpha)], from: CGPoint(x: box.minX, y: box.maxY), to: CGPoint(x: box.maxX, y: box.minY))
    c.setBlendMode(.screen)
    radial(c, [(0, 0xFFFFFF, 0.46), (0.5, 0xFFFFFF, 0.14), (1, 0xFFFFFF, 0)], at: CGPoint(x: box.minX + box.width * 0.28, y: box.maxY - box.height * 0.22), radius: box.width * 0.85)
    c.setBlendMode(.multiply)
    radial(c, [(0, 0xFFFFFF, 0), (0.7, 0xFFFFFF, 0), (1, tones[2], 0.55)], at: CGPoint(x: box.minX + box.width * 0.30, y: box.maxY - box.height * 0.30), radius: box.width * 1.25)
    c.setBlendMode(.normal)
    c.addPath(path); c.setLineWidth(9); c.replacePathWithStrokedPath(); c.clip()      // lit edge: bright up left, faint down right
    linear(c, [(0, 0xFFFFFF, 0.92), (0.45, 0xFFFFFF, 0.30), (1, 0xFFFFFF, 0.10)], from: CGPoint(x: box.minX, y: box.maxY), to: CGPoint(x: box.maxX, y: box.minY))
    c.restoreGState()
}

// A1. Glass fan: three panes of coloured glass, fanned from one corner; the colours mix where they overlap
func drawGlassFan() -> CGImage {
    let c = makeCtx(1296, 1296); c.scaleBy(x: 1, y: 1)
    let pivot = CGPoint(x: 54 * 12, y: 32.5 * 12)
    let specs: [(CGFloat, [UInt32], CGFloat)] = [(25, [0x9C8CFF, 0x6248C8, 0x3B2A9A], 0.82), (2, [0xFF8AB8, 0xE8407E, 0xB02A78], 0.66), (-22, [0xFFB45A, 0xF05A1E, 0xCC4A1E], 0.66)]
    for (angle, tones, alpha) in specs {
        c.saveGState()
        c.translateBy(x: pivot.x, y: pivot.y); c.rotate(by: angle * .pi / 180)
        let box = CGRect(x: -16 * 12, y: -1.5 * 12, width: 32 * 12, height: 41 * 12)
        let path = roundedRect(box, 8.5 * 12)
        glassPane(c, path: path, box: box, tones: tones, alpha: alpha, shadow: 0x4A1C50, shadowAlpha: 0.42)
        if angle < 0 {        // the front pane holds a disc of light: the picture
            c.addPath(path); c.clip()
            c.setBlendMode(.screen)
            let sun = CGPoint(x: box.midX + 1.5 * 12, y: box.midY + 2 * 12)
            radial(c, [(0, 0xFFF6DC, 1), (0.42, 0xFFE9B8, 0.95), (0.50, 0xFFD890, 0.40), (1, 0xFFD890, 0)], at: sun, radius: 13.5 * 12)
            c.setBlendMode(.normal)
        }
        c.restoreGState()
    }
    return c.makeImage()!
}

// A2. Prism: a frame of clear glass; white light goes in, a fan of colour comes out
func drawPrism() -> CGImage {
    let c = makeCtx(1296, 1296), u: CGFloat = 12
    let mid = CGPoint(x: 54 * u, y: 54 * u)
    func quad(_ p: [CGPoint]) -> CGPath { let q = CGMutablePath(); q.addLines(between: p); q.closeSubpath(); return q }
    func ray(_ a0: CGFloat, _ a1: CGFloat, _ r0: CGFloat, _ r1: CGFloat, _ w0: CGFloat) -> CGPath {     // a wedge of light leaving the centre
        func pt(_ a: CGFloat, _ r: CGFloat) -> CGPoint { CGPoint(x: mid.x + r * u * cos(a * .pi / 180), y: mid.y + r * u * sin(a * .pi / 180)) }
        let n = CGPoint(x: -sin((a0 + a1) / 2 * .pi / 180) * w0 * u, y: cos((a0 + a1) / 2 * .pi / 180) * w0 * u)
        let s = pt((a0 + a1) / 2, r0)
        return quad([CGPoint(x: s.x - n.x, y: s.y - n.y), pt(a0, r1), pt(a1, r1), CGPoint(x: s.x + n.x, y: s.y + n.y)])
    }
    // white beam in, from the lower left
    c.saveGState(); c.addPath(ray(214, 222, 2, 31, 1.6)); c.clip()
    linear(c, [(0, 0xFFFFFF, 1), (1, 0xFFF0D8, 0.62)], from: mid, to: CGPoint(x: mid.x - 26 * u, y: mid.y - 18 * u))
    c.restoreGState()
    // the frame: a tilted rounded square ring of clear glass
    c.saveGState(); c.translateBy(x: mid.x, y: mid.y); c.rotate(by: 10 * .pi / 180)
    let outer = CGRect(x: -19.5 * u, y: -19.5 * u, width: 39 * u, height: 39 * u), inner = outer.insetBy(dx: 8.2 * u, dy: 8.2 * u)
    let ring = CGMutablePath(); ring.addPath(roundedRect(outer, 10.5 * u)); ring.addPath(roundedRect(inner, 4.5 * u))
    c.saveGState()
    c.setShadow(offset: CGSize(width: 14, height: -22), blur: 46, color: rgb(0x02040C, 0.55))
    c.addPath(ring); c.setFillColor(rgb(0xDCE6FF, 0.20)); c.fillPath(using: .evenOdd)
    c.restoreGState()
    c.addPath(ring); c.clip(using: .evenOdd)
    linear(c, [(0, 0xFFFFFF, 0.46), (0.5, 0xC8D6FF, 0.20), (1, 0x8090D0, 0.26)], from: CGPoint(x: outer.minX, y: outer.maxY), to: CGPoint(x: outer.maxX, y: outer.minY))
    for (rect, rad) in [(outer, 10.5 * u), (inner, 4.5 * u)] {
        c.saveGState(); c.addPath(roundedRect(rect, rad)); c.setLineWidth(9); c.replacePathWithStrokedPath(); c.clip()
        linear(c, [(0, 0xFFFFFF, 0.95), (0.5, 0xFFFFFF, 0.28), (1, 0xFFFFFF, 0.12)], from: CGPoint(x: rect.minX, y: rect.maxY), to: CGPoint(x: rect.maxX, y: rect.minY))
        c.restoreGState()
    }
    c.restoreGState()
    // colour out, to the upper right: four bands that overlap and add
    c.setBlendMode(.screen)
    let bands: [(CGFloat, CGFloat, UInt32)] = [(-4, 22, 0xFF5212), (16, 36, 0xFF9A2E), (30, 48, 0xFF6A8E), (42, 60, 0xA898F0)]
    for (a0, a1, tone) in bands {
        c.saveGState(); c.addPath(ray(a0, a1, 1.5, 32.5, 1.3)); c.clip()
        radial(c, [(0, 0xFFFFFF, 0.95), (0.16, tone, 0.95), (0.75, tone, 0.78), (1, tone, 0.50)], at: mid, radius: 33 * u)
        c.restoreGState()
    }
    radial(c, [(0, 0xFFFFFF, 0.95), (0.5, 0xFFE2B0, 0.45), (1, 0xFFE2B0, 0)], at: mid, radius: 6.5 * u)     // where the light turns
    c.setBlendMode(.normal)
    return c.makeImage()!
}

let round4: [(String, String, String)] = [       // concept, ground, family
    ("glassfan", "pearl", "A"), ("prism", "ink", "A"), ("notch", "light", "B"), ("peel", "dusk", "B"), ("diecut", "ember", "C"), ("glasskaki", "peach", "C"),
]

/// The sheet the owner picks from: six numbered icons, the six at 48 px, and one row under three masks.
func pickSheet(_ dir: String, _ outs: [String]) {
    let W = 2400, H = 1560
    let c = makeCtx(W, H)
    c.setFillColor(rgb(0xE9E7E4)); c.fill(CGRect(x: 0, y: 0, width: W, height: H))
    let tiles = round4.map { loadPNG("\(dir)/\($0.0)-tile.png") }
    let names = ["Glass fan", "Prism frame", "Notched print", "Peeled print", "Persimmon print", "Glass persimmon"]
    for (i, t) in tiles.enumerated() {
        let x = 90 + CGFloat(i) * 380, y: CGFloat = 1080
        drawMasked(c, t, "squircle", CGRect(x: x, y: y, width: 320, height: 320))
        label(c, "\(i + 1)", x: x, y: y + 350, size: 64, ink: 0x1D1B1A, weight: .bold)
        label(c, "\(round4[i].2)  \(names[i])", x: x + 56, y: y + 362, size: 26, ink: 0x5E5651, weight: .medium)
        // 48 px, real pixels, on light and dark
        for (k, paper) in ([0xF4F1EC, 0x14151A] as [UInt32]).enumerated() {
            let band = CGRect(x: x - 20, y: 760 + CGFloat(1 - k) * 110, width: 360, height: 100)
            c.setFillColor(rgb(paper)); c.addPath(roundedRect(band, 18)); c.fillPath()
            drawMasked(c, resized(t, 96, 96), "squircle", CGRect(x: band.minX + 40, y: band.midY - 24, width: 48, height: 48))
            drawMasked(c, resized(t, 96, 96), "circle", CGRect(x: band.minX + 130, y: band.midY - 24, width: 48, height: 48))
            drawMasked(c, resized(t, 48, 48), "squircle", CGRect(x: band.minX + 220, y: band.midY - 12, width: 24, height: 24))
        }
        // masks
        for (k, mask) in ["circle", "squircle", "teardrop"].enumerated() {
            drawMasked(c, resized(t, 384, 384), mask, CGRect(x: x + 64, y: 520 - CGFloat(k) * 220, width: 192, height: 192))
        }
    }
    label(c, "Round 4: answer with a number. Top: the six icons. Middle: 48 px and 24 px on light and dark. Below: circle, squircle and teardrop masks.", x: 90, y: 1500, size: 28, ink: 0x1D1B1A, weight: .medium)
    for o in outs { savePNG(c.makeImage()!, o) }
}

// MARK: - Round 3 floor shadow (for objects that stand on the tile)

/// Contact and cast shadow under a standing object, from its alpha bounds. Canvas units are pixels of the 1296 layer.
func floorShadow(_ c: CGContext, under object: CGImage, canvas: CGFloat, tint: UInt32) {
    let probe = 256
    let b = Bitmap(resized(object, probe, probe))
    var x0 = probe, x1 = 0, yBottom = 0
    for y in 0..<probe { for x in 0..<probe where b.px[(y * probe + x) * 4 + 3] > 128 {
        x0 = min(x0, x); x1 = max(x1, x); yBottom = max(yBottom, y)
    } }
    let k = canvas / CGFloat(probe)
    let width = CGFloat(x1 - x0) * k, mid = CGFloat(x0 + x1) / 2 * k
    let floorY = canvas - CGFloat(yBottom) * k + width * 0.050
    func ellipse(_ stops: [Stop], dx: CGFloat, rw: CGFloat, rh: CGFloat, dy: CGFloat = 0) {
        c.saveGState()
        c.translateBy(x: mid + width * dx, y: floorY + width * dy); c.scaleBy(x: 1, y: rh / rw)
        radial(c, stops, at: .zero, radius: width * rw)
        c.restoreGState()
    }
    ellipse([(0, tint, 0.62), (0.55, tint, 0.36), (1, tint, 0)], dx: 0.15, rw: 0.60, rh: 0.14, dy: -0.020)   // cast, soft, down and right
    ellipse([(0, tint, 0.78), (0.60, tint, 0.46), (1, tint, 0)], dx: 0.04, rw: 0.38, rh: 0.066)               // contact, tight
}

// MARK: - Layers

/// Foreground layer: the object and its soft shadows on a transparent 432 canvas.
func foreground(_ concept: String, _ object: CGImage, ground: String = "") -> CGImage {
    let big = 1296
    let c = makeCtx(big, big)
    let r = CGRect(x: 0, y: 0, width: big, height: big)
    let groundTint: [String: UInt32] = ["dusk": 0x0E0821, "ember": 0x200903, "light": 0x7A3A14, "pearl": 0x5A3A4A, "peach": 0x8A3A10, "ink": 0x02040C]
    let tint: UInt32 = groundTint[ground] ?? ["stack": 0x6E1204, "orb": 0x05021A, "kaki": 0x021A20, "curl": 0x7A2E04][concept]!
    if concept == "glassfan" || concept == "prism" {       // drawn with their own shadows
    } else if concept == "persimmon" || concept == "paper" || concept == "glasskaki" {     // stands on the tile: contact and cast shadow on the floor
        floorShadow(c, under: object, canvas: CGFloat(big), tint: tint)
    } else if ["stamp", "lift", "moth", "notch", "peel", "diecut"].contains(concept) {   // lies just above the tile
        drawShadow(c, of: object, in: r, dx: 22, dy: -34, blur: 64, color: rgb(tint, 0.40))
        drawShadow(c, of: object, in: r, dx: 6, dy: -9, blur: 16, color: rgb(tint, 0.42))
    } else if concept != "orb" {       // the orb carries its own floor shadow
        drawShadow(c, of: object, in: r, dx: 26, dy: -44, blur: 90, color: rgb(tint, 0.42))
        drawShadow(c, of: object, in: r, dx: 8, dy: -12, blur: 22, color: rgb(tint, 0.36))
    }
    c.draw(object, in: r)
    return c.makeImage()!
}

func tile(_ bg: CGImage, _ fg: CGImage, _ size: Int) -> CGImage {
    let c = makeCtx(size, size)
    let full = CGFloat(size) * 1.5, off = -CGFloat(size) * 0.25
    c.draw(bg, in: CGRect(x: off, y: off, width: full, height: full))
    c.draw(fg, in: CGRect(x: off, y: off, width: full, height: full))
    return c.makeImage()!
}

/// Store image: RGBA with alpha 255 everywhere (32-bit PNG, full square, no rounding, no outer shadow).
func opaque(_ img: CGImage, _ size: Int) -> CGImage {
    let c = makeCtx(size, size)
    c.setFillColor(rgb(0x000000)); c.fill(CGRect(x: 0, y: 0, width: size, height: size))
    c.draw(resized(img, size, size), in: CGRect(x: 0, y: 0, width: size, height: size))
    return c.makeImage()!
}

/// Brand files from rendered layers: the bare mark (no tile) and a lockup with the app name.
func brand(_ dir: String, _ concept: String) {
    let fg = loadPNG("\(dir)/\(concept)-fg.png")
    func mark(_ size: Int) -> CGImage {     // the safe-zone square of the foreground
        let crop = fg.cropping(to: CGRect(x: 78, y: 78, width: 276, height: 276))!
        return resized(crop, size, size)
    }
    savePNG(mark(256), "\(dir)/\(concept)-mark-256.png")
    savePNG(mark(64), "\(dir)/\(concept)-favicon-64.png")
    savePNG(mark(32), "\(dir)/\(concept)-favicon-32.png")
    for (suffix, ink) in [("", 0x1B1530 as UInt32), ("-dark", 0xF4F0FF as UInt32)] {
        let c = makeCtx(760, 256)
        c.draw(mark(256), in: CGRect(x: 0, y: 0, width: 256, height: 256))
        let font = NSFont.systemFont(ofSize: 132, weight: .semibold)
        let text = NSAttributedString(string: "Photos", attributes: [.font: font, .foregroundColor: NSColor(cgColor: rgb(ink))!, .kern: -3])
        let line = CTLineCreateWithAttributedString(text)
        c.textPosition = CGPoint(x: 280, y: 82)
        CTLineDraw(line, c)
        savePNG(c.makeImage()!, "\(dir)/\(concept)-lockup\(suffix).png")
    }
}

// MARK: - Round 3 monochrome (themed icon) layers
//
// Each layer is an implicit field over the 108 x 108 dp canvas (x right, y DOWN, positive inside, roughly in dp).
// The PNG is sampled from the field; the SVG and the Android vector are traced from it (marching squares),
// so the three files cannot drift apart.

typealias Field = (Float, Float) -> Float

func fRot(_ x: Float, _ y: Float, _ cx: Float, _ cy: Float, _ degrees: Float) -> (Float, Float) {
    let a = degrees * .pi / 180, dx = x - cx, dy = y - cy
    return (dx * cos(a) + dy * sin(a), -dx * sin(a) + dy * cos(a))
}
func fBox(_ u: Float, _ v: Float, _ hw: Float, _ hh: Float, _ r: Float) -> Float {      // rounded box, positive inside
    let qx = abs(u) - hw + r, qy = abs(v) - hh + r
    let outside = simd_length(SIMD2(max(qx, 0), max(qy, 0)))
    return -(outside + min(max(qx, qy), 0) - r)
}
func fSuper(_ u: Float, _ v: Float, _ rx: Float, _ ry: Float, _ n: Float) -> Float {    // superellipse, positive inside
    let k = pow(pow(abs(u) / rx, n) + pow(abs(v) / ry, n), 1 / n)
    return (1 - k) * min(rx, ry)
}
func fLeaf(_ x: Float, _ y: Float, _ ox: Float, _ oy: Float, _ degrees: Float, _ len: Float, _ wid: Float) -> Float {
    let (l, w) = fRot(x, y, ox, oy, degrees)
    let s = l / len
    if s <= 0 || s >= 1 { return -max(-l, l - len, 0.001) - abs(w) * 0.3 }
    let profile = pow(sin(.pi * pow(s, 0.62)), 0.8) * (1 - 0.25 * s)
    return wid * profile - abs(w)
}
func fCapsule(_ x: Float, _ y: Float, _ ax: Float, _ ay: Float, _ bx: Float, _ by: Float, _ r: Float) -> Float {
    let pa = SIMD2(x - ax, y - ay), ba = SIMD2(bx - ax, by - ay)
    let h = min(max(simd_dot(pa, ba) / simd_dot(ba, ba), 0), 1)
    return r - simd_length(pa - ba * h)
}

func monoField(_ concept: String) -> Field {
    switch concept {
    case "persimmon":
        return { x, y in
            let (u, v) = fRot(x, y, 53.5, 58.5, 9)
            let body = fSuper(u, v, 24.5, 18.0, 2.9)
            let ox: Float = 57, oy: Float = 42.5
            func calyx(_ grow: Float) -> Float {
                func leaf(_ degrees: Float, _ len: Float, _ wid: Float) -> Float {
                    let a = degrees * .pi / 180
                    return fLeaf(x, y, ox - cos(a) * grow, oy - sin(a) * grow, degrees, len + 2 * grow, wid + grow)
                }
                return max(leaf(158, 15.5, 5.6), leaf(30, 13.5, 5.4), leaf(-62, 20, 5.6), grow + 3.6 - simd_length(SIMD2(x - ox, y - oy)))
            }
            return max(min(body, -calyx(2.7)), calyx(0))
        }
    case "paper":
        return { x, y in
            let (u, v) = fRot(x, y, 54, 58, 8)
            var body: Float = 1e9       // a squat octagon: intersection of half planes
            for (nx, ny, d) in [(1, 0, 25), (-1, 0, 25), (0, 1, 17.5), (0, -1, 15), (0.80, 0.60, 26.5), (-0.80, 0.60, 26.5), (0.78, -0.62, 25), (-0.78, -0.62, 25)] as [(Float, Float, Float)] {
                body = min(body, d - (u * nx + v * ny))
            }
            let foldA = fCapsule(u, v, -9, -15, -15, 17.5, 0.9), foldB = fCapsule(u, v, 9, -15, 15, 17.5, 0.9)
            let ox: Float = 56, oy: Float = 43
            let star = max(fLeaf(x, y, ox, oy, 172, 21, 6), fLeaf(x, y, ox, oy, 20, 19, 6), fLeaf(x, y, ox, oy, 100, 11, 6), fLeaf(x, y, ox, oy, -55, 21, 5.5))
            return max(min(body, -(star + 2.2), -foldA, -foldB), star)
        }
    case "stamp":
        return { x, y in
            let (u, v) = fRot(x, y, 54, 54.5, 10)
            var paper = fBox(u, v, 19.5, 23.5, 0.5)
            for i in 0..<6 { let cx = -19.5 + (Float(i) + 0.5) * 6.5; paper = min(paper, -(2.3 - simd_length(SIMD2(u - cx, abs(v) - 23.5)))) }
            for i in 0..<7 { let cy = -23.5 + (Float(i) + 0.5) * 47 / 7; paper = min(paper, -(2.3 - simd_length(SIMD2(abs(u) - 19.5, v - cy)))) }
            let picture = fBox(u, v, 14, 18, 1.2)
            let fruit = max(fSuper(u, v - 2.5, 9.5, 7.5, 2.8), fLeaf(u, v, 1, -4, -60, 9, 2.8))
            return max(min(paper, -picture), fruit)
        }
    case "moth":
        return { x, y in
            var wings: Float = -1e9
            for side in [-1, 1] as [Float] {
                let (u, v) = fRot(x, y, 54 + side * 15.5, 58.5, side * 40)
                let wing = min(fBox(u, v, 10, 13.2, 3.4), -fBox(u, v, 6.2, 9.4, 1.8))
                wings = max(wings, wing, fBox(u, v, 3.2, 6.2, 1.6))
            }
            let body = fCapsule(x, y, 54, 45, 54, 66, 2.9)
            let feelers = max(fCapsule(x, y, 52.6, 41.5, 45.5, 33.5, 1.5), fCapsule(x, y, 55.4, 41.5, 62.5, 33.5, 1.5))
            return max(min(wings, -(body + 2.0)), body, feelers)
        }
    case "glassfan":
        return { x, y in
            func pane(_ degrees: Float) -> Float { let (u, v) = fRot(x, y, 54, 75.5, degrees); return fBox(u, v + 19, 16, 20.5, 8.5) }
            let back = pane(-25), middle = pane(-2), front = pane(22)
            let (fu, fv) = fRot(x, y, 54, 75.5, 22)
            let sun = 6.2 - simd_length(SIMD2(fu - 1.5, fv + 21))
            return max(min(front, -sun), min(middle, -(front + 2.4)), min(back, -(middle + 2.4), -(front + 2.4)))
        }
    case "prism":
        return { x, y in
            let (u, v) = fRot(x, y, 54, 54, -10)
            let ring = min(fBox(u, v, 19.5, 19.5, 10.5), -fBox(u, v, 11.3, 11.3, 4.5))
            let beam = fCapsule(x, y, 51, 56, 30, 70.5, 1.9)
            let dx = x - 54, dy = 54 - y, rr = sqrt(dx * dx + dy * dy), ang = atan2(dy, dx) * 180 / .pi
            var rays: Float = -1000
            for (a0, a1) in [(-2, 16), (22, 38), (44, 62)] as [(Float, Float)] where ang > a0 && ang < a1 && rr > 5 && rr < 32.5 { rays = min(ang - a0, a1 - ang) * rr * 0.017 }
            return max(min(ring, -(beam + 2.2), -(rays + 2.2)), beam, rays, 3.4 - rr)
        }
    case "notch", "peel", "diecut", "glasskaki":
        return { x, y in
            func picture(_ window: Float, _ sx: Float, _ sy: Float, _ horizon: Float) -> Float {     // a sun over a line of water, inside a window
                let sun = 5.0 - simd_length(SIMD2(x - sx, y - sy))
                return min(window - 2.4, max(sun, min(y - horizon, horizon + 2.6 - y), y - horizon - 5.6))
            }
            if concept == "notch" {
                let (u, v) = fRot(x, y, 52.5, 56.5, 5)
                let bite = 13.5 - simd_length(SIMD2(u - 21.5, v + 21.5))
                let frame = min(fBox(u, v, 21.5, 21.5, 6.5), -bite)
                let window = min(fBox(u, v, 16.8, 16.8, 3.4), -(bite + 4.7))
                let fruit = max(fSuper(u - 20.5, v + 19.5, 7.2, 5.6, 2.8), fLeaf(u, v, 21.5, -24, -60, 7.5, 2.3))
                return max(min(frame, -window), picture(window, 50, 55, 62), fruit)
            }
            if concept == "peel" {
                let (u, v) = fRot(x, y, 54, 54, 5)
                let d = (u + v) * 0.7071 - 11          // distance past the fold, towards the lower right corner
                let sheet = min(fBox(u, v, 21, 21, 6.5), -d)
                let window = min(fBox(u, v, 16.6, 16.6, 3.2), -(d + 9.5))
                let flap = min(fBox(u, v, 21, 21, 6.5), -(d + 2.2), d + 8.0, 12 - abs(u - v) * 0.7071)
                return max(min(sheet, -window, -(flap + 2.0)), picture(window, 49, 47, 55), flap)
            }
            let (u, v) = fRot(x, y, 53.5, 58.5, 9)
            let body = fSuper(u, v, 24.5, 18.0, 2.9)
            let ox: Float = 57, oy: Float = 42.5
            func calyx(_ grow: Float) -> Float {
                func leaf(_ degrees: Float, _ len: Float, _ wid: Float) -> Float {
                    let a = degrees * .pi / 180
                    return fLeaf(x, y, ox - cos(a) * grow, oy - sin(a) * grow, degrees, len + 2 * grow, wid + grow)
                }
                return max(leaf(158, 15.5, 5.6), leaf(30, 13.5, 5.4), leaf(-62, 20, 5.6), grow + 3.6 - simd_length(SIMD2(x - ox, y - oy)))
            }
            let window = concept == "diecut" ? fSuper(u, v, 20.5, 14.0, 2.9) : -1
            let cut: Float = concept == "diecut" ? window : max(min(1.3 - abs(v - 5.0), body - 4.5), 4.4 - simd_length(SIMD2(u + 6, v + 2.0)))
            let inner: Float = concept == "diecut" ? picture(min(window, -calyx(2.7)), 56, 56, 62.5) : -1
            return max(min(body, -calyx(2.7), -cut), calyx(0), inner)
        }
    default: fatalError("no monochrome layer for \(concept)")
    }
}

func monoImage(_ f: Field, _ size: Int = 432) -> CGImage {
    var px = [UInt8](repeating: 0, count: size * size * 4)
    let k = 108 / Float(size)
    for j in 0..<size { for i in 0..<size {
        var hit = 0
        for sy in 0..<4 { for sx in 0..<4 where f((Float(i) + (Float(sx) + 0.5) / 4) * k, (Float(j) + (Float(sy) + 0.5) / 4) * k) > 0 { hit += 1 } }
        let a = UInt8(hit * 255 / 16), o = (j * size + i) * 4
        px[o] = a; px[o + 1] = a; px[o + 2] = a; px[o + 3] = a
    } }
    return px.withUnsafeMutableBytes { buf in
        CGContext(data: buf.baseAddress, width: size, height: size, bitsPerComponent: 8, bytesPerRow: size * 4, space: sRGB,
                  bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)!.makeImage()!
    }
}

/// Closed outlines of the field (marching squares on a 0.25 dp grid, then simplified).
func monoLoops(_ f: Field, step: Float = 0.25, tolerance: Float = 0.06) -> [[SIMD2<Float>]] {
    let n = Int(108 / step)
    var val = [Float](repeating: 0, count: (n + 1) * (n + 1))
    for j in 0...n { for i in 0...n { val[j * (n + 1) + i] = f(Float(i) * step, Float(j) * step) } }
    struct Key: Hashable { let a: Int, b: Int }          // an edge of the grid, by its two corner indices
    var next = [Key: (Key, SIMD2<Float>)]()               // edge -> (following edge, this edge's crossing point)
    func cross(_ p: Int, _ q: Int) -> (Key, SIMD2<Float>) {
        let a = min(p, q), b = max(p, q)
        let t = val[a] / (val[a] - val[b])
        let pa = SIMD2(Float(a % (n + 1)), Float(a / (n + 1))) * step, pb = SIMD2(Float(b % (n + 1)), Float(b / (n + 1))) * step
        return (Key(a: a, b: b), pa + (pb - pa) * t)
    }
    for j in 0..<n { for i in 0..<n {
        let c = [j * (n + 1) + i, j * (n + 1) + i + 1, (j + 1) * (n + 1) + i + 1, (j + 1) * (n + 1) + i]   // clockwise on screen
        let inside = c.map { val[$0] > 0 }
        for k in 0..<4 where inside[k] && !inside[(k + 1) % 4] {      // walk with the inside on the left
            var m = (k + 1) % 4
            while !inside[(m + 1) % 4] { m = (m + 1) % 4 }
            let from = cross(c[m], c[(m + 1) % 4]), to = cross(c[k], c[(k + 1) % 4])
            next[from.0] = (to.0, from.1)
        }
    } }
    var loops = [[SIMD2<Float>]]()
    while let start = next.keys.first {
        var loop = [SIMD2<Float>](), key = start
        while let (following, point) = next.removeValue(forKey: key) { loop.append(point); key = following }
        if loop.count > 8 { loops.append(simplify(loop, tolerance)) }
    }
    return loops
}

func simplify(_ p: [SIMD2<Float>], _ tol: Float) -> [SIMD2<Float>] {       // Douglas-Peucker on a closed loop
    func rec(_ a: Int, _ b: Int, _ keep: inout [Bool]) {
        guard b > a + 1 else { return }
        var worst: Float = 0, at = a
        let d = p[b] - p[a], len = max(simd_length(d), 1e-6)
        for i in (a + 1)..<b {
            let e = abs((p[i].x - p[a].x) * d.y - (p[i].y - p[a].y) * d.x) / len
            if e > worst { worst = e; at = i }
        }
        if worst > tol { keep[at] = true; rec(a, at, &keep); rec(at, b, &keep) }
    }
    var keep = [Bool](repeating: false, count: p.count)
    let mid = p.count / 2
    keep[0] = true; keep[mid] = true; keep[p.count - 1] = true
    rec(0, mid, &keep); rec(mid, p.count - 1, &keep)
    return zip(p, keep).filter { $0.1 }.map { $0.0 }
}

func monoPathData(_ loops: [[SIMD2<Float>]]) -> String {
    loops.map { loop in
        "M" + loop.map { String(format: "%.2f,%.2f", $0.x, $0.y) }.joined(separator: "L") + "Z"
    }.joined(separator: " ")
}

func mono(_ dir: String, _ concept: String) {
    let f = monoField(concept)
    savePNG(monoImage(f), "\(dir)/\(concept)-mono.png")
    let d = monoPathData(monoLoops(f))
    let svg = """
        <svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 108 108" width="432" height="432">
          <path fill="#1D1B1A" fill-rule="evenodd" d="\(d)"/>
        </svg>

        """
    let xml = """
        <?xml version="1.0" encoding="utf-8"?>
        <!-- Themed icon layer. Generated: swift tools/icon3d/render.swift mono <outDir> \(concept). Do not edit by hand. -->
        <vector xmlns:android="http://schemas.android.com/apk/res/android"
            android:width="108dp"
            android:height="108dp"
            android:viewportWidth="108"
            android:viewportHeight="108">
            <path
                android:fillColor="#FF000000"
                android:fillType="evenOdd"
                android:pathData="\(d)" />
        </vector>

        """
    try! svg.write(toFile: "\(dir)/\(concept)-mono.svg", atomically: true, encoding: .utf8)
    try! xml.write(toFile: "\(dir)/\(concept)-mono.xml", atomically: true, encoding: .utf8)
    print("wrote \(dir)/\(concept)-mono.svg and .xml (\(d.count) characters of path data)")
}

// MARK: - Brand kit (wordmark, lockups, store and site images, onboarding art)
//
//   swift tools/icon3d/render.swift kit <layersDir> <outDir> [name] [fontPostScriptName]
// The name is live text: change the argument and every lockup and image is redrawn.

struct Ink { static let light: UInt32 = 0x1D1B1A, dark: UInt32 = 0xE7E2DF, page: UInt32 = 0xFCFAF8, pageDark: UInt32 = 0x141312 }

func opaqueRGB(_ img: CGImage) -> CGImage {      // 24-bit, no alpha channel (store feature graphic)
    let c = CGContext(data: nil, width: img.width, height: img.height, bitsPerComponent: 8, bytesPerRow: img.width * 4, space: sRGB,
                      bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)!
    c.draw(img, in: CGRect(x: 0, y: 0, width: img.width, height: img.height))
    return c.makeImage()!
}

struct Wordmark {
    let name: String, fontName: String
    func font(_ size: CGFloat) -> CTFont {
        if let f = NSFont(name: fontName, size: size) { return f }
        return NSFont.systemFont(ofSize: size, weight: .semibold)
    }
    func line(_ size: CGFloat, _ ink: UInt32) -> CTLine {
        // tracking: 0 to -2% at 32 px and up, +3% below 16 px (playbook section 5)
        let kern = size >= 32 ? -0.015 * size : (size < 16 ? 0.03 * size : 0)
        return CTLineCreateWithAttributedString(NSAttributedString(string: name, attributes: [
            .font: font(size), .foregroundColor: NSColor(cgColor: rgb(ink))!, .kern: kern]))
    }
    func width(_ size: CGFloat) -> CGFloat { CTLineGetBoundsWithOptions(line(size, 0), .useGlyphPathBounds).width }
    func capHeight(_ size: CGFloat) -> CGFloat { CTFontGetCapHeight(font(size)) }
    /// Draws with the left edge of the ink at x and the baseline at y. Returns the ink width.
    @discardableResult func draw(_ c: CGContext, x: CGFloat, baseline: CGFloat, size: CGFloat, ink: UInt32) -> CGFloat {
        let l = line(size, ink), b = CTLineGetBoundsWithOptions(l, .useGlyphPathBounds)
        c.textPosition = CGPoint(x: x - b.minX, y: baseline)
        CTLineDraw(l, c)
        return b.width
    }
}

func label(_ c: CGContext, _ s: String, x: CGFloat, y: CGFloat, size: CGFloat, ink: UInt32, weight: NSFont.Weight = .regular, alpha: CGFloat = 1) {
    let t = NSAttributedString(string: s, attributes: [.font: NSFont.systemFont(ofSize: size, weight: weight), .foregroundColor: NSColor(cgColor: rgb(ink, alpha))!])
    c.textPosition = CGPoint(x: x, y: y); CTLineDraw(CTLineCreateWithAttributedString(t), c)
}

/// Synthetic "photos" for mock screens and cards: seeded colour fields and drawn scenes. Never a real photograph.
func syntheticPhoto(_ k: Int, _ w: Int, _ h: Int) -> CGImage {
    let scenes = ["emberhills", "duskhills"]
    let fields: [[UInt32]] = [[0xFFD9A6, 0xF2805A, 0xA83E12], [0x422B83, 0x6A53BD, 0xF2A548], [0xFEDEBD, 0xFFB764, 0xCC4A1E],
                              [0x1E133F, 0x422B83, 0xB0A6ED], [0xF2A548, 0xCC4A1E, 0x4E1C0B], [0xE7E5FB, 0xB0A6ED, 0x6A53BD]]
    if k % 3 == 1 { let s = scenePhoto(scenes[(k / 3) % scenes.count], 512, 512); return resized(s.cropping(to: CGRect(x: 0, y: 0, width: 512, height: min(512, 512 * h / w)))!, w, h) }
    let c = makeCtx(w, h), W = CGFloat(w), H = CGFloat(h), f = fields[k % fields.count]
    var rng = LCG(UInt64(k) + 41)
    linear(c, [(0, f[0], 1), (0.55, f[1], 1), (1, f[2], 1)], from: CGPoint(x: W * CGFloat(rng.next()) * 0.4, y: H), to: CGPoint(x: W * (0.6 + 0.4 * CGFloat(rng.next())), y: 0))
    c.setBlendMode(.screen)
    radial(c, [(0, 0xFFF1D6, 0.55), (1, 0xFFF1D6, 0)], at: CGPoint(x: W * (0.2 + 0.3 * CGFloat(rng.next())), y: H * (0.6 + 0.3 * CGFloat(rng.next()))), radius: max(W, H) * 0.6)
    c.setBlendMode(.normal)
    radial(c, [(0, f[2], 0.55), (1, f[2], 0)], at: CGPoint(x: W * (0.6 + 0.3 * CGFloat(rng.next())), y: H * 0.2 * CGFloat(rng.next())), radius: max(W, H) * 0.55)
    return grain(c.makeImage()!, amount: 2.2, seed: UInt64(k) + 5)
}

final class Kit {
    let fg: CGImage, mono: CGImage, word: Wordmark, out: String
    init(layers: String, out: String, name: String, font: String) {
        fg = loadPNG("\(layers)/persimmon-fg@3x.png"); mono = loadPNG("\(layers)/persimmon-mono.png")
        word = Wordmark(name: name, fontName: font); self.out = out
    }

    /// The mark (fruit and its shadow) with its canvas centre at `centre`; `size` is the height of the 72 dp window.
    func mark(_ c: CGContext, centre: CGPoint, size: CGFloat) {
        let full = size * 1.5
        c.draw(fg, in: CGRect(x: centre.x - full / 2, y: centre.y - full / 2, width: full, height: full))
    }
    func monoMark(_ c: CGContext, centre: CGPoint, size: CGFloat, ink: UInt32) {
        let full = size * 1.5, r = CGRect(x: centre.x - full / 2, y: centre.y - full / 2, width: full, height: full)
        c.saveGState(); c.clip(to: r, mask: mono); c.setFillColor(rgb(ink)); c.fill(r); c.restoreGState()
    }
    func dusk(_ c: CGContext, _ r: CGRect, glowAt: CGPoint = CGPoint(x: 0.3, y: 0.7)) {
        c.saveGState(); c.clip(to: r)
        linear(c, [(0, 0x4C3A9E, 1), (1, 0x2F1F60, 1)], from: CGPoint(x: r.minX + r.width * 0.2, y: r.maxY), to: CGPoint(x: r.minX + r.width * 0.8, y: r.minY))
        c.setBlendMode(.screen)
        radial(c, [(0, 0x8068DA, 0.30), (1, 0x8068DA, 0)], at: CGPoint(x: r.minX + r.width * glowAt.x, y: r.minY + r.height * glowAt.y), radius: max(r.width, r.height) * 0.55)
        c.setBlendMode(.normal)
        c.restoreGState()
    }
    func save(_ c: CGContext, _ file: String, grainy: Bool = false, rgbOnly: Bool = false) {
        var img = c.makeImage()!
        if grainy { img = grain(img) }
        if rgbOnly { img = opaqueRGB(img) }
        savePNG(img, "\(out)/\(file)")
    }

    // lockups: transparent PNGs. "light" = for light pages (dark ink), "dark" = for dark pages (light ink).
    func lockups() {
        for (suffix, ink) in [("light", Ink.light), ("dark", Ink.dark)] {
            for oneColour in [false, true] {
                let tag = oneColour ? "-mono" : ""
                // horizontal: mark left, wordmark right, baseline on the mark's optical centre
                let H: CGFloat = 256, size = H * 0.50, cap = word.capHeight(size), pad = cap     // clear space = one cap height
                let mw = H * 0.78
                let W = pad + mw + H * 0.10 + word.width(size) + pad
                var c = makeCtx(Int(W.rounded(.up)), Int(H + 2 * pad))
                let my = pad + H / 2
                if oneColour { monoMark(c, centre: CGPoint(x: pad + mw / 2, y: my), size: H * 1.08, ink: ink) } else { mark(c, centre: CGPoint(x: pad + mw / 2, y: my), size: H * 1.08) }
                word.draw(c, x: pad + mw + H * 0.10, baseline: my - cap / 2 - H * 0.02, size: size, ink: ink)
                save(c, "lockup-horizontal\(tag)-\(suffix).png")
                // stacked: mark above, wordmark centred under it
                let s2 = H * 0.36, cap2 = word.capHeight(s2), pad2 = cap2, ww = word.width(s2)
                let W2 = max(H * 0.9, ww) + 2 * pad2, H2 = pad2 + H * 0.92 + cap2 * 0.9 + cap2 + pad2
                c = makeCtx(Int(W2.rounded(.up)), Int(H2.rounded(.up)))
                let top = CGPoint(x: W2 / 2, y: H2 - pad2 - H * 0.46)
                if oneColour { monoMark(c, centre: top, size: H * 1.08, ink: ink) } else { mark(c, centre: top, size: H * 1.08) }
                word.draw(c, x: (W2 - ww) / 2, baseline: pad2, size: s2, ink: ink)
                save(c, "lockup-stacked\(tag)-\(suffix).png")
            }
            let c = makeCtx(900, 260)
            word.draw(c, x: 40, baseline: 80, size: 150, ink: ink)
            save(c, "wordmark-\(suffix).png")
            let m = makeCtx(512, 512)
            monoMark(m, centre: CGPoint(x: 256, y: 256), size: 540, ink: ink)
            save(m, "mark-mono-\(suffix).png")
        }
        for s in [512, 256, 64, 32, 16] {
            let big = makeCtx(1024, 1024)
            mark(big, centre: CGPoint(x: 512, y: 512), size: 1100)
            savePNG(resized(big.makeImage()!, s, s), "\(out)/mark-\(s).png")
        }
    }

    /// A floating mock screen: rounded corners (5% of the width), no device frame, synthetic photos only.
    func screen(_ w: Int, _ h: Int, viewer: Bool) -> CGImage {
        let c = makeCtx(w, h), W = CGFloat(w), H = CGFloat(h), u = W / 360
        c.addPath(roundedRect(CGRect(x: 0, y: 0, width: W, height: H), W * 0.05)); c.clip()
        if viewer {
            c.setFillColor(rgb(Ink.pageDark)); c.fill(CGRect(x: 0, y: 0, width: W, height: H))
            let ph = W * 1.25
            c.draw(resized(scenePhoto("emberhills", 720, 720).cropping(to: CGRect(x: 72, y: 0, width: 576, height: 720))!, Int(W), Int(ph)), in: CGRect(x: 0, y: (H - ph) / 2 + 10 * u, width: W, height: ph))
            for i in 0..<4 {
                c.setFillColor(rgb(i == 1 ? 0xFFB599 : 0xE7E2DF, i == 1 ? 1 : 0.75))
                c.fillEllipse(in: CGRect(x: W * (0.2 + 0.2 * CGFloat(i)) - 9 * u, y: 34 * u, width: 18 * u, height: 18 * u))
            }
            c.setFillColor(rgb(0xE7E2DF, 0.8)); c.addPath(roundedRect(CGRect(x: 20 * u, y: H - 46 * u, width: 90 * u, height: 10 * u), 5 * u)); c.fillPath()
        } else {
            c.setFillColor(rgb(Ink.page)); c.fill(CGRect(x: 0, y: 0, width: W, height: H))
            word.draw(c, x: 18 * u, baseline: H - 52 * u, size: 26 * u, ink: Ink.light)
            c.setFillColor(rgb(0xA83E12)); c.addPath(roundedRect(CGRect(x: 18 * u, y: H - 84 * u, width: 58 * u, height: 8 * u), 4 * u)); c.fillPath()
            let gap = 3 * u, side = (W - 4 * gap) / 3
            var k = 0, y = H - 100 * u - side
            while y > -side {
                for i in 0..<3 {
                    let r = CGRect(x: gap + CGFloat(i) * (side + gap), y: y, width: side, height: side)
                    c.saveGState(); c.addPath(roundedRect(r, 5 * u)); c.clip()
                    c.draw(syntheticPhoto(k * 7 + 3, Int(side), Int(side)), in: r); c.restoreGState()
                    k += 1
                }
                y -= side + gap
            }
        }
        return c.makeImage()!
    }
    func floatScreen(_ c: CGContext, _ img: CGImage, _ r: CGRect, angle: CGFloat) {
        c.saveGState()
        c.translateBy(x: r.midX, y: r.midY); c.rotate(by: angle * .pi / 180)
        let q = CGRect(x: -r.width / 2, y: -r.height / 2, width: r.width, height: r.height)
        c.setShadow(offset: CGSize(width: r.width * 0.05, height: -r.width * 0.08), blur: r.width * 0.14, color: rgb(0x0E0821, 0.55))
        c.draw(img, in: q)
        c.restoreGState()
    }

    func applications(tagline: String) {
        // Play feature graphic, 1024 x 500, 24-bit, no alpha. Key elements inside the central 820 x 380.
        var c = makeCtx(1024, 500)
        dusk(c, CGRect(x: 0, y: 0, width: 1024, height: 500))
        mark(c, centre: CGPoint(x: 205, y: 300), size: 250)
        word.draw(c, x: 112, baseline: 152, size: 68, ink: Ink.page)
        label(c, tagline, x: 114, y: 104, size: 25, ink: 0xE7E5FB, weight: .medium)
        let grid = screen(360, 720, viewer: false), view = screen(360, 720, viewer: true)
        floatScreen(c, view, CGRect(x: 760, y: 70, width: 168, height: 336), angle: 5)
        floatScreen(c, grid, CGRect(x: 610, y: 96, width: 178, height: 356), angle: -4)
        save(c, "feature-graphic.png", grainy: true, rgbOnly: true)

        // README header, 1280 x 320
        c = makeCtx(1280, 320)
        dusk(c, CGRect(x: 0, y: 0, width: 1280, height: 320))
        mark(c, centre: CGPoint(x: 150, y: 168), size: 240)
        word.draw(c, x: 270, baseline: 150, size: 92, ink: Ink.page)
        label(c, tagline, x: 274, y: 98, size: 27, ink: 0xE7E5FB, weight: .medium)
        for i in 0..<3 {
            let side: CGFloat = 176, r = CGRect(x: 740 + CGFloat(i) * 172, y: 70 + CGFloat(i % 2) * 14, width: side, height: side)
            c.saveGState()
            c.translateBy(x: r.midX, y: r.midY); c.rotate(by: [(-5.0), 3.0, -2.0][i] * .pi / 180)
            let q = CGRect(x: -side / 2, y: -side / 2, width: side, height: side)
            c.setShadow(offset: CGSize(width: 8, height: -12), blur: 22, color: rgb(0x0E0821, 0.5))
            c.beginTransparencyLayer(auxiliaryInfo: nil)
            c.addPath(roundedRect(q, 20)); c.clip()
            c.draw(syntheticPhoto([2, 4, 0][i], 352, 352), in: q)
            c.endTransparencyLayer(); c.restoreGState()
        }
        save(c, "readme-header.png", grainy: true, rgbOnly: true)

        // share images: 1200 x 630 (site), 1280 x 640 (repository preview)
        for (w, h, file) in [(1200, 630, "og-image.png"), (1280, 640, "repo-preview.png")] {
            c = makeCtx(w, h); let W = CGFloat(w), H = CGFloat(h)
            dusk(c, CGRect(x: 0, y: 0, width: W, height: H))
            mark(c, centre: CGPoint(x: W * 0.29, y: H * 0.52), size: H * 0.78)
            word.draw(c, x: W * 0.52, baseline: H * 0.50, size: H * 0.19, ink: Ink.page)
            label(c, tagline, x: W * 0.523, y: H * 0.385, size: H * 0.054, ink: 0xE7E5FB, weight: .medium)
            save(c, file, grainy: true, rgbOnly: true)
        }

        // site hero, 1600 x 900: one signature thing, the mark
        c = makeCtx(1600, 900)
        dusk(c, CGRect(x: 0, y: 0, width: 1600, height: 900), glowAt: CGPoint(x: 0.62, y: 0.62))
        mark(c, centre: CGPoint(x: 1090, y: 450), size: 760)
        word.draw(c, x: 130, baseline: 470, size: 150, ink: Ink.page)
        label(c, tagline, x: 136, y: 388, size: 42, ink: 0xE7E5FB, weight: .medium)
        save(c, "site-hero.png", grainy: true, rgbOnly: true)

        // social, 1:1: the mark on its ground with the key light visible
        c = makeCtx(1024, 1024)
        dusk(c, CGRect(x: 0, y: 0, width: 1024, height: 1024))
        mark(c, centre: CGPoint(x: 512, y: 512), size: 1024)
        save(c, "social-1x1.png", grainy: true, rgbOnly: true)
    }

    /// Onboarding art: the four cards of the welcome illustration as raster assets, plus a preview of the layout.
    func onboarding() {
        let specs: [(CGFloat, CGFloat, CGFloat, CGFloat, CGFloat)] = [(26, 34, 150, 190, -7), (186, 14, 140, 140, 6), (150, 150, 170, 150, -2), (40, 216, 104, 104, 5)]
        var cards = [CGImage]()
        for (i, s) in specs.enumerated() {
            let w = Int(s.2 * 3), h = Int(s.3 * 3)
            let c = makeCtx(w, h), W = CGFloat(w), H = CGFloat(h)
            if i == 0 {       // the mark on its ground
                dusk(c, CGRect(x: 0, y: 0, width: W, height: H))
                mark(c, centre: CGPoint(x: W / 2, y: H * 0.50), size: W * 1.12)
                cards.append(grain(c.makeImage()!))
            } else {
                c.draw(syntheticPhoto([0, 2, 1, 5][i], w, h), in: CGRect(x: 0, y: 0, width: W, height: H))
                cards.append(c.makeImage()!)
            }
            savePNG(cards[i], "\(out)/onboarding/card-\(i + 1).png")
        }
        for (suffix, page) in [("light", Ink.page), ("dark", Ink.pageDark)] {
            let k: CGFloat = 3, c = makeCtx(Int(360 * k), Int(330 * k))
            c.setFillColor(rgb(page)); c.fill(CGRect(x: 0, y: 0, width: 360 * k, height: 330 * k))
            for i in [1, 3, 2, 0] {
                let s = specs[i], r = CGRect(x: s.0 * k, y: (330 - s.1 - s.3) * k, width: s.2 * k, height: s.3 * k)
                c.saveGState()
                c.translateBy(x: r.midX, y: r.midY); c.rotate(by: -s.4 * .pi / 180)
                let q = CGRect(x: -r.width / 2, y: -r.height / 2, width: r.width, height: r.height)
                c.setShadow(offset: CGSize(width: 6 * k, height: -9 * k), blur: 16 * k, color: rgb(suffix == "light" ? 0x4E1C0B : 0x000000, suffix == "light" ? 0.28 : 0.6))
                c.beginTransparencyLayer(auxiliaryInfo: nil)
                c.addPath(roundedRect(q, 22 * k)); c.clip(); c.draw(cards[i], in: q)
                c.endTransparencyLayer(); c.restoreGState()
            }
            save(c, "onboarding/welcome-preview-\(suffix).png")
        }
    }
}

// MARK: - Mask sheet

func maskPath(_ name: String, _ r: CGRect) -> CGPath {
    let s = r.width, mid = CGPoint(x: r.midX, y: r.midY)
    func lobes(_ n: Int, _ depth: CGFloat) -> CGPath {
        let p = CGMutablePath()
        for k in 0...360 {
            let a = CGFloat(k) / 360 * 2 * .pi
            let rad = s / 2 * (1 - depth + depth * cos(CGFloat(n) * a))
            let pt = CGPoint(x: mid.x + rad * cos(a), y: mid.y + rad * sin(a))
            if k == 0 { p.move(to: pt) } else { p.addLine(to: pt) }
        }
        p.closeSubpath(); return p
    }
    switch name {
    case "circle": return CGPath(ellipseIn: r, transform: nil)
    case "squircle":
        let p = CGMutablePath()
        for k in 0...360 {
            let a = CGFloat(k) / 360 * 2 * .pi, e: CGFloat = 2.0 / 5.0
            let pt = CGPoint(x: mid.x + s / 2 * pow(abs(cos(a)), e) * (cos(a) < 0 ? -1 : 1), y: mid.y + s / 2 * pow(abs(sin(a)), e) * (sin(a) < 0 ? -1 : 1))
            if k == 0 { p.move(to: pt) } else { p.addLine(to: pt) }
        }
        p.closeSubpath(); return p
    case "rounded": return roundedRect(r, s * 0.22)
    case "square": return roundedRect(r, s * 0.04)
    case "teardrop":
        let p = CGMutablePath(), rad = s / 2
        p.move(to: CGPoint(x: r.maxX, y: r.minY + s * 0.08))
        p.addArc(tangent1End: CGPoint(x: r.maxX, y: r.maxY), tangent2End: CGPoint(x: r.minX, y: r.maxY), radius: rad)
        p.addArc(tangent1End: CGPoint(x: r.minX, y: r.maxY), tangent2End: CGPoint(x: r.minX, y: r.minY), radius: rad)
        p.addArc(tangent1End: CGPoint(x: r.minX, y: r.minY), tangent2End: CGPoint(x: r.maxX, y: r.minY), radius: rad)
        p.addArc(tangent1End: CGPoint(x: r.maxX, y: r.minY), tangent2End: CGPoint(x: r.maxX, y: r.maxY), radius: s * 0.08)
        p.closeSubpath(); return p
    case "clover": return lobes(4, 0.085)
    case "flower": return lobes(6, 0.06)
    case "cookie": return lobes(12, 0.035)
    default: fatalError(name)
    }
}

let maskNames = ["circle", "squircle", "rounded", "square", "teardrop", "clover", "flower", "cookie"]

func drawMasked(_ c: CGContext, _ img: CGImage, _ mask: String, _ r: CGRect) {
    c.saveGState()
    c.setShadow(offset: CGSize(width: 0, height: -3), blur: 8, color: rgb(0x000000, 0.28))
    c.beginTransparencyLayer(auxiliaryInfo: nil)
    c.addPath(maskPath(mask, r)); c.clip()
    c.draw(img, in: r)
    c.endTransparencyLayer()
    c.restoreGState()
}

func wallpaper(_ c: CGContext, _ kind: Int, _ r: CGRect) {
    c.saveGState(); c.clip(to: r)
    switch kind {
    case 0: linear(c, [(0, 0xF4F1EC, 1), (1, 0xD9DEE8, 1)], from: CGPoint(x: r.minX, y: r.maxY), to: CGPoint(x: r.maxX, y: r.minY))
    case 1: linear(c, [(0, 0x1B1D24, 1), (1, 0x08090C, 1)], from: CGPoint(x: r.minX, y: r.maxY), to: CGPoint(x: r.maxX, y: r.minY))
    default:
        linear(c, [(0, 0x1FA2FF, 1), (0.5, 0xA64DFF, 1), (1, 0xFF7A59, 1)], from: CGPoint(x: r.minX, y: r.maxY), to: CGPoint(x: r.maxX, y: r.minY))
        radial(c, [(0, 0x38F0B0, 0.7), (1, 0x38F0B0, 0)], at: CGPoint(x: r.minX + r.width * 0.2, y: r.minY + r.height * 0.2), radius: r.width * 0.4)
    }
    c.restoreGState()
}

/// One sheet per concept: every mask on three wallpapers at 192 px, then 96, 48 and 24 px rows.
func sheet(_ dir: String, _ concept: String) {
    let t = loadPNG("\(dir)/\(concept)-tile.png")
    let cell: CGFloat = 230, cols = CGFloat(maskNames.count)
    let hasMono = FileManager.default.fileExists(atPath: "\(dir)/\(concept)-mono.png")
    let W = Int(cell * cols + 20), H = Int(cell * 3 + 150 + 20 + (hasMono ? 150 : 0))
    let c = makeCtx(W, H)
    c.setFillColor(rgb(0x30323A)); c.fill(CGRect(x: 0, y: 0, width: W, height: H))
    for row in 0..<3 {
        let y = CGFloat(H) - 10 - cell * CGFloat(row + 1)
        wallpaper(c, row, CGRect(x: 10, y: y, width: cell * cols, height: cell))
        for (i, m) in maskNames.enumerated() {
            drawMasked(c, t, m, CGRect(x: 10 + cell * CGFloat(i) + 19, y: y + 19, width: 192, height: 192))
        }
    }
    // small sizes on light, dark and colourful
    let y0: CGFloat = hasMono ? 160 : 10
    for k in 0..<3 {
        let band = CGRect(x: 10 + CGFloat(k) * cell * cols / 3, y: y0, width: cell * cols / 3, height: 140)
        wallpaper(c, k, band)
        var x = band.minX + 24
        for s in [96, 72, 48, 36, 24] as [CGFloat] {
            drawMasked(c, resized(t, Int(s * 2), Int(s * 2)), k == 1 ? "circle" : "squircle", CGRect(x: x, y: band.midY - s / 2, width: s, height: s))
            x += s + 26
        }
    }
    if hasMono {      // themed icon: the monochrome layer in three system tint pairs (background, mark), at 96, 48 and 24 px
        let m = loadPNG("\(dir)/\(concept)-mono.png")
        let pairs: [(UInt32, UInt32)] = [(0xE8DEF8, 0x381E72), (0x3A3A3C, 0xF2F2F7), (0xFFDBCE, 0x380D00)]
        for (k, pair) in pairs.enumerated() {
            let band = CGRect(x: 10 + CGFloat(k) * cell * cols / 3, y: 10, width: cell * cols / 3, height: 140)
            wallpaper(c, k, band)
            var x = band.minX + 24
            for (s, mask) in [(96, "squircle"), (96, "circle"), (48, "circle"), (24, "circle")] as [(CGFloat, String)] {
                let t = makeCtx(432, 432), full = CGRect(x: 0, y: 0, width: 432, height: 432)
                t.setFillColor(rgb(pair.0)); t.fill(full)
                t.clip(to: full, mask: m); t.setFillColor(rgb(pair.1)); t.fill(full)
                let whole = t.makeImage()!.cropping(to: CGRect(x: 72, y: 72, width: 288, height: 288))!
                drawMasked(c, whole, mask, CGRect(x: x, y: band.midY - s / 2, width: s, height: s))
                x += s + 26
            }
        }
    }
    savePNG(c.makeImage()!, "\(dir)/\(concept)-masks.png")
}

// MARK: - Main

let args = CommandLine.arguments
guard args.count >= 3 else {
    print("usage: render.swift <stack|orb|kaki|curl> <outDir>   |   render.swift sheet|brand <outDir> <concept>...")
    exit(2)
}
if args[1] == "sheet" {
    for concept in args.dropFirst(3) { sheet(args[2], concept) }
    exit(0)
}
if args[1] == "pick" {
    pickSheet(args[2], Array(args.dropFirst(3)))
    exit(0)
}
if args[1] == "kit" {
    guard args.count >= 4 else { print("usage: render.swift kit <layersDir> <outDir> [name] [fontPostScriptName]"); exit(2) }
    try? FileManager.default.createDirectory(atPath: args[3] + "/onboarding", withIntermediateDirectories: true)
    let kit = Kit(layers: args[2], out: args[3], name: args.count > 4 ? args[4] : "Photos", font: args.count > 5 ? args[5] : "AvenirNext-DemiBold")
    kit.lockups(); kit.applications(tagline: "Your photos stay here."); kit.onboarding()
    exit(0)
}
if args[1] == "mono" {
    for concept in args.dropFirst(3) { mono(args[2], concept) }
    exit(0)
}
if args[1] == "brand" {
    for concept in args.dropFirst(3) { brand(args[2], concept) }
    exit(0)
}
// round 3 concepts take an optional ground: persimmon:dusk | persimmon:ember | persimmon:light
let spec = args[1].split(separator: ":").map(String.init)
let concept = spec[0], outDir = args[2]
var defaultGround = ["persimmon": "dusk", "paper": "dusk", "stamp": "ember", "lift": "dusk", "moth": "dusk"]
for r in round4 { defaultGround[r.0] = r.1 }
let ground = spec.count > 1 ? spec[1] : (defaultGround[concept] ?? "")
let object: CGImage
switch concept {
case "stack": object = renderStack()
case "orb": object = renderOrb()
case "kaki": object = renderKaki()
case "curl": object = renderCurl()
case "persimmon": object = renderPersimmon()
case "paper": object = renderPaper()
case "stamp": object = renderStamp()
case "lift": object = renderLift()
case "moth": object = renderMoth()
case "glassfan": object = drawGlassFan()
case "prism": object = drawPrism()
case "notch": object = renderNotch()
case "peel": object = renderPeel()
case "diecut": object = renderDiecut()
case "glasskaki": object = renderGlassKaki()
default: print("unknown concept \(concept)"); exit(2)
}
let bg = background(ground.isEmpty ? concept : ground, 432)
let fgBig = foreground(concept, object, ground: ground)
let fg = resized(fgBig, 432, 432)
savePNG(fgBig, "\(outDir)/\(concept)-fg@3x.png")
savePNG(bg, "\(outDir)/\(concept)-bg.png")
savePNG(fg, "\(outDir)/\(concept)-fg.png")
let big = tile(bg, fg, 1024)
savePNG(big, "\(outDir)/\(concept)-tile.png")
savePNG(opaque(big, 512), "\(outDir)/\(concept)-512.png")
