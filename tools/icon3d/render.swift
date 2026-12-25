// App icon renderer. Offline, no dependencies beyond the macOS SDK (SceneKit, CoreGraphics).
//
//   swift tools/icon3d/render.swift <concept> <outDir>     concept: stack | orb | kaki | curl
//   swift tools/icon3d/render.swift sheet <outDir> <concept>...   mask sheets from already rendered layers
//   swift tools/icon3d/render.swift brand <outDir> <concept>...   bare mark, favicons and lockups from rendered layers
//
// For a concept it writes into <outDir>:
//   <concept>-bg.png    432 x 432 full-bleed adaptive background
//   <concept>-fg.png    432 x 432 transparent adaptive foreground (object + its shadow, inside the 264 px safe zone)
//   <concept>-tile.png  1024 x 1024 full-bleed tile = the centre two thirds of bg + fg, which is what a launcher shows
//   <concept>-512.png   the same tile at 512 x 512 with no alpha channel (store image)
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
    default: fatalError("unknown concept \(concept)")
    }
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
func surface(_ nu: Int, _ nv: Int, wrapU: Bool = false, _ f: (Float, Float) -> SIMD3<Float>) -> SCNGeometry {
    var pos = [SIMD3<Float>](); var uv = [CGPoint]()
    for j in 0...nv { for i in 0...nu {
        let u = Float(i) / Float(nu), v = Float(j) / Float(nv)
        pos.append(f(u, v)); uv.append(CGPoint(x: CGFloat(u), y: CGFloat(1 - v)))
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

// MARK: - Layers

/// Foreground layer: the object and its soft shadows on a transparent 432 canvas.
func foreground(_ concept: String, _ object: CGImage) -> CGImage {
    let big = 1296
    let c = makeCtx(big, big)
    let r = CGRect(x: 0, y: 0, width: big, height: big)
    let tint: UInt32 = ["stack": 0x6E1204, "orb": 0x05021A, "kaki": 0x021A20, "curl": 0x7A2E04][concept]!
    if concept != "orb" {       // the orb carries its own floor shadow
        drawShadow(c, of: object, in: r, dx: 26, dy: -44, blur: 90, color: rgb(tint, 0.42))
        drawShadow(c, of: object, in: r, dx: 8, dy: -12, blur: 22, color: rgb(tint, 0.36))
    }
    c.draw(object, in: r)
    return resized(c.makeImage()!, 432, 432)
}

func tile(_ bg: CGImage, _ fg: CGImage, _ size: Int) -> CGImage {
    let c = makeCtx(size, size)
    let full = CGFloat(size) * 1.5, off = -CGFloat(size) * 0.25
    c.draw(bg, in: CGRect(x: off, y: off, width: full, height: full))
    c.draw(fg, in: CGRect(x: off, y: off, width: full, height: full))
    return c.makeImage()!
}

/// Opaque copy (no alpha channel) for the store image.
func opaque(_ img: CGImage, _ size: Int) -> CGImage {
    let c = CGContext(data: nil, width: size, height: size, bitsPerComponent: 8, bytesPerRow: size * 4, space: sRGB,
                      bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)!
    c.interpolationQuality = .high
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
    let W = Int(cell * cols + 20), H = Int(cell * 3 + 150 + 20)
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
    let y0: CGFloat = 10
    for k in 0..<3 {
        let band = CGRect(x: 10 + CGFloat(k) * cell * cols / 3, y: y0, width: cell * cols / 3, height: 140)
        wallpaper(c, k, band)
        var x = band.minX + 24
        for s in [96, 72, 48, 36, 24] as [CGFloat] {
            drawMasked(c, resized(t, Int(s * 2), Int(s * 2)), k == 1 ? "circle" : "squircle", CGRect(x: x, y: band.midY - s / 2, width: s, height: s))
            x += s + 26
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
if args[1] == "brand" {
    for concept in args.dropFirst(3) { brand(args[2], concept) }
    exit(0)
}
let concept = args[1], outDir = args[2]
let object: CGImage
switch concept {
case "stack": object = renderStack()
case "orb": object = renderOrb()
case "kaki": object = renderKaki()
case "curl": object = renderCurl()
default: print("unknown concept \(concept)"); exit(2)
}
let bg = background(concept, 432)
let fg = foreground(concept, object)
savePNG(bg, "\(outDir)/\(concept)-bg.png")
savePNG(fg, "\(outDir)/\(concept)-fg.png")
let big = tile(bg, fg, 1024)
savePNG(big, "\(outDir)/\(concept)-tile.png")
savePNG(opaque(big, 512), "\(outDir)/\(concept)-512.png")
