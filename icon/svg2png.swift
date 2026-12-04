// Renders an SVG to square PNGs with the SVG support built into macOS (no extra tools).
// usage: swift svg2png.swift <in.svg> <size>:<out.png> [<size>:<out.png> ...]
import AppKit

let args = CommandLine.arguments
guard args.count >= 3, let svg = NSImage(contentsOfFile: args[1]) else {
    FileHandle.standardError.write("usage: swift svg2png.swift <in.svg> <size>:<out.png> ...\n".data(using: .utf8)!)
    exit(1)
}
for job in args.dropFirst(2) {
    let parts = job.split(separator: ":", maxSplits: 1)
    guard parts.count == 2, let n = Int(parts[0]), n > 0 else { print("bad job \(job)"); exit(1) }
    let rep = NSBitmapImageRep(bitmapDataPlanes: nil, pixelsWide: n, pixelsHigh: n, bitsPerSample: 8,
                               samplesPerPixel: 4, hasAlpha: true, isPlanar: false,
                               colorSpaceName: .deviceRGB, bytesPerRow: 0, bitsPerPixel: 0)!
    NSGraphicsContext.saveGraphicsState()
    NSGraphicsContext.current = NSGraphicsContext(bitmapImageRep: rep)
    NSGraphicsContext.current?.imageInterpolation = .high
    svg.draw(in: NSRect(x: 0, y: 0, width: n, height: n))
    NSGraphicsContext.restoreGraphicsState()
    try rep.representation(using: .png, properties: [:])!.write(to: URL(fileURLWithPath: String(parts[1])))
}
