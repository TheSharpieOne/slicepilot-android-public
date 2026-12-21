//
//  HttpFlvCamera.swift
//
//  HTTP-FLV (H.264) live camera -> JPEG frames, so the existing JPEG camera stage can show it.
//  Anycubic LAN Mode printers (Kobra X / S1 / 3) announce their camera in `info/report`
//  `urls.rtspUrl`, which is in fact `http://<printer>:18088/live/<token>`: FLV, H.264, ~720p, ~10 fps.
//  AVPlayer cannot play FLV, so the FLV tags are demuxed here and decoded with VideoToolbox.
//

import CoreMedia
import Foundation
import ImageIO
import UniformTypeIdentifiers
import VideoToolbox

public enum HttpFlvCamera {
    /// Streams JPEG frames decoded from an HTTP-FLV H.264 stream, at most `maxFps` per second.
    public static func jpegFrames(from urlString: String, maxFps: Double = 8) -> AsyncThrowingStream<Data, Error> {
        AsyncThrowingStream { continuation in
            let task = Task.detached(priority: .userInitiated) {
                guard let url = URL(string: urlString) else {
                    continuation.finish(throwing: CameraStreamError.invalidURL(urlString))
                    return
                }
                let config = URLSessionConfiguration.ephemeral
                config.timeoutIntervalForRequest = 15
                config.requestCachePolicy = .reloadIgnoringLocalCacheData
                let session = URLSession(configuration: config)
                defer { session.invalidateAndCancel() }
                do {
                    let (bytes, response) = try await session.bytes(for: URLRequest(url: url, timeoutInterval: 15))
                    let code = (response as? HTTPURLResponse)?.statusCode ?? 0
                    guard code == 200 else { throw CameraStreamError.httpError(code, "") }

                    var parser = FlvParser()
                    let decoder = H264JpegDecoder(minInterval: 1.0 / max(1, maxFps))
                    var chunk: [UInt8] = []
                    chunk.reserveCapacity(8192)
                    var frames = 0
                    for try await byte in bytes {
                        if Task.isCancelled { break }
                        chunk.append(byte)
                        guard chunk.count >= 2048 else { continue }
                        let packets = try parser.feed(chunk)
                        chunk.removeAll(keepingCapacity: true)
                        for packet in packets {
                            if let jpeg = try decoder.handle(packet) {
                                frames += 1
                                continuation.yield(jpeg)
                            }
                        }
                    }
                    if frames == 0 && !Task.isCancelled { throw CameraStreamError.eofNoFrames }
                    continuation.finish()
                } catch {
                    continuation.finish(throwing: error)
                }
            }
            continuation.onTermination = { _ in task.cancel() }
        }
    }
}

enum FlvPacket {
    case avcConfig(sps: [Data], pps: [Data], nalLengthSize: Int)
    case avcFrame(Data, keyframe: Bool)
}

/// Incremental FLV demuxer; returns AVC config records and AVCC-framed access units.
struct FlvParser {
    private var buf: [UInt8] = []
    private var pos = 0
    private var headerDone = false

    mutating func feed(_ bytes: [UInt8]) throws -> [FlvPacket] {
        buf.append(contentsOf: bytes)
        var out: [FlvPacket] = []
        if !headerDone {
            guard buf.count - pos >= 9 else { return out }
            guard buf[pos] == 0x46, buf[pos + 1] == 0x4C, buf[pos + 2] == 0x56 else {
                throw CameraStreamError.unsupportedContentType(String(localized: "not an FLV stream"))
            }
            let dataOffset = Int(u32(pos + 5))
            guard buf.count - pos >= dataOffset + 4 else { return out }
            pos += dataOffset + 4
            headerDone = true
        }
        while buf.count - pos >= 11 {
            let type = buf[pos] & 0x1F
            let size = Int(u24(pos + 1))
            guard buf.count - pos >= 11 + size + 4 else { break }
            if type == 9, size >= 5 {
                let start = pos + 11
                if let packet = Self.parseVideo(Array(buf[start..<(start + size)])) { out.append(packet) }
            }
            pos += 11 + size + 4
        }
        if pos > 256 * 1024 {
            buf.removeFirst(pos)
            pos = 0
        }
        return out
    }

    private func u24(_ i: Int) -> UInt32 { UInt32(buf[i]) << 16 | UInt32(buf[i + 1]) << 8 | UInt32(buf[i + 2]) }
    private func u32(_ i: Int) -> UInt32 { UInt32(buf[i]) << 24 | u24(i + 1) }

    static func parseVideo(_ d: [UInt8]) -> FlvPacket? {
        let frameType = (d[0] >> 4) & 0x07
        guard d[0] & 0x80 == 0, d[0] & 0x0F == 7 else { return nil } // classic FLV, AVC only
        let body = Array(d[5...])
        switch d[1] {
        case 0:
            return parseAvcConfig(body)
        case 1:
            return body.isEmpty ? nil : .avcFrame(Data(body), keyframe: frameType == 1)
        default:
            return nil
        }
    }

    /// `AVCDecoderConfigurationRecord` (ISO 14496-15 5.2.4.1).
    static func parseAvcConfig(_ b: [UInt8]) -> FlvPacket? {
        guard b.count >= 7 else { return nil }
        let nalLength = Int(b[4] & 0x03) + 1
        var i = 6 // after the SPS count byte at index 5
        func readSets(count: Int) -> [Data]? {
            var sets: [Data] = []
            for _ in 0..<count {
                guard i + 2 <= b.count else { return nil }
                let len = Int(b[i]) << 8 | Int(b[i + 1])
                i += 2
                guard i + len <= b.count else { return nil }
                sets.append(Data(b[i..<(i + len)]))
                i += len
            }
            return sets
        }
        guard let spsSets = readSets(count: Int(b[5] & 0x1F)), i < b.count else { return nil }
        let ppsCount = Int(b[i])
        i += 1
        guard let ppsSets = readSets(count: ppsCount), !spsSets.isEmpty, !ppsSets.isEmpty else { return nil }
        return .avcConfig(sps: spsSets, pps: ppsSets, nalLengthSize: nalLength)
    }
}

/// VideoToolbox H.264 decoder that turns decoded frames into JPEG, rate-limited.
final class H264JpegDecoder {
    private var format: CMVideoFormatDescription?
    private var session: VTDecompressionSession?
    private let minInterval: TimeInterval
    private var lastEmit = Date.distantPast
    private var sawKeyframe = false

    init(minInterval: TimeInterval) {
        self.minInterval = minInterval
    }

    deinit {
        if let session { VTDecompressionSessionInvalidate(session) }
    }

    func handle(_ packet: FlvPacket) throws -> Data? {
        switch packet {
        case .avcConfig(let sps, let pps, let nalLengthSize):
            try configure(sps: sps[0], pps: pps[0], nalLengthSize: nalLengthSize)
            return nil
        case .avcFrame(let avcc, let keyframe):
            guard session != nil else { return nil }
            if keyframe { sawKeyframe = true }
            guard sawKeyframe else { return nil }
            let wantImage = Date().timeIntervalSince(lastEmit) >= minInterval
            guard let pixels = decode(avcc), wantImage else { return nil }
            // VideoToolbox's own BGRA -> CGImage (correct byte order), then ImageIO JPEG.
            var cgImage: CGImage?
            guard VTCreateCGImageFromCVPixelBuffer(pixels, options: nil, imageOut: &cgImage) == noErr,
                  let cgImage
            else { return nil }
            let out = NSMutableData()
            guard let dest = CGImageDestinationCreateWithData(out as CFMutableData, UTType.jpeg.identifier as CFString, 1, nil)
            else { return nil }
            CGImageDestinationAddImage(dest, cgImage, [kCGImageDestinationLossyCompressionQuality: 0.7] as CFDictionary)
            guard CGImageDestinationFinalize(dest) else { return nil }
            lastEmit = Date()
            return out as Data
        }
    }

    private func configure(sps: Data, pps: Data, nalLengthSize: Int) throws {
        var fmt: CMVideoFormatDescription?
        let status = sps.withUnsafeBytes { spsPtr in
            pps.withUnsafeBytes { ppsPtr in
                let pointers: [UnsafePointer<UInt8>] = [
                    spsPtr.bindMemory(to: UInt8.self).baseAddress!,
                    ppsPtr.bindMemory(to: UInt8.self).baseAddress!,
                ]
                let sizes = [sps.count, pps.count]
                return CMVideoFormatDescriptionCreateFromH264ParameterSets(
                    allocator: kCFAllocatorDefault,
                    parameterSetCount: 2,
                    parameterSetPointers: pointers,
                    parameterSetSizes: sizes,
                    nalUnitHeaderLength: Int32(nalLengthSize),
                    formatDescriptionOut: &fmt
                )
            }
        }
        guard status == noErr, let fmt else {
            throw CameraStreamError.unsupportedContentType(String(localized: "H.264 parameter sets rejected (\(Int(status)))"))
        }
        if let session, VTDecompressionSessionCanAcceptFormatDescription(session, formatDescription: fmt) {
            format = fmt
            return
        }
        if let session { VTDecompressionSessionInvalidate(session) }
        session = nil
        sawKeyframe = false
        var newSession: VTDecompressionSession?
        let attrs: [CFString: Any] = [kCVPixelBufferPixelFormatTypeKey: kCVPixelFormatType_32BGRA]
        let created = VTDecompressionSessionCreate(
            allocator: kCFAllocatorDefault,
            formatDescription: fmt,
            decoderSpecification: nil,
            imageBufferAttributes: attrs as CFDictionary,
            outputCallback: nil,
            decompressionSessionOut: &newSession
        )
        guard created == noErr, let newSession else {
            throw CameraStreamError.unsupportedContentType(String(localized: "H.264 decoder unavailable (\(Int(created)))"))
        }
        format = fmt
        session = newSession
    }

    private func decode(_ avcc: Data) -> CVPixelBuffer? {
        guard let session, let format else { return nil }
        var block: CMBlockBuffer?
        guard CMBlockBufferCreateWithMemoryBlock(
            allocator: kCFAllocatorDefault, memoryBlock: nil, blockLength: avcc.count,
            blockAllocator: kCFAllocatorDefault, customBlockSource: nil, offsetToData: 0,
            dataLength: avcc.count, flags: 0, blockBufferOut: &block
        ) == kCMBlockBufferNoErr, let block else { return nil }
        let copied = avcc.withUnsafeBytes { ptr in
            CMBlockBufferReplaceDataBytes(with: ptr.baseAddress!, blockBuffer: block, offsetIntoDestination: 0, dataLength: avcc.count)
        }
        guard copied == kCMBlockBufferNoErr else { return nil }
        var sample: CMSampleBuffer?
        var size = avcc.count
        guard CMSampleBufferCreateReady(
            allocator: kCFAllocatorDefault, dataBuffer: block, formatDescription: format,
            sampleCount: 1, sampleTimingEntryCount: 0, sampleTimingArray: nil,
            sampleSizeEntryCount: 1, sampleSizeArray: &size, sampleBufferOut: &sample
        ) == noErr, let sample else { return nil }
        let out = LockedBox<CVPixelBuffer?>(nil)
        let status = VTDecompressionSessionDecodeFrame(
            session, sampleBuffer: sample, flags: [], infoFlagsOut: nil
        ) { status, _, imageBuffer, _, _ in
            if status == noErr, let imageBuffer { out.set(imageBuffer) }
        }
        VTDecompressionSessionWaitForAsynchronousFrames(session)
        guard status == noErr else { return nil }
        return out.get()
    }
}
