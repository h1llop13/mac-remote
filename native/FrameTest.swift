import CoreVideo
import Foundation

@main struct FrameTest {
    static func main() {
        let fast = CommandLine.arguments.contains("--fast")
        let writer = Frames(quality: fast ? 0.54 : 0.72)
        let width = fast ? 960 : 1440
        let height = width*5/8
        var buffer: CVPixelBuffer?
        guard CVPixelBufferCreate(nil, width, height, kCVPixelFormatType_32BGRA, nil, &buffer) == 0,
              let pixels = buffer else { exit(1) }
        for i in 0..<2 {
            autoreleasepool {
                CVPixelBufferLockBaseAddress(pixels, [])
                let base = CVPixelBufferGetBaseAddress(pixels)!
                let row = CVPixelBufferGetBytesPerRow(pixels)
                for x in 0..<width {
                    let bright = abs(x - (i%60)*width/60) < 14
                    base.storeBytes(of: UInt32(bright ? 0xff70edae : 0xff182738), toByteOffset: x*4, as: UInt32.self)
                }
                for y in 1..<height { memcpy(base.advanced(by: y*row), base, row) }
                CVPixelBufferUnlockBaseAddress(pixels, [])
                writer.write(pixels)
            }
        }
    }
}
