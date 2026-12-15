import AppKit
import ScreenCaptureKit
import CoreVideo
import CoreMedia
import ImageIO

// stdout is length-prefixed JPEG. Only the parent process receives frames.
final class Frames: NSObject, SCStreamOutput, SCStreamDelegate {
    private let color = CGColorSpace(name: CGColorSpace.sRGB)!
    private let quality: CGFloat

    init(quality: CGFloat) { self.quality = quality }

    func write(_ pixels: CVPixelBuffer) {
        guard CVPixelBufferLockBaseAddress(pixels, .readOnly) == kCVReturnSuccess else { return }
        let data = NSMutableData()
        let success = encode(pixels, into: data)
        CVPixelBufferUnlockBaseAddress(pixels, .readOnly)
        guard success, data.length > 0, data.length <= 4 * 1024 * 1024 else { exit(4) }
        var length = UInt32(data.length).bigEndian
        do {
            try FileHandle.standardOutput.write(contentsOf: Data(bytes: &length, count: 4))
            try FileHandle.standardOutput.write(contentsOf: data as Data)
        } catch { exit(0) }
    }

    // Consume BGRA in place while the buffer is locked. No texture or temporary file.
    private func encode(_ pixels: CVPixelBuffer, into data: NSMutableData) -> Bool {
        let row = CVPixelBufferGetBytesPerRow(pixels)
        let height = CVPixelBufferGetHeight(pixels)
        let flags = CGBitmapInfo.byteOrder32Little.union(CGBitmapInfo(rawValue: CGImageAlphaInfo.noneSkipFirst.rawValue))
        guard let base = CVPixelBufferGetBaseAddress(pixels),
              let provider = CGDataProvider(dataInfo: nil, data: base, size: row * height, releaseData: { _,_,_ in }),
              let image = CGImage(width: CVPixelBufferGetWidth(pixels), height: height, bitsPerComponent: 8,
                  bitsPerPixel: 32, bytesPerRow: row, space: color, bitmapInfo: flags,
                  provider: provider, decode: nil, shouldInterpolate: false, intent: .defaultIntent),
              let dest = CGImageDestinationCreateWithData(data, "public.jpeg" as CFString, 1, nil) else { return false }
        CGImageDestinationAddImage(dest, image, [kCGImageDestinationLossyCompressionQuality: quality] as CFDictionary)
        return CGImageDestinationFinalize(dest)
    }

    func stream(_ stream: SCStream, didOutputSampleBuffer sample: CMSampleBuffer, of type: SCStreamOutputType) {
        guard type == .screen, sample.isValid,
              let meta = CMSampleBufferGetSampleAttachmentsArray(sample, createIfNecessary: false)
                  as? [[SCStreamFrameInfo: Any]],
              let state = meta.first?[.status] as? Int else { return }
        if state == SCFrameStatus.blank.rawValue || state == SCFrameStatus.suspended.rawValue { exit(0) }
        guard state == SCFrameStatus.complete.rawValue, let pixels = sample.imageBuffer else { return }
        autoreleasepool { write(pixels) }
    }

    func stream(_ stream: SCStream, didStopWithError error: Error) { exit(4) }
}

#if !TEST_FEED
@main @MainActor
final class ScreenStream: NSObject, NSApplicationDelegate {
    private var stream: SCStream?
    private var output: Frames?
    private var indicator: NSStatusItem?
    private var parent: DispatchSourceRead?

    static func main() {
        let application = NSApplication.shared
        let delegate = ScreenStream()
        application.setActivationPolicy(.accessory)
        application.delegate = delegate
        withExtendedLifetime(delegate) { application.run() }
    }

    func applicationDidFinishLaunching(_ notification: Notification) {
        let source = DispatchSource.makeReadSource(fileDescriptor: STDIN_FILENO, queue: .main)
        source.setEventHandler { exit(0) }
        parent = source
        source.resume()
        if CommandLine.arguments.contains("--guest") {
            let alert = NSAlert()
            alert.messageText = "Разрешить показ экрана гостю из Telegram?"
            alert.informativeText = "Гость увидит основной экран Mac. Остановить показ можно через LIVE в строке меню."
            alert.addButton(withTitle: "Отказать")
            alert.addButton(withTitle: "Показать экран")
            NSApp.activate(ignoringOtherApps: true)
            guard alert.runModal() == .alertSecondButtonReturn else { exit(3) }
        }
        guard CGPreflightScreenCaptureAccess() || CGRequestScreenCaptureAccess() else { exit(2) }
        let item = NSStatusBar.system.statusItem(withLength: NSStatusItem.variableLength)
        item.button?.title = "● LIVE"
        item.button?.toolTip = "Mac Remote показывает экран. Нажми, чтобы остановить."
        item.button?.target = self
        item.button?.action = #selector(stop)
        indicator = item
        NSWorkspace.shared.notificationCenter.addObserver(self, selector: #selector(stop),
            name: NSWorkspace.willSleepNotification, object: nil)
        NSWorkspace.shared.notificationCenter.addObserver(self, selector: #selector(stop),
            name: NSWorkspace.sessionDidResignActiveNotification, object: nil)
        NSWorkspace.shared.notificationCenter.addObserver(self, selector: #selector(stop),
            name: NSWorkspace.screensDidSleepNotification, object: nil)
        DistributedNotificationCenter.default().addObserver(self, selector: #selector(stop),
            name: Notification.Name("com.apple.screenIsLocked"), object: nil)
        Task {
            do { try await begin() } catch { exit(4) }
        }
    }

    @objc private func stop(_ sender: Any) { exit(0) }

    private func begin() async throws {
        let content = try await SCShareableContent.excludingDesktopWindows(false, onScreenWindowsOnly: true)
        guard let display = content.displays.first(where: { $0.displayID == CGMainDisplayID() }) else { exit(4) }
        let filter = SCContentFilter(display: display, excludingWindows: [])
        let config = SCStreamConfiguration()
        let fast = CommandLine.arguments.contains("--fast")
        let width = min(display.width, fast ? 960 : 1440)
        config.width = width
        config.height = max(1, width * display.height / display.width)
        config.minimumFrameInterval = CMTime(value: 1, timescale: fast ? 24 : 30)
        config.queueDepth = 3
        config.showsCursor = true
        config.capturesAudio = false
        config.pixelFormat = kCVPixelFormatType_32BGRA
        let frames = Frames(quality: fast ? 0.54 : 0.72)
        let capture = SCStream(filter: filter, configuration: config, delegate: frames)
        try capture.addStreamOutput(frames, type: .screen, sampleHandlerQueue:
            DispatchQueue(label: "dev.h1llop.macremote.frames", qos: .userInteractive))
        stream = capture
        output = frames
        try await capture.startCapture()
    }
}
#endif
